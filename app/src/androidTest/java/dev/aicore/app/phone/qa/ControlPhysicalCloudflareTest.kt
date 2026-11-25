package dev.aicore.app.phone.qa

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.os.UserManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.aicore.app.phone.*
import dev.aicore.app.phone.crossapp.CrossAppSessionService
import dev.aicore.app.phone.crossapp.crossAppPermissionGranted
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom

/** Normal UI setup/start/stop only; new private Cloudflare/controller state intentionally remains stopped. */
@RunWith(AndroidJUnit4::class)
class ControlPhysicalCloudflareTest {
    private lateinit var runner: ControlPhysicalRunner
    private lateinit var activity: Activity
    private lateinit var app: Context
    private lateinit var io: ControlCloudflarePrivateIo
    private val once = ControlCloudflareGuard.Once()
    private val preserved = linkedMapOf<String, Pair<Int, ByteArray>>()
    private var session: PhoneSession? = null
    private var originalProvider = "UNKNOWN"
    private var stage = "ADMISSION"
    private var complete = false
    private var committed = false
    private var stopped = false
    private var privateRecordsPreserved = false
    private var pluginOutcome = "NOT_ATTEMPTED"
    private var connector: ByteArray? = null
    private var ownerBytes: ByteArray? = null

    @Test fun normalSettingsStartOAuthAndStop() {
        runner = InstrumentationRegistry.getInstrumentation() as? ControlPhysicalRunner
            ?: throw AssertionError("CF_RUNNER")
        runner.requireCloudflareCase()
        app = runner.targetContext.applicationContext
        var failure: String? = null
        try {
            stage = "INACTIVE_ABSENT_ADMISSION"
            admitAndSnapshot()
            runner.cloudflareStopVerified(true)
            stage = "OWNED_LAUNCH"
            activity = runner.launch()
            await {
                main { runner.cloudflareOwnerPresent(activity); runner.readyActivity() === activity && activity.window.decorView.isLaidOut }
            }
            // OS permission admission precedes launch. A connected service instance is a
            // separate lifecycle fact: require it on the normal owned visible Activity,
            // before opening Settings or reading/editing any new credential. The existing
            // prelaunch snapshot of prior private records remains read-only and unchanged.
            stage = "ACCESSIBILITY_BINDING"
            val bindingDeadline = SystemClock.uptimeMillis() + ControlPhysicalUi.CONDITION_WAIT_MS
            while (!main {
                    own()
                    need(BridgeAvailabilityService.canNotify(app) && app.crossAppPermissionGranted() == true,
                        "CF_EXISTING_GRANTS_CHANGED")
                    val ready = CrossAppSessionService.setupStatus(app) == null
                    need(ready || CrossAppSessionService.permittedBindingPending(app), "CF_BINDING_NOT_PERMITTED")
                    ready
                }) {
                // Reuse the existing UI-condition budget, not an OAuth/performance/run cap.
                // A permitted but persistently disconnected service is not readiness.
                if (SystemClock.uptimeMillis() >= bindingDeadline) {
                    stage = "ACCESSIBILITY_BINDING_TIMEOUT"
                    error("CF_BINDING_NOT_READY")
                }
                pause()
            }
            val nonce = main { own(); runner.browserNonce(activity) }
            io = ControlCloudflarePrivateIo(runner.uiAutomation, nonce, once)
            stage = "SETTINGS"
            clickResource("rc_settings_title", ControlCloudflareGuard.Mutation.SETTINGS)
            await { main { own(); find("rc_settings_apply", false)?.let { !enabled(it) } == true &&
                find("rc_tunnel_cloudflare", false)?.let(::enabled) == true } }
            main { own(); need(!hasVisibleLabel("rc_settings_undo"), "CF_EXISTING_DRAFT") }
            // Recheck absent stored config immediately before any credentials are read or changed.
            need(inactive() && cloudflareAbsent(), "CF_CHANGED_ADMISSION")
            clickResource("rc_tunnel_cloudflare", ControlCloudflareGuard.Mutation.PROVIDER)
            await { main { own(); listOf("rc_tunnel_cloudflare_token", "rc_cloudflare_public_origin", "rc_cloudflare_owner_key")
                .all { key -> (find(key, true) as? EditText)?.let { enabled(it) && it.text.isEmpty() } == true } } }
            stage = "PRIVATE_INPUT"
            connector = io.readConnector() // no value/hash/length exported
            ownerBytes = ByteArray(32).also(SecureRandom()::nextBytes).let { random ->
                try { random.joinToString("") { "%02x".format(it.toInt() and 255) }.toByteArray(Charsets.US_ASCII) }
                finally { random.fill(0) }
            }
            stage = "SET_FIELDS"
            setField("rc_tunnel_cloudflare_token", connector!!.toString(Charsets.US_ASCII), ControlCloudflareGuard.Mutation.SET_CONNECTOR)
            setField("rc_cloudflare_public_origin", ControlCloudflareGuard.ORIGIN, ControlCloudflareGuard.Mutation.SET_ORIGIN)
            setField("rc_cloudflare_owner_key", ownerBytes!!.toString(Charsets.US_ASCII), ControlCloudflareGuard.Mutation.SET_OWNER)
            phase("cloudflare_fields_staged") // names/booleans only, no screenshot or hierarchy
            stage = "APPLY"
            need(inactive() && cloudflareAbsent(), "CF_APPLY_ADMISSION_CHANGED")
            checkPreserved()
            clickResource("rc_settings_apply", ControlCloudflareGuard.Mutation.APPLY)
            await { main { own(); find("rc_home_start", false)?.let(::enabled) == true } && committedExact() }
            committed = true
            checkPreserved()
            phase("cloudflare_normal_apply_committed")
            stage = "PRIVATE_OWNER_OUTPUT"
            io.writeOwner(ownerBytes!!)
            phase("cloudflare_private_owner_output_ready") // root reads fixed private path from nonce, not this stream
            stage = "START"
            need(inactive(), "CF_START_STATE_CHANGED")
            main { own(); runner.cloudflareStopVerified(false) }
            clickResource("rc_home_start", ControlCloudflareGuard.Mutation.START)
            await {
                main {
                    own()
                    PhoneSession.current?.let { current ->
                        if (session == null) session = current
                        need(current === session && current.mcp != null && "android" in current.targets, "CF_OWNED_LOCAL_ANDROID_SESSION")
                        current.isConnectedForBackground() && current.backgroundActive() && PhoneBridgeAuthentication.isOAuthRunning &&
                            PhoneBridgeNative.isRunning() && PhoneTunnel.state == PhoneTunnel.State.CONNECTED &&
                            current.appControl != null && CrossAppSessionService.ownsSession
                    } == true
                }
            }
            need(committedExact(), "CF_RUNNING_CONFIG_CHANGED")
            phase("cloudflare_oauth_tunnel_ready") // not proof of public origin reachability or external OAuth
            stage = "WAIT_ROOT_OAUTH"
            while (true) {
                main {
                    // No QA input while root uses another browser/window. The positive object/nonce remains required.
                    runner.cloudflareOwnerPresent(activity)
                    need(PhoneSession.current === session && session?.active == true && session?.backgroundActive() == true,
                        "CF_SESSION_LOST_DURING_OAUTH")
                }
                val outcome = io.completion()
                if (outcome != null) {
                    pluginOutcome = outcome
                    need(outcome == "SUCCESS", "CF_ROOT_ABORT")
                    break
                }
                pause()
            }
            phase("cloudflare_root_oauth_completion_received") // root assertion, not independent browser proof
            complete = true
        } catch (_: Throwable) {
            failure = "CF_FAILED_AT_$stage" // never retain cause/message, values, native output or private descriptors
        } finally {
            stage = "STOP_CLEANUP"
            try { stopOwnedNormally(); stopped = true; runner.cloudflareStopVerified(true) }
            catch (_: Throwable) { if (failure == null) failure = "CF_STOP_UNRESOLVED" }
            try { checkPreserved(); privateRecordsPreserved = true }
            catch (_: Throwable) { if (failure == null) failure = "CF_PREEXISTING_RECORD_CHANGED" }
            connector?.fill(0); ownerBytes?.fill(0)
            preserved.values.forEach { it.second.fill(0) }; preserved.clear()
            if (failure != null) runner.cloudflareFailure()
            // Final case receipt follows owned cleanup; later lifecycle/EOF negatives still invalidate it.
            try { runner.finishOwnedActivities() }
            catch (_: Throwable) { failure = "CF_OWNED_CLEANUP_UNRESOLVED"; runner.cloudflareFailure() }
            val result = Bundle().apply {
                putBoolean("cloudflare_setup_attempted", once.issued(ControlCloudflareGuard.Mutation.APPLY))
                putBoolean("cloudflare_start_attempted", once.issued(ControlCloudflareGuard.Mutation.START))
                putBoolean("cloudflare_stop_attempted", once.issued(ControlCloudflareGuard.Mutation.STOP))
                putBoolean("cloudflare_session_stopped", stopped)
                putBoolean("cloudflare_preexisting_records_preserved", privateRecordsPreserved)
                putBoolean("cloudflare_new_private_state_intentionally_retained", committed)
                putBoolean("cloudflare_new_private_state_may_remain", once.issued(ControlCloudflareGuard.Mutation.APPLY))
                putBoolean("cloudflare_byte_exact_original_state_claim", false)
                putBoolean("cloudflare_case_complete", complete && failure == null && stopped && privateRecordsPreserved)
                putString("cloudflare_original_provider", originalProvider)
                putString("cloudflare_public_origin", ControlCloudflareGuard.ORIGIN)
                putString("cloudflare_root_completion", pluginOutcome)
                putBoolean("cloudflare_external_oauth_independently_verified", false)
            }
            runner.addResults(result)
            runner.phase(if (failure == null) "cloudflare_case_result" else "physical_cloudflare_failed", result)
        }
        if (failure != null) throw AssertionError(failure)
    }

    private fun admitAndSnapshot() {
        // Only fixed stage labels are reported on failure; never export exception text,
        // stored records, credentials, or arbitrary status values.
        stage = "ADMISSION_PORTS"
        need(PhoneRuntimeEndpoints.current.mcpPort == 18766 && PhoneRuntimeEndpoints.current.pairPort == 18765, "CF_QA_PORTS")
        stage = "ADMISSION_UNLOCKED"
        need(app.getSystemService(UserManager::class.java)?.isUserUnlocked == true, "CF_UNLOCKED")
        stage = "ADMISSION_INACTIVE"
        need(inactive(), "CF_INACTIVE")
        stage = "ADMISSION_PRIVATE_ABSENCE"
        need(cloudflareAbsent(), "CF_PRIVATE_ABSENT")
        stage = "ADMISSION_SETTINGS_RECOVERY"
        need(!settingsRouteRecoveryRequired(app), "CF_SETTINGS_RECOVERY")
        // No permission dialogs, authorization click, notification grant or global setting repair.
        stage = "ADMISSION_NOTIFICATIONS"
        need(BridgeAvailabilityService.canNotify(app), "CF_EXISTING_NOTIFICATIONS_REQUIRED")
        stage = "ADMISSION_ACCESSIBILITY_GRANT"
        need(app.crossAppPermissionGranted() == true, "CF_EXISTING_ACCESSIBILITY_GRANT_REQUIRED")
        stage = "ADMISSION_BINDING_PERMITTED"
        need(CrossAppSessionService.setupStatus(app) == null || CrossAppSessionService.permittedBindingPending(app),
            "CF_EXISTING_CROSS_APP_CAPABILITY_REQUIRED")
        stage = "ADMISSION_PRIVATE_RECORD_SNAPSHOT"
        originalProvider = PhoneTunnel.provider(app).name
        CommittedPhoneSettings.access {
            RememberedControllerStore(app).withTransferRecords { controllers ->
                TunnelConfigStore(app).withTransferRecords { tunnels ->
                    val storage = ControlStorage(app)
                    (controllers + tunnels).forEach { (name, limit) ->
                        storage.read(name, limit)?.let { preserved[name] = limit to it }
                    }
                }
            }
        }
    }
    private fun cloudflareAbsent(): Boolean = CommittedPhoneSettings.access {
        val storage = ControlStorage(app)
        !storage.exists("control-cloudflare") && !storage.exists("control-cloudflare-oauth")
    }
    private fun inactive(): Boolean = main {
        PhoneSession.current == null && !PhoneBridgeNative.isRunning() && !PhoneBridgeAuthentication.isOAuthRunning &&
            PhoneTunnel.state == PhoneTunnel.State.STOPPED && !CrossAppSessionService.ownsSession &&
            BridgeAvailabilityService.profileId(app) == null && !BridgeAvailabilityService.restoringSession() &&
            !BackgroundRunStore(app).hasUnrevokedGrant()
    }
    private fun committedExact(): Boolean = CommittedPhoneSettings.access {
        if (settingsRouteRecoveryRequired(app) || PhoneTunnel.provider(app) != TunnelProvider.CLOUDFLARE) return@access false
        val store = TunnelConfigStore(app)
        val oauth = store.cloudflareOAuthForExport() ?: return@access false
        store.cloudflareTokenForExport() == connector?.toString(Charsets.US_ASCII) &&
            oauth.config.publicOrigin == ControlCloudflareGuard.ORIGIN && oauth.config.ownerKey == ownerBytes?.toString(Charsets.US_ASCII)
    }
    private fun checkPreserved() = CommittedPhoneSettings.access {
        val store = ControlStorage(app)
        preserved.forEach { (name, before) ->
            val after = store.read(name, before.first)
            try { need(after != null && before.second.contentEquals(after), "CF_PRESERVED_RECORD") }
            finally { after?.fill(0) }
        }
    }
    private fun stopOwnedNormally() {
        if (!::app.isInitialized || inactive()) return
        need(once.issued(ControlCloudflareGuard.Mutation.START), "CF_UNOWNED_ACTIVE_STATE")
        // If Start established a session before an intermediate assertion failed, bind that sole current object.
        main {
            runner.cloudflareOwnerPresent(activity)
            val current = PhoneSession.current
            if (session == null && current != null && current.mcp != null) session = current
            need(session != null && current === session, "CF_STOP_OWNER")
        }
        await {
            main {
                runner.cloudflareOwnerPresent(activity)
                need(PhoneSession.current === session, "CF_STOP_SESSION_CHANGED")
                runner.readyActivity() === activity && find("rc_home_stop", false)?.let(::enabled) == true
            }
        }
        clickResource("rc_home_stop", ControlCloudflareGuard.Mutation.STOP)
        await { inactive() }
        phase("cloudflare_normal_stop_confirmed")
    }
    private fun setField(resource: String, value: String, operation: ControlCloudflareGuard.Mutation) {
        val editor = main { own(); find(resource, true) as? EditText ?: error("CF_UNIQUE_EDITOR") }
        reveal(editor)
        main {
            ownView(editor); need(editor.isEnabled, "CF_EDITOR_ENABLED")
            val node = editor.createAccessibilityNodeInfo() ?: error("CF_EDITOR_NODE")
            try { need(node.isEditable && node.isEnabled && node.isVisibleToUser, "CF_EDITOR_SEMANTICS") }
            finally { node.recycle() }
            once.issue(operation)
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
            need(editor.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args), "CF_SET_TEXT")
            need(editor.text.toString() == value, "CF_FIELD_VALUE")
            ownView(editor)
        }
    }
    private fun clickResource(resource: String, operation: ControlCloudflareGuard.Mutation) {
        val target = main { own(); find(resource, false) ?: error("CF_UNIQUE_ACTION") }
        reveal(target)
        main {
            ownView(target); val node = target.createAccessibilityNodeInfo() ?: error("CF_ACTION_NODE")
            try { need(node.isEnabled && node.isVisibleToUser && (node.isClickable || target.isClickable), "CF_ACTION_ENABLED") }
            finally { node.recycle() }
            once.issue(operation)
            need(target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null), "CF_ACTION_RESULT")
        }
    }
    private fun reveal(view: View) {
        main { own(); need(view.rootView === activity.window.decorView && view.isAttachedToWindow && view.isShown, "CF_SCROLL_OWNER")
            view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true) }
        await { main { own(); visible(view) } }
    }
    private fun find(resource: String, editor: Boolean): View? {
        val id = activity.resources.getIdentifier(resource, "string", activity.packageName)
        need(id != 0, "CF_RESOURCE")
        val label = activity.getString(id)
        val found = views(activity.window.decorView).filter { view ->
            if (!view.isAttachedToWindow || !view.isShown) return@filter false
            val node = view.createAccessibilityNodeInfo() ?: return@filter false
            try {
                if (editor) view is EditText && label == node.hintText?.toString()
                else view !is EditText && (view.isClickable || node.isClickable) &&
                    (label == node.text?.toString() || label == node.contentDescription?.toString())
            } finally { node.recycle() }
        }
        need(found.size <= 1, "CF_AMBIGUOUS_SEMANTICS")
        return found.singleOrNull()
    }
    private fun enabled(view: View): Boolean {
        val node = view.createAccessibilityNodeInfo() ?: error("CF_ENABLED_NODE")
        try { return node.isEnabled } finally { node.recycle() }
    }
    private fun hasVisibleLabel(resource: String): Boolean {
        val id = activity.resources.getIdentifier(resource, "string", activity.packageName)
        need(id != 0, "CF_RESOURCE")
        val label = activity.getString(id)
        return views(activity.window.decorView).any { view ->
            if (!view.isAttachedToWindow || !view.isShown) return@any false
            val node = view.createAccessibilityNodeInfo() ?: return@any false
            try { label == node.text?.toString() || label == node.contentDescription?.toString() }
            finally { node.recycle() }
        }
    }
    private fun own() {
        need(runner.readyActivity() === activity, "CF_CURRENT_OWNER")
        runner.assertOnlyBaseWindow(activity); runner.assertImeUnchanged()
        need(activity.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == false, "CF_UNEXPECTED_IME")
    }
    private fun ownView(view: View) { own(); need(visible(view), "CF_VISIBLE_OWNED_VIEW") }
    private fun visible(view: View): Boolean {
        val rect = Rect()
        return view.rootView === activity.window.decorView && view.windowToken == activity.window.decorView.windowToken &&
            view.isAttachedToWindow && view.isShown && view.width > 0 && view.height > 0 &&
            view.getGlobalVisibleRect(rect) && rect.width() == view.width && rect.height() == view.height
    }
    private fun views(root: View): List<View> = buildList {
        add(root); if (root is ViewGroup) for (i in 0 until root.childCount) addAll(views(root.getChildAt(i)))
    }
    private fun phase(name: String) { runner.phase(name, Bundle().apply { putString("cloudflare_case", ControlCloudflareGuard.CONTRACT) }) }
    private fun <T> main(block: () -> T): T = ControlPhysicalUi.main(runner, block)
    private fun await(block: () -> Boolean) { while (!block()) pause() }
    private fun pause() { if (Thread.currentThread().isInterrupted) error("CF_INTERRUPTED_UNKNOWN"); SystemClock.sleep(100) }
    private fun need(condition: Boolean, code: String) { if (!condition) throw IllegalStateException(code) }
}
