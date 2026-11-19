package dev.aicore.app.phone.crossapp

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.Executors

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
        packageName: String, reviewWindow: CrossAppWindow? = null, done: (CrossAppWindowObservation?) -> Unit,
    ) {
        query({ withWindow(packageName, reviewWindow) { observation, _ -> observation } }, done)
    }

    internal fun inspect(packageName: String, active: () -> Boolean, done: (CrossAppInspection?) -> Unit) {
        query({
            if (!active()) null else withWindow(packageName) { observation, root -> inspectWindow(observation.window, root, active) }
        }, done)
    }

    @Suppress("DEPRECATION")
    private fun inspectWindow(window: CrossAppWindow, root: AccessibilityNodeInfo, active: () -> Boolean): CrossAppInspection? {
        val nodes = mutableListOf<CrossAppNode>()
        var childReads = 0
        var incomplete = false
        val deadline = SystemClock.elapsedRealtime() + inspectionMillis

        fun visit(node: AccessibilityNodeInfo, path: List<Int>) {
            if (!active() || SystemClock.elapsedRealtime() >= deadline) return
            if (!node.isVisibleToUser || node.windowId != window.id || node.packageName?.toString() != window.packageName ||
                node.isProtected()) return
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
        return if (incomplete || !active() || SystemClock.elapsedRealtime() >= deadline) null
        else CrossAppInspection(window, nodes.unambiguous(itemLimit))
    }

    internal fun act(
        window: CrossAppWindow,
        expected: CrossAppNode,
        operation: CrossAppOperation,
        active: () -> Boolean,
        done: (CrossAppOutcome?) -> Unit,
    ) {
        query({
            if (!active()) return@query CrossAppOutcome.CANCELLED
            val inspection = withWindow(window.packageName) { observation, root ->
                if (observation.window == window) inspectWindow(window, root, active) else null
            }
            if (inspection?.nodes?.contains(expected) != true) return@query CrossAppOutcome.UNAVAILABLE
            withWindow(window.packageName) { observation, root ->
                val current = observation.window
                if (current != window) CrossAppOutcome.UNAVAILABLE else withNode(root, current, expected.path) { node ->
                    val action = operation.platformAction()
                    val fresh = if (node.refresh()) describe(node, expected.path, current) else null
                    if (fresh != expected || operation !in expected.actions) {
                        CrossAppOutcome.UNAVAILABLE
                    } else if (!active() || !crossAppScreenOpen()) {
                        CrossAppOutcome.CANCELLED
                    } else {
                        // A false from the framework can also mean a timed-out result after dispatch.
                        if (runCatching { node.performAction(action.id) }.getOrNull() == true) CrossAppOutcome.COMPLETED
                        else CrossAppOutcome.UNKNOWN
                    }
                }
            }
        }, done)
    }

    private fun <T> query(read: () -> T?, done: (T?) -> Unit) {
        if (connected !== this) { done(null); return }
        worker.execute {
            val result = runCatching(read).getOrNull()
            main.post { done(result.takeIf { connected === this }) }
        }
    }

    @Suppress("DEPRECATION")
    private fun <T> withWindow(
        packageName: String, reviewWindow: CrossAppWindow? = null, use: (CrossAppWindowObservation, AccessibilityNodeInfo) -> T?,
    ): T? {
        if (!crossAppScreenOpen()) return null
        val reported = windows
        val observedAt = SystemClock.uptimeMillis()
        try {
            val focused = reported.singleOrNull { it.isFocused } ?: return null
            val app = if (focused.type == AccessibilityWindowInfo.TYPE_APPLICATION) focused else {
                if (reviewWindow == null || !isReviewPanel(focused)) return null
                reported.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
                    ?.takeIf { it.id == reviewWindow.id } ?: return null
            }
            if (app.isInPictureInPictureMode) return null
            val root = app.root ?: return null
            try {
                if (root.packageName?.toString() != packageName || root.windowId != app.id || root.isProtected()) return null
                val bounds = Rect().also(app::getBoundsInScreen)
                if (bounds.isEmpty) return null
                val window = CrossAppWindow(packageName, app.id, bounds.value())
                if (app !== focused && window != reviewWindow) return null
                return use(CrossAppWindowObservation(window, focused.id, observedAt), root)
            } finally { root.recycle() }
        } finally { reported.forEach(AccessibilityWindowInfo::recycle) }
    }

    @Suppress("DEPRECATION")
    private fun isReviewPanel(window: AccessibilityWindowInfo): Boolean {
        if (window.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
            window.title?.toString() != CrossAppReviewPanel.windowTitle) return false
        val root = window.root ?: return false
        return try { root.packageName?.toString() == packageName } finally { root.recycle() }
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
                AccessibilityAction.ACTION_CLICK.id -> CrossAppOperation.CLICK
                AccessibilityAction.ACTION_SCROLL_FORWARD.id -> CrossAppOperation.SCROLL_FORWARD
                AccessibilityAction.ACTION_SCROLL_BACKWARD.id -> CrossAppOperation.SCROLL_BACKWARD
                else -> null
            }
        }
        val sourceLabel = (node.contentDescription?.toString()?.takeIf(String::isNotBlank) ?: node.text?.toString())
            ?.takeIf(String::isNotBlank)
        if (sourceLabel != null && (sourceLabel.length > labelLimit || invisibleCharacters.containsMatchIn(sourceLabel))) return null
        if (sourceLabel == null) actions.remove(CrossAppOperation.CLICK)
        if (actions.isEmpty()) return null
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds.isEmpty || !Rect.intersects(bounds, window.bounds.rect())) return null
        val label = sourceLabel ?: "Scroll area"
        return CrossAppNode(path, if (Build.VERSION.SDK_INT >= 33) node.uniqueId else null, node.viewIdResourceName,
            node.className?.toString().orEmpty(), bounds.value(), label, actions, ObservedIdentity(node))
    }

    private class ObservedIdentity(node: AccessibilityNodeInfo) : CrossAppNodeIdentity {
        // Keep an owned copy with the short-lived reference. The queried nodes are recycled separately.
        @Suppress("DEPRECATION") private val identity = AccessibilityNodeInfo.obtain(node)
        override fun equals(other: Any?): Boolean = other is ObservedIdentity && identity == other.identity
        override fun hashCode(): Int = identity.hashCode()
    }

    private fun AccessibilityNodeInfo.isProtected() = isPassword || isEditable ||
        (Build.VERSION.SDK_INT >= 34 && isAccessibilityDataSensitive)

    private fun Rect.value() = CrossAppBounds(left, top, right, bottom)
    private fun CrossAppBounds.rect() = Rect(left, top, right, bottom)

    private fun CrossAppOperation.platformAction(): AccessibilityAction = when (this) {
        CrossAppOperation.CLICK -> AccessibilityAction.ACTION_CLICK
        CrossAppOperation.SCROLL_FORWARD -> AccessibilityAction.ACTION_SCROLL_FORWARD
        CrossAppOperation.SCROLL_BACKWARD -> AccessibilityAction.ACTION_SCROLL_BACKWARD
        CrossAppOperation.SNAPSHOT -> error("A snapshot cannot perform an Android action.")
    }

    internal companion object {
        var connected: CrossAppAccessibilityService? = null
            private set
        private const val inspectionMillis = 750L
        private const val depthLimit = 12
        private const val nodeLimit = 128
        private const val itemLimit = 12
        private const val labelLimit = 100
        private val sessionEvents = AccessibilityEvent.TYPE_WINDOWS_CHANGED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        private val invisibleCharacters = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+")
    }
}

internal fun Context.crossAppScreenOpen(): Boolean =
    getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
