package app.smallthingz.injector

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import rikka.shizuku.Shizuku
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal class PrivilegedBackends @MainThread constructor(
    context: Context,
    onStatusChanged: (Backend, Status) -> Unit,
) : AutoCloseable {
    enum class Backend { SHIZUKU, DHIZUKU }

    enum class State { UNAVAILABLE, NEEDS_PERMISSION, REQUESTING, GRANTED, DENIED, ERROR }

    data class Status(
        val state: State,
        val detail: String,
        val canRequest: Boolean = state == State.NEEDS_PERMISSION,
    )

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val dhizukuWorker = Executors.newSingleThreadExecutor()
    private var onStatusChanged: ((Backend, Status) -> Unit)? = onStatusChanged
    private var shizukuReady = false
    private var shizukuRequest: Int? = null
    private var dhizukuRequest: Int? = null
    private var dhizukuVerifying = false
    private var dhizukuProbe = 0
    private var dhizukuStatus: Status? = null

    private val dhizukuTimeout = Runnable { dhizukuRequest?.let { reconcileDhizuku(it) } }
    private val dhizukuVerificationTimeout = Runnable {
        if (dhizukuVerifying) publishDhizukuStatus(dhizukuUnconfirmed())
    }
    private val shizukuTimeout = Runnable {
        if (shizukuRequest != null) finishShizuku("Shizuku did not return a permission result.")
    }
    private val shizukuReceived = Shizuku.OnBinderReceivedListener {
        shizukuReady = true
        refreshShizuku()
    }
    private val shizukuDead = Shizuku.OnBinderDeadListener {
        shizukuReady = false
        clearShizukuRequest()
        refreshShizuku()
    }
    private val shizukuPermission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == shizukuRequest) {
            val feedback = if (result == PackageManager.PERMISSION_GRANTED) null else "Shizuku did not grant access."
            finishShizuku(feedback)
        }
    }

    init {
        Shizuku.addRequestPermissionResultListener(shizukuPermission, main)
        Shizuku.addBinderDeadListener(shizukuDead, main)
        Shizuku.addBinderReceivedListenerSticky(shizukuReceived, main)
    }

    /** Recheck both providers when the activity resumes. */
    @MainThread
    fun refresh() {
        refreshShizuku()
        refreshDhizuku()
    }

    /** Call from the foreground activity in response to a user's tap. */
    @MainThread
    fun requestPermission(backend: Backend) {
        if (onStatusChanged == null) return
        when (backend) {
            Backend.SHIZUKU -> requestShizuku()
            Backend.DHIZUKU -> requestDhizuku()
        }
    }

    @MainThread
    override fun close() {
        if (onStatusChanged == null) return
        onStatusChanged = null
        clearShizukuRequest()
        clearDhizukuRequest()
        Shizuku.removeBinderReceivedListener(shizukuReceived)
        Shizuku.removeBinderDeadListener(shizukuDead)
        Shizuku.removeRequestPermissionResultListener(shizukuPermission)
        main.removeCallbacksAndMessages(null)
        dhizukuWorker.shutdownNow()
    }

    private fun refreshShizuku() {
        val callback = onStatusChanged ?: return
        if (shizukuRequest == null) callback(Backend.SHIZUKU, checkShizuku())
    }

    private fun checkShizuku(): Status = try {
        when {
            !shizukuReady -> Status(
                State.UNAVAILABLE,
                if (isInstalled(SHIZUKU_PACKAGE)) "Start Shizuku in its app."
                else "Install and start Shizuku to use this permission.",
            )
            Shizuku.isPreV11() -> Status(State.UNAVAILABLE, "Update Shizuku to version 11 or later.")
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED ->
                Status(State.GRANTED, "Shizuku access granted.")
            Shizuku.shouldShowRequestPermissionRationale() ->
                Status(State.DENIED, "Open Shizuku and authorize injector in its app list.")
            else -> Status(State.NEEDS_PERMISSION, "Shizuku is running. Request access to continue.")
        }
    } catch (error: RuntimeException) {
        providerError(Backend.SHIZUKU, "Could not check Shizuku. Check that its service is running.", error)
    }

    private fun requestShizuku() {
        if (shizukuRequest != null) return
        val status = checkShizuku()
        if (!status.canRequest) {
            onStatusChanged?.invoke(Backend.SHIZUKU, status)
            return
        }
        val code = requestCodes.incrementAndGet()
        shizukuRequest = code
        val result = try {
            Shizuku.requestPermission(code)
            main.postDelayed(shizukuTimeout, SHIZUKU_TIMEOUT_MS)
            Status(State.REQUESTING, "Waiting for Shizuku approval.")
        } catch (error: RuntimeException) {
            clearShizukuRequest()
            providerError(Backend.SHIZUKU, "Could not open the Shizuku approval prompt.", error)
        }
        onStatusChanged?.invoke(Backend.SHIZUKU, result)
    }

    private fun finishShizuku(feedback: String?) {
        clearShizukuRequest()
        val callback = onStatusChanged ?: return
        val current = checkShizuku()
        val status = if (current.canRequest && feedback != null) {
            Status(State.DENIED, feedback, canRequest = true)
        } else current
        callback(Backend.SHIZUKU, status)
    }

    private fun clearShizukuRequest() {
        shizukuRequest = null
        main.removeCallbacks(shizukuTimeout)
    }

    private fun refreshDhizuku() {
        if (!dhizukuVerifying) probeDhizuku()
    }

    private fun reconcileDhizuku(requestCode: Int, result: Int? = null) {
        if (onStatusChanged == null || dhizukuRequest != requestCode || dhizukuVerifying) return
        dhizukuVerifying = true
        main.removeCallbacks(dhizukuTimeout)
        main.postDelayed(dhizukuVerificationTimeout, DHIZUKU_VERIFICATION_TIMEOUT_MS)
        probeDhizuku(result)
    }

    private fun probeDhizuku(result: Int? = null) {
        if (onStatusChanged == null) return
        val requestCode = dhizukuRequest
        val verifying = dhizukuVerifying
        val probe = ++dhizukuProbe
        dhizukuWorker.execute {
            val current = checkDhizuku()
            main.post {
                if (onStatusChanged == null || probe != dhizukuProbe || dhizukuRequest != requestCode) return@post
                // Dhizuku can finish its prompt before it persists the user's choice.
                if (requestCode != null && !verifying && current.state != State.GRANTED) return@post
                val status = when {
                    !verifying || current.state == State.GRANTED -> current
                    current.state != State.NEEDS_PERMISSION -> dhizukuUnconfirmed()
                    result == PackageManager.PERMISSION_GRANTED -> dhizukuUnconfirmed(canRequest = true)
                    else -> Status(
                        State.DENIED,
                        "Dhizuku access is still ungranted. Check authorization in Dhizuku or request again.",
                        canRequest = true,
                    )
                }
                publishDhizukuStatus(status)
            }
        }
    }

    private fun publishDhizukuStatus(status: Status) {
        val callback = onStatusChanged ?: return
        clearDhizukuRequest()
        dhizukuStatus = status
        callback(Backend.DHIZUKU, status)
    }

    private fun clearDhizukuRequest() {
        dhizukuRequest = null
        dhizukuVerifying = false
        main.removeCallbacks(dhizukuTimeout)
        main.removeCallbacks(dhizukuVerificationTimeout)
    }

    private fun dhizukuUnconfirmed(canRequest: Boolean = false) = Status(
        State.ERROR,
        "Could not confirm Dhizuku access. Check authorization in Dhizuku.",
        canRequest,
    )

    private fun checkDhizuku(): Status = try {
        when {
            !Dhizuku.init(appContext) -> Status(
                State.UNAVAILABLE,
                if (isInstalled(DHIZUKU_PACKAGE)) "Open Dhizuku and check that it is active for this Android user."
                else "Install and activate Dhizuku to use this permission.",
            )
            Dhizuku.isPermissionGranted() -> Status(State.GRANTED, "Dhizuku access granted.")
            else -> Status(State.NEEDS_PERMISSION, "Dhizuku is active. Request access to continue.")
        }
    } catch (error: RuntimeException) {
        providerError(Backend.DHIZUKU, "Could not check Dhizuku. Check that it is still active.", error)
    }

    private fun requestDhizuku() {
        if (dhizukuRequest != null) return
        if (dhizukuStatus?.canRequest != true) {
            refreshDhizuku()
            return
        }
        val code = requestCodes.incrementAndGet()
        dhizukuRequest = code
        // Discard probes started before the prompt, even if the SDK throws during launch.
        dhizukuProbe++
        val status = try {
            Dhizuku.requestPermission(DhizukuPermissionCallback(this, code))
            main.postDelayed(dhizukuTimeout, DHIZUKU_TIMEOUT_MS)
            Status(State.REQUESTING, "Waiting for Dhizuku approval.")
        } catch (error: RuntimeException) {
            clearDhizukuRequest()
            providerError(Backend.DHIZUKU, "Could not open the Dhizuku approval prompt. Check Dhizuku setup.", error)
        }
        dhizukuStatus = status
        onStatusChanged?.invoke(Backend.DHIZUKU, status)
    }

    private class DhizukuPermissionCallback(owner: PrivilegedBackends, private val code: Int) :
        DhizukuRequestPermissionListener() {
        private val owner = WeakReference(owner)

        override fun onRequestPermission(grantResult: Int) {
            val backends = owner.get() ?: return
            backends.main.post { backends.reconcileDhizuku(code, grantResult) }
        }
    }

    private fun isInstalled(packageName: String): Boolean = try {
        @Suppress("DEPRECATION")
        appContext.packageManager.getApplicationInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun providerError(backend: Backend, detail: String, error: RuntimeException): Status {
        Log.w(TAG, "${backend.name} permission onboarding failed", error)
        return Status(State.ERROR, detail)
    }

    private companion object {
        const val TAG = "PrivilegedBackends"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val DHIZUKU_PACKAGE = "com.rosan.dhizuku"
        const val SHIZUKU_TIMEOUT_MS = 60_000L
        const val DHIZUKU_TIMEOUT_MS = 20_000L
        const val DHIZUKU_VERIFICATION_TIMEOUT_MS = 5_000L
        val requestCodes = AtomicInteger()
    }
}
