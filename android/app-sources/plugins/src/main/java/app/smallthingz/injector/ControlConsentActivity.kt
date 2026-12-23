package app.smallthingz.injector

import android.os.Build
import android.os.Bundle
import android.widget.FrameLayout
import smallthingz.ui.components.NativePermissionAppIdentity
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.createNativeAppAccessPermissionDialog

class ControlConsentActivity : InjectorActivity() {
    private var contentCreated = false
    private val ui by lazy { InjectorAppearance(this) }
    private var dialog: NativePermissionDialog? = null
    private val token get() = intent.data?.lastPathSegment
    private var decided = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!entryAdmitted) return
        contentCreated = true
        title = "Plugin access"
        val root = FrameLayout(this).apply {
            background = ui.defaults.backdrops.pageBackground(ui.scheme)
            if (Build.VERSION.SDK_INT >= 29) isForceDarkAllowed = false
        }
        setContentView(root)
        bindIntegrationsWindow(root)
        root.post { if (!isFinishing && !isDestroyed) showReview() }
    }

    private fun showReview() {
        if (!entryAdmitted || PluginHost.isHosted(this) || isFinishing) return
        val caller = ControlAccess.pendingCaller(this, token)
        val recipient = NativePermissionAppIdentity(
            runCatching { packageManager.getApplicationIcon(applicationInfo) }.getOrNull(),
            packageManager.getApplicationLabel(applicationInfo), packageName,
        )
        val requester = caller?.let {
            NativePermissionAppIdentity(
                runCatching { packageManager.getApplicationIcon(it.packageName) }.getOrNull(),
                ControlAccess.appLabel(this, it), it.packageName,
            )
        }
        dialog = if (requester == null) NativePermissionDialog(
            this, ui.controlTheme, recipient.icon, recipient.name,
            "Request expired. Request access again in the requesting app.", "Close", "Allow",
            onDeny = ::finishRequest,
            onAllow = {},
            onCancel = ::finishRequest,
        ) else createNativeAppAccessPermissionDialog(
            this, ui.controlTheme, requester, recipient,
            "Allow ${requester.name} full access to ${recipient.name}?", "Deny", "Allow",
            onDeny = ::finishRequest,
            onAllow = {
                if (entryAdmitted && !PluginHost.isHosted(this) && !decided) {
                    decided = true
                    dialog?.setBusy(true)
                    dialog?.setProgress("Saving access...")
                    val requestToken = token
                    DeviceTweaks.worker.execute {
                        val saved = runCatching {
                            ControlAccess.finish(applicationContext, requestToken, ControlAccess.Scope.MANAGE)
                        }.getOrDefault(false)
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed) {
                                if (saved) {
                                    setResult(RESULT_OK)
                                    finish()
                                } else {
                                    dialog?.setAllowEnabled(false)
                                    dialog?.setProgress(null)
                                    dialog?.setBusy(false)
                                    dialog?.setError("Access wasn't saved. Request access again in the requesting app.")
                                }
                            }
                        }
                    }
                }
            },
            onCancel = ::finishRequest,
        )
        dialog?.also {
            it.setAllowEnabled(caller != null)
            it.showAtBottom()
        }
    }

    private fun finishRequest() {
        if (entryAdmitted && !PluginHost.isHosted(this) && !decided) {
            decided = true
            ControlAccess.finish(this, token, null)
        }
        finish()
    }

    override fun onDestroy() {
        if (!contentCreated) { super.onDestroy(); return }
        // Window teardown (including recreation) is not a permission decision.
        dialog?.dismiss()
        dialog = null
        super.onDestroy()
    }
}
