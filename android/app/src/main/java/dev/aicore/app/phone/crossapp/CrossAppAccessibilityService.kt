package dev.aicore.app.phone.crossapp

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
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
    private var nextWindowGeneration = 0L
    private val windowGenerations = linkedMapOf<Int, Long>()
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
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            (event.windowChanges and (AccessibilityEvent.WINDOWS_CHANGE_ADDED or
                AccessibilityEvent.WINDOWS_CHANGE_REMOVED)) != 0
        ) {
            if (event.windowId >= 0) rememberWindowGeneration(event.windowId, changed = true)
        }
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
            if (!enabled) synchronized(windowGenerations) { windowGenerations.clear() }
        }.isSuccess
    }

    internal fun currentWindow(
        packageName: String?, done: (CrossAppWindowObservation?) -> Unit,
    ) {
        query({ withWindow(packageName) { observation, _ -> observation } }, done)
    }

    internal fun inspect(window: CrossAppWindow, active: () -> Boolean, done: (CrossAppInspection?) -> Unit) {
        query({
            if (!active()) null else withMatchedWindow(window) { observation, root ->
                inspectWindow(observation.window, root, active)
            }
        }) { result -> done(result?.takeIf { canAccessWindow() }) }
    }

    internal fun windowInventory(active: () -> Boolean, done: (List<CrossAppWindowObservation>?) -> Unit) {
        query({
            if (!active()) null else withReportedWindows { reported ->
                val result = mutableListOf<CrossAppWindowObservation>()
                val deadline = SystemClock.elapsedRealtime() + inspectionMillis
                for ((displayId, candidate) in reported.take(windowScanLimit)) {
                    if (!active()) return@withReportedWindows null
                    if (SystemClock.elapsedRealtime() >= deadline) break
                    withTargetWindow(candidate, displayId, reported) { observation, _ -> result.add(observation) }
                    if (result.size == CrossAppWindowReferences.limit) break
                }
                result.takeIf { active() }
            }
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
        else if (window.target != null) CrossAppInspection(window, nodes.unambiguous(itemLimit))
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
            val inspection = withMatchedWindow(window) { observation, root ->
                inspectWindow(observation.window, root, active)
            }
            if (inspection?.contains(expected) != true) return@query CrossAppOutcome.UNAVAILABLE
            if (expected.navigation) {
                if (window.target != null) return@query CrossAppOutcome.UNAVAILABLE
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
            withMatchedWindow(window) { observation, root ->
                val current = observation.window
                withNode(root, current, expected.path) { node ->
                    val action = operation.platformAction()
                    val fresh = if (node.refresh()) describe(node, expected.path, current) else null
                    if (fresh == null || !expected.matches(fresh, allowMove = current.target != null) ||
                        operation !in expected.actions ||
                        current.target != null && operation == CrossAppOperation.PRESS_ENTER &&
                        (!observation.inputFocused || !node.isFocused)
                    ) {
                        CrossAppOutcome.UNAVAILABLE
                    } else if (!active()) {
                        CrossAppOutcome.CANCELLED
                    } else {
                        // A false from the framework can also mean a timed-out result after dispatch.
                        val arguments = if (operation == CrossAppOperation.SET_TEXT) Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                        } else null
                        if (!canAccessWindow() || !windowGenerationCurrent(current) || !tryDispatchInput()) {
                            return@withNode CrossAppOutcome.CANCELLED
                        }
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
        withMatchedWindow(window) { _, _ ->
            if (!node.refresh() || node.windowId != window.id ||
                node.packageName?.toString() != window.packageName || !node.isVisibleToUser || !node.ordinaryEditable()) {
                return@withMatchedWindow null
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

    private fun rememberWindowGeneration(id: Int, changed: Boolean = false): Long = synchronized(windowGenerations) {
        val previous = windowGenerations.remove(id)
        val generation = if (!changed && previous != null) previous else ++nextWindowGeneration
        windowGenerations[id] = generation
        if (windowGenerations.size > rememberedWindowLimit) {
            windowGenerations.remove(windowGenerations.keys.first())
        }
        generation
    }

    private fun windowGenerationCurrent(window: CrossAppWindow): Boolean {
        val target = window.target ?: return true
        return synchronized(windowGenerations) { windowGenerations[window.id] == target.windowGeneration } &&
            getSystemService(DisplayManager::class.java)?.getDisplay(target.displayId)?.isValid == true
    }

    @Suppress("DEPRECATION")
    private fun <T> withReportedWindows(use: (List<Pair<Int, AccessibilityWindowInfo>>) -> T?): T? {
        if (!canAccessWindow()) return null
        val reported = if (Build.VERSION.SDK_INT >= 30) {
            val all = windowsOnAllDisplays
            buildList {
                for (index in 0 until all.size()) {
                    val display = all.keyAt(index)
                    all.valueAt(index).forEach { add(display to it) }
                }
            }
        } else windows.map { Display.DEFAULT_DISPLAY to it }
        return try { use(reported) } finally { reported.forEach { it.second.recycle() } }
    }

    @Suppress("DEPRECATION")
    private fun <T> withTargetWindow(
        app: AccessibilityWindowInfo, displayId: Int, reported: List<Pair<Int, AccessibilityWindowInfo>>,
        use: (CrossAppWindowObservation, AccessibilityNodeInfo) -> T?,
    ): T? {
        if (displayId < 0 || (Build.VERSION.SDK_INT >= 30 && app.displayId != displayId) ||
            app.type != AccessibilityWindowInfo.TYPE_APPLICATION || app.isInPictureInPictureMode
        ) return null
        val bounds = Rect().also(app::getBoundsInScreen)
        if (bounds.isEmpty) return null
        val visibleRegions = visibleRegions(app, displayId, reported)
        if (visibleRegions.isEmpty()) return null
        val generation = rememberWindowGeneration(app.id)
        val root = app.root ?: return null
        try {
            if (!root.refresh()) return null
            val actualPackage = root.packageName?.toString() ?: return null
            if (!ordinaryPackage(actualPackage) || root.windowId != app.id ||
                !root.isVisibleToUser || root.isProtected()
            ) return null
            val uid = runCatching { packageManager.getApplicationInfo(actualPackage, 0).uid }.getOrNull()
                ?: return null
            val identity = CrossAppWindowIdentity(displayId, uid, generation, ObservedIdentity(root),
                if (Build.VERSION.SDK_INT >= 33) root.uniqueId else null)
            val window = CrossAppWindow(actualPackage, app.id, bounds.value(), identity, visibleRegions)
            if (!windowGenerationCurrent(window)) return null
            return use(CrossAppWindowObservation(window, if (app.isFocused) app.id else -1,
                SystemClock.uptimeMillis()), root)
        } finally { root.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun visibleRegions(
        app: AccessibilityWindowInfo, displayId: Int, reported: List<Pair<Int, AccessibilityWindowInfo>>,
    ): List<CrossAppBounds> {
        fun AccessibilityWindowInfo.touchableRegion(): Region =
            if (Build.VERSION.SDK_INT >= 33) Region().also(::getRegionInScreen)
            else Region(Rect().also(::getBoundsInScreen))

        val visible = app.touchableRegion()
        for ((display, window) in reported) {
            if (display == displayId && window.layer > app.layer) {
                visible.op(window.touchableRegion(), Region.Op.DIFFERENCE)
                if (visible.isEmpty) return emptyList()
            }
        }
        val iterator = RegionIterator(visible)
        val rect = Rect()
        return buildList {
            while (size < windowScanLimit && iterator.next(rect)) add(rect.value())
        }
    }

    private fun <T> withMatchedWindow(
        expected: CrossAppWindow, use: (CrossAppWindowObservation, AccessibilityNodeInfo) -> T?,
    ): T? {
        val target = expected.target
        if (target == null) return withWindow(expected.packageName) { observation, root ->
            if (expected.matches(observation.window)) use(observation, root) else null
        }
        if (!windowGenerationCurrent(expected)) return null
        return withReportedWindows { reported ->
            val app = reported.singleOrNull { (display, window) ->
                display == target.displayId && window.id == expected.id
            }?.second ?: return@withReportedWindows null
            withTargetWindow(app, target.displayId, reported) { observation, root ->
                if (expected.matches(observation.window)) use(observation, root) else null
            }
        }
    }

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
        if (bounds.isEmpty || !Rect.intersects(bounds, window.bounds.rect()) ||
            window.visibleRegions?.none { Rect.intersects(bounds, it.rect()) } == true
        ) return null
        val label = sourceLabel ?: "Scroll area"
        return CrossAppNode(path, if (Build.VERSION.SDK_INT >= 33) node.uniqueId else null, node.viewIdResourceName,
            node.className?.toString().orEmpty(), bounds.value(), label, actions, ObservedIdentity(node),
            inputFingerprint = if (node.isEditable) fingerprint(node.text?.toString().orEmpty()) else null,
            stateFingerprint = if (window.target == null) null else fingerprint(buildString {
                append(node.isCheckable).append(':').append(node.isChecked).append(':').append(node.isSelected)
                if (Build.VERSION.SDK_INT >= 30) append('\n').append(node.stateDescription)
                if (!node.isEditable) append('\n').append(node.text)
            }),
        )
    }

    private fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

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
        val providerActions = listOf("android.service.credentials.CredentialProviderService",
            "android.service.credentials.system.CredentialProviderService", "android.service.autofill.AutofillService")
        if (providerActions.any { action ->
                packageManager.queryIntentServices(Intent(action).setPackage(candidate), 0).isNotEmpty()
            }
        ) return false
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
        CrossAppOperation.SNAPSHOT, CrossAppOperation.WINDOWS -> error("An inspection cannot perform an Android action.")
    }

    internal companion object {
        @Volatile var connected: CrossAppAccessibilityService? = null
            private set
        private const val inspectionMillis = 750L
        private const val depthLimit = 12
        private const val nodeLimit = 128
        private const val windowScanLimit = 48
        private const val rememberedWindowLimit = 128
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
