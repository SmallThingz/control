package dev.aicore.app.phone.crossapp

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.Executors
import java.security.MessageDigest
import dev.aicore.app.phone.BridgeAvailabilityService

/** The system binding supplies access. Only the explicitly running session can request a read or action. */
class CrossAppAccessibilityService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    internal var windowChanged: ((focusChangedWindowId: Int?, windowStatePackage: String?, eventUptime: Long) -> Unit)? = null
    internal var contentChanged: ((windowId: Int, packageName: String?) -> Unit)? = null
    internal var disconnected: (() -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val config = serviceInfo ?: return
        if ((config.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT) == 0) return
        config.eventTypes = 0
        config.flags = config.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        serviceInfo = config
        connected?.detach()
        connected = this
        BridgeAvailabilityService.appControlReadinessChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (connected !== this) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED || event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
            contentChanged?.invoke(event.windowId, event.packageName?.toString())
            return
        }
        val focusChanged = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            (event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_FOCUSED) != 0
        val statePackage = event.packageName?.toString().takeIf { event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED }
        windowChanged?.invoke(event.windowId.takeIf { focusChanged }, statePackage, event.eventTime)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        detach()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        detach()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun detach() {
        if (connected === this) { watchSession(false); connected = null }
        val notify = disconnected
        disconnected = null
        windowChanged = null
        contentChanged = null
        notify?.invoke()
        BridgeAvailabilityService.appControlReadinessChanged()
    }

    internal fun watchSession(enabled: Boolean): Boolean {
        if (connected !== this) return false
        return runCatching {
            val config = checkNotNull(serviceInfo)
            config.eventTypes = if (enabled) sessionEvents else 0
            serviceInfo = config
        }.isSuccess
    }

    internal fun currentWindow(
        packageName: String?, done: (CrossAppWindowObservation?) -> Unit,
    ) {
        query({ withWindow(packageName) { observation, _ -> observation } }, done)
    }

    internal fun inspect(packageName: String, active: () -> Boolean, done: (CrossAppInspection?) -> Unit) {
        query({
            if (!active()) null else withWindow(packageName) { observation, root -> inspectWindow(observation.window, root, active) }
        }) { result -> done(result?.takeIf { canAccessWindow() }) }
    }

    @Suppress("DEPRECATION")
    private fun inspectWindow(window: CrossAppWindow, root: AccessibilityNodeInfo, active: () -> Boolean): CrossAppInspection? {
        val nodes = mutableListOf<CrossAppNode>()
        var childReads = 0
        var incomplete = false
        var sensitiveWindow = false
        val deadline = SystemClock.elapsedRealtime() + inspectionMillis

        fun visit(node: AccessibilityNodeInfo, path: List<Int>) {
            if (!active() || SystemClock.elapsedRealtime() >= deadline) return
            if (!node.isVisibleToUser || node.windowId != window.id || node.packageName?.toString() != window.packageName) return
            if (node.isSensitive()) { sensitiveWindow = true; return }
            if (node.isProtected()) return
            describe(node, path, window)?.let(nodes::add)
            for (index in 0 until node.childCount) {
                if (!active() || SystemClock.elapsedRealtime() >= deadline) break
                if (incomplete || path.size >= depthLimit || childReads++ >= nodeLimit) {
                    incomplete = true
                    break
                }
                val child = node.getChild(index) ?: continue
                try { visit(child, path + index) } finally { child.recycle() }
            }
        }

        visit(root, emptyList())
        return if (incomplete || sensitiveWindow || !active() || SystemClock.elapsedRealtime() >= deadline) null
        else {
            val navigation = CrossAppNode(emptyList(), null, null, "Window navigation", window.bounds,
                "System navigation", setOf(CrossAppOperation.BACK, CrossAppOperation.HOME, CrossAppOperation.RECENTS),
                NavigationIdentity(window), navigation = true)
            CrossAppInspection(window, (listOf(navigation) + nodes).unambiguous(itemLimit))
        }
    }

    internal fun act(
        window: CrossAppWindow,
        expected: CrossAppNode,
        operation: CrossAppOperation,
        text: String?,
        active: () -> Boolean,
        tryDispatchInput: () -> Boolean,
        done: (CrossAppOutcome?) -> Unit,
    ) {
        query({
            if (!active()) return@query CrossAppOutcome.CANCELLED
            val inspection = withWindow(window.packageName) { observation, root ->
                if (observation.window == window) inspectWindow(window, root, active) else null
            }
            if (inspection?.nodes?.contains(expected) != true) return@query CrossAppOutcome.UNAVAILABLE
            if (expected.navigation) {
                return@query withWindow(window.packageName) { observation, _ ->
                    val global = when (operation) {
                        CrossAppOperation.BACK -> GLOBAL_ACTION_BACK
                        CrossAppOperation.HOME -> GLOBAL_ACTION_HOME
                        CrossAppOperation.RECENTS -> GLOBAL_ACTION_RECENTS
                        else -> return@withWindow CrossAppOutcome.UNAVAILABLE
                    }
                    if (observation.window != window || operation !in expected.actions) CrossAppOutcome.UNAVAILABLE
                    else if (!canAccessWindow() || !tryDispatchInput()) CrossAppOutcome.CANCELLED
                    else if (runCatching { performGlobalAction(global) }.getOrNull() == true) CrossAppOutcome.COMPLETED
                    else CrossAppOutcome.UNKNOWN
                }
            }
            withWindow(window.packageName) { observation, root ->
                val current = observation.window
                if (current != window) CrossAppOutcome.UNAVAILABLE else withNode(root, current, expected.path) { node ->
                    val action = operation.platformAction()
                    val fresh = if (node.refresh()) describe(node, expected.path, current) else null
                    if (fresh != expected || operation !in expected.actions) {
                        CrossAppOutcome.UNAVAILABLE
                    } else if (!active()) {
                        CrossAppOutcome.CANCELLED
                    } else {
                        // A false from the framework can also mean a timed-out result after dispatch.
                        val arguments = if (operation == CrossAppOperation.SET_TEXT) Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                        } else null
                        if (!canAccessWindow() || !tryDispatchInput()) return@withNode CrossAppOutcome.CANCELLED
                        val accepted = runCatching { node.performAction(action.id, arguments) }.getOrNull() == true
                        when {
                            !accepted -> CrossAppOutcome.UNKNOWN
                            operation == CrossAppOperation.SET_TEXT -> textReplacementOutcome(requireNotNull(text)) {
                                readUpdatedText(current, node)
                            }
                            else -> CrossAppOutcome.COMPLETED
                        }
                    }
                }
            }
        }, done)
    }

    private fun readUpdatedText(window: CrossAppWindow, node: AccessibilityNodeInfo): String? =
        withWindow(window.packageName) { observation, _ ->
            if (observation.window != window || !node.refresh() || node.windowId != window.id ||
                node.packageName?.toString() != window.packageName || !node.isVisibleToUser || !node.ordinaryEditable()) {
                return@withWindow null
            }
            if (node.isShowingHintText) "" else node.text?.toString()
        }

    private fun <T> query(read: () -> T?, done: (T?) -> Unit) {
        if (connected !== this) { done(null); return }
        worker.execute {
            val result = runCatching(read).getOrNull()
            main.post { done(result.takeIf { connected === this }) }
        }
    }

    private fun canAccessWindow(): Boolean =
        connected === this && crossAppScreenOpen() && crossAppPermissionGranted() == true && connected === this

    @Suppress("DEPRECATION")
    private fun <T> withWindow(
        packageName: String?, use: (CrossAppWindowObservation, AccessibilityNodeInfo) -> T?,
    ): T? {
        if (!canAccessWindow()) return null
        val reported = windows
        val observedAt = SystemClock.uptimeMillis()
        try {
            val focused = reported.singleOrNull { it.isFocused } ?: return null
            val app = focused.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
            if (app.isInPictureInPictureMode) return null
            val root = app.root ?: return null
            try {
                val actualPackage = root.packageName?.toString() ?: return null
                if (packageName != null && actualPackage != packageName) return null
                if (!ordinaryPackage(actualPackage) || root.windowId != app.id || root.isProtected()) return null
                val bounds = Rect().also(app::getBoundsInScreen)
                if (bounds.isEmpty) return null
                val window = CrossAppWindow(actualPackage, app.id, bounds.value())
                return use(CrossAppWindowObservation(window, focused.id, observedAt), root)
            } finally { root.recycle() }
        } finally { reported.forEach(AccessibilityWindowInfo::recycle) }
    }

    @Suppress("DEPRECATION")
    private fun <T> withNode(root: AccessibilityNodeInfo, window: CrossAppWindow, path: List<Int>, use: (AccessibilityNodeInfo) -> T): T? {
        var current = root
        try {
            for (index in path) {
                if (current.windowId != window.id || current.packageName?.toString() != window.packageName ||
                    !current.isVisibleToUser || current.isProtected()) return null
                val child = current.getChild(index) ?: return null
                if (current !== root) current.recycle()
                current = child
            }
            return use(current)
        } finally { if (current !== root) current.recycle() }
    }

    private fun describe(node: AccessibilityNodeInfo, path: List<Int>, window: CrossAppWindow): CrossAppNode? {
        if (!node.isEnabled || !node.isVisibleToUser || node.isProtected() || node.windowId != window.id ||
            node.packageName?.toString() != window.packageName) return null
        val actions = node.actionList.mapNotNullTo(linkedSetOf()) {
            when (it.id) {
                AccessibilityAction.ACTION_SET_TEXT.id -> CrossAppOperation.SET_TEXT.takeIf { node.ordinaryEditable() }
                (if (Build.VERSION.SDK_INT >= 30) AccessibilityAction.ACTION_IME_ENTER.id else -1) ->
                    CrossAppOperation.PRESS_ENTER.takeIf { node.ordinaryEditable() }
                AccessibilityAction.ACTION_CLICK.id -> CrossAppOperation.CLICK
                AccessibilityAction.ACTION_SCROLL_FORWARD.id -> CrossAppOperation.SCROLL_FORWARD
                AccessibilityAction.ACTION_SCROLL_BACKWARD.id -> CrossAppOperation.SCROLL_BACKWARD
                else -> null
            }
        }
        val sourceLabel = (node.contentDescription?.toString()?.takeIf(String::isNotBlank) ?:
            if (node.isEditable) node.hintText?.toString()?.takeIf(String::isNotBlank) ?: "Text field" else node.text?.toString())
            ?.takeIf(String::isNotBlank)
        if (sourceLabel != null && (sourceLabel.length > labelLimit || invisibleCharacters.containsMatchIn(sourceLabel))) return null
        if (sourceLabel == null) actions.remove(CrossAppOperation.CLICK)
        if (actions.isEmpty()) return null
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds.isEmpty || !Rect.intersects(bounds, window.bounds.rect())) return null
        val label = sourceLabel ?: "Scroll area"
        return CrossAppNode(path, if (Build.VERSION.SDK_INT >= 33) node.uniqueId else null, node.viewIdResourceName,
            node.className?.toString().orEmpty(), bounds.value(), label, actions, ObservedIdentity(node),
            if (node.isEditable) MessageDigest.getInstance("SHA-256").digest(node.text?.toString().orEmpty().toByteArray())
                .joinToString("") { "%02x".format(it) } else null)
    }

    private data class NavigationIdentity(val window: CrossAppWindow) : CrossAppNodeIdentity

    private class ObservedIdentity(node: AccessibilityNodeInfo) : CrossAppNodeIdentity {
        // Keep an owned copy with the short-lived reference. The queried nodes are recycled separately.
        @Suppress("DEPRECATION") private val identity = AccessibilityNodeInfo.obtain(node)
        override fun equals(other: Any?): Boolean = other is ObservedIdentity && identity == other.identity
        override fun hashCode(): Int = identity.hashCode()
    }

    private fun AccessibilityNodeInfo.isSensitive() = isPassword ||
        (inputType and 0xfff) in setOf(0x81, 0x91, 0xe1, 0x12) ||
        (Build.VERSION.SDK_INT >= 34 && isAccessibilityDataSensitive)

    private fun AccessibilityNodeInfo.ordinaryEditable() = ordinaryEditable(isEditable, isPassword,
        Build.VERSION.SDK_INT >= 34 && isAccessibilityDataSensitive, inputType)

    private fun AccessibilityNodeInfo.isProtected() = isSensitive()

    private fun ordinaryPackage(candidate: String): Boolean {
        // Permission, credential, installer and administration surfaces are outside app control.
        if (candidate == packageName || candidate in protectedPackages) return false
        val settingsPackage = packageManager.resolveActivity(Intent(Settings.ACTION_SETTINGS), 0)?.activityInfo?.packageName
        if (candidate == settingsPackage) return false
        val installerIntents = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://app.smallthingz.control/package.apk"), "application/vnd.android.package-archive"),
            Intent(Intent.ACTION_INSTALL_PACKAGE, Uri.parse("content://app.smallthingz.control/package.apk")),
            Intent(Intent.ACTION_UNINSTALL_PACKAGE, Uri.parse("package:app.smallthingz.control")),
        )
        val permissionIntents = buildList {
            if (Build.VERSION.SDK_INT >= 30) add(Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, Uri.parse("package:$packageName")))
            if (Build.VERSION.SDK_INT >= 31) add(Intent(Intent.ACTION_MANAGE_UNUSED_APPS))
            if (Build.VERSION.SDK_INT >= 33) add(Intent(Intent.ACTION_SAFETY_CENTER))
        }
        if ((installerIntents + permissionIntents).any { intent ->
            packageManager.queryIntentActivities(intent, 0).any { it.activityInfo.packageName == candidate }
        }) return false
        if (getSystemService(InputMethodManager::class.java)?.inputMethodList?.any { it.packageName == candidate } != false) return false
        val admins = getSystemService(DevicePolicyManager::class.java)?.activeAdmins
        return admins?.none { it.packageName == candidate } != false
    }

    private fun Rect.value() = CrossAppBounds(left, top, right, bottom)
    private fun CrossAppBounds.rect() = Rect(left, top, right, bottom)

    private fun CrossAppOperation.platformAction(): AccessibilityAction = when (this) {
        CrossAppOperation.SET_TEXT -> AccessibilityAction.ACTION_SET_TEXT
        CrossAppOperation.PRESS_ENTER -> if (Build.VERSION.SDK_INT >= 30) AccessibilityAction.ACTION_IME_ENTER
            else error("IME Enter is unavailable")
        CrossAppOperation.CLICK -> AccessibilityAction.ACTION_CLICK
        CrossAppOperation.SCROLL_FORWARD -> AccessibilityAction.ACTION_SCROLL_FORWARD
        CrossAppOperation.SCROLL_BACKWARD -> AccessibilityAction.ACTION_SCROLL_BACKWARD
        CrossAppOperation.BACK, CrossAppOperation.HOME, CrossAppOperation.RECENTS -> error("Navigation uses a guarded global action")
        CrossAppOperation.SNAPSHOT -> error("A snapshot cannot perform an Android action.")
    }

    internal companion object {
        @Volatile var connected: CrossAppAccessibilityService? = null
            private set
        private const val inspectionMillis = 750L
        private const val depthLimit = 12
        private const val nodeLimit = 128
        private const val itemLimit = 12
        private const val labelLimit = 100
        private val protectedPackages = setOf("android", "com.android.systemui", "com.android.settings",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.google.android.packageinstaller", "com.android.certinstaller")
        private val sessionEvents = AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        private val invisibleCharacters = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+")
    }
}

internal fun Context.crossAppScreenOpen(): Boolean =
    getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.let { !it.isKeyguardLocked && !it.isDeviceLocked } == true

/** A missing binding is temporary; only an observed disabled OS grant is a revocation. */
internal fun Context.crossAppPermissionGranted(): Boolean? = runCatching {
    val expected = ComponentName(this, CrossAppAccessibilityService::class.java)
    Settings.Secure.getInt(contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == expected }
}.getOrNull()
