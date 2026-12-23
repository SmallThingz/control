package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ScrollView
import android.widget.TextView
import dev.aicore.app.R
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import smallthingz.ui.components.NativeLabeledTextField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class,
    qualifiers = "en-rUS-w380dp-h297dp-notnight-mdpi",
    instrumentedPackages = ["smallthingz.ui.animation.view"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneQuickConnectionHostTest {
    class Host : Activity() {
        override fun onCreate(state: Bundle?) {
            setTheme(android.R.style.Theme_Material_Light_NoActionBar)
            super.onCreate(state)
        }
    }

    @Test fun compactRowsCopyOnlyTheCurrentlyBoundLivePair() {
        RuntimeEnvironment.setFontScale(2f)
        val controller = Robolectric.buildActivity(Host::class.java).setup().visible()
        val host = controller.get()
        val first = PhoneTunnel.QuickConnectionDetails(
            "https://first-session.example.invalid/mcp",
            CloudflareOAuthConfig.fallbackClientId("10000000-0000-4000-8000-000000000001"))
        val next = PhoneTunnel.QuickConnectionDetails(
            "https://second-session.example.invalid/mcp",
            CloudflareOAuthConfig.fallbackClientId("10000000-0000-4000-8000-000000000002"))
        var live: PhoneTunnel.QuickConnectionDetails? = first
        val copied = mutableListOf<String>()
        var rejected = 0
        val quick = PhoneQuickConnection(host, inputAllowed = { true }, copy = { copied += it },
            unavailable = { rejected++ }, readLiveDetails = { live })
        try {
            host.setContentView(ScrollView(host).apply {
                setBackgroundColor(PhoneStyle(host).reverbTheme.palette.surface)
                addView(quick.view, ViewGroup.LayoutParams(-1, -2))
            })
            controller.windowFocusChanged(true)
            quick.bind(visible = true)
            settle()
            assertTrue(quick.view.isAttachedToWindow && quick.view.hasWindowFocus())
            assertEquals(380, host.resources.displayMetrics.widthPixels)
            assertEquals(297, host.resources.displayMetrics.heightPixels)
            assertEquals(2f, host.resources.configuration.fontScale, 0f)
            val url = field(quick.view, host.getString(R.string.rc_cloudflare_server_url))
            val clientId = field(quick.view, host.getString(R.string.rc_cloudflare_oauth_client_id))
            assertPair(quick.view, url, clientId, first)
            val copyLabel = host.getString(R.string.rc_connection_copy)
            clickCopy(url, copyLabel)
            clickCopy(clientId, copyLabel)
            val firstCopies = listOf(first.mcpUrl, first.fallbackClientId)
            assertEquals(firstCopies, copied)
            assertEquals(0, rejected)

            live = null
            clickCopy(url, copyLabel)
            clickCopy(clientId, copyLabel)
            assertEquals(firstCopies, copied)
            assertEquals(2, rejected)

            live = next
            assertPair(quick.view, url, clientId, first)
            clickCopy(url, copyLabel)
            clickCopy(clientId, copyLabel)
            assertEquals(firstCopies, copied)
            assertEquals(4, rejected)

            quick.bind(visible = true)
            settle()
            assertPair(quick.view, url, clientId, next)
            clickCopy(url, copyLabel)
            capture(host, "quick-restarted-url")
            clickCopy(clientId, copyLabel)
            capture(host, "quick-restarted-client-id")
            assertEquals(firstCopies + listOf(next.mcpUrl, next.fallbackClientId), copied)
            assertEquals(4, rejected)

            quick.bind(visible = false)
            settle()
            assertFalse(quick.view.isShown)
            assertTrue(shownFields(quick.view).isEmpty())

            live = null
            quick.bind(visible = true)
            settle()
            assertTrue(quick.view.isShown)
            assertTrue(shownFields(quick.view).isEmpty())
            assertTrue(descendants(quick.view).filterIsInstance<TextView>().any {
                it.isShown && it.text.toString() == host.getString(R.string.rc_cloudflare_quick_help)
            })
        } finally {
            quick.close()
            controller.pause().stop().destroy()
        }
    }

    @Test fun endpointChangesRebindSettingsEvenWhenSessionStatusDoesNotRender() {
        val controller = Robolectric.buildActivity(Host::class.java).setup().visible()
        val host = controller.get()
        val tunnel = PhoneTunnel
        val fixtureLease = PendingOAuthLease("a".repeat(64), 1, 18766, 18765,
            File("10000000-0000-4000-8000-000000000001"))
        val origin = "https://quick-publication.example.invalid"
        val owner = Any()
        val port = object : PhoneTunnel.QuickOwnerPort {
            override fun ownsLease(lease: PendingOAuthLease) = lease === fixtureLease

            override fun retireLease(owner: Any, ticket: Long, lease: PendingOAuthLease,
                phase: QuickLinkPhase, finished: () -> Unit) = error("Fixture never starts a connector")

            override fun onState(owner: Any, ticket: Long, lease: PendingOAuthLease?,
                state: PhoneTunnel.State, phase: QuickLinkPhase) = Unit
        }
        // Exercise the real publisher on a serial worker without starting a connector or listener.
        val attemptType = Class.forName(tunnel.javaClass.name + "\$QuickAttempt")
        val runType = Class.forName(tunnel.javaClass.name + "\$QuickRun")
        val attempt = attemptType.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(1L, fixtureLease)
        val run = runType.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(owner, port, attempt)
        @Suppress("UNCHECKED_CAST")
        val currentRun = tunnel.javaClass.getDeclaredField("quick").apply { isAccessible = true }
            .get(tunnel) as AtomicReference<Any?>
        val worker = PhoneTunnelScheduler(stopped = { currentRun.get() == null })
        val publish = tunnel.javaClass.getDeclaredMethod("publishQuick", runType, attemptType,
            PhoneTunnel.State::class.java, String::class.java).apply { isAccessible = true }
        fun onWorker(block: () -> Unit) {
            val task = FutureTask(block, Unit)
            worker.execute { task.run() }
            task.get(5, TimeUnit.SECONDS)
        }
        fun publish(state: PhoneTunnel.State, endpoint: String?) =
            onWorker { publish.invoke(tunnel, run, attempt, state, endpoint) }

        val quick = PhoneQuickConnection(host, inputAllowed = { true }, copy = {}, unavailable = {})
        val renderedPairs = mutableListOf<List<String>>()
        val expectedPair = listOf("$origin/mcp", checkNotNull(fixtureLease.quickFallbackClientId))
        val observer = BridgeAvailabilityService.observe {
            quick.bind(visible = true)
            renderedPairs += shownFields(quick.view).map { it.editor.text.toString() }
        }

        try {
            host.setContentView(quick.view)
            assertTrue(currentRun.compareAndSet(null, run))
            publish(PhoneTunnel.State.CONNECTED, origin)
            quick.bind(visible = true)
            settle()
            assertEquals(2, shownFields(quick.view).size)

            val readyRenders = renderedPairs.size
            publish(PhoneTunnel.State.CONNECTED, origin)
            settle()
            assertEquals(readyRenders, renderedPairs.size)

            publish(PhoneTunnel.State.STARTING, null)
            settle()
            assertTrue("Readiness loss refreshes the visible Quick fields", shownFields(quick.view).isEmpty())

            publish(PhoneTunnel.State.CONNECTED, origin)
            settle()
            assertEquals(2, shownFields(quick.view).size)

            // An unrelated render can see the outage while status callbacks still see CONNECTED
            // on both sides of it. Endpoint notifications must rebind to the final live pair.
            val previousState = tunnel.state
            publish(PhoneTunnel.State.STARTING, null)
            quick.bind(visible = true)
            assertTrue(shownFields(quick.view).isEmpty())
            publish(PhoneTunnel.State.CONNECTED, origin)
            publish(PhoneTunnel.State.STARTING, null)
            publish(PhoneTunnel.State.CONNECTED, origin)
            assertEquals(previousState, tunnel.state)
            renderedPairs.clear()
            settle()
            assertTrue(renderedPairs.isNotEmpty())
            assertTrue(renderedPairs.all { it == expectedPair })
            assertEquals(2, shownFields(quick.view).size)
        } finally {
            observer.close()
            onWorker {
                if (currentRun.get() === run) {
                    publish.invoke(tunnel, run, attempt, PhoneTunnel.State.STOPPED, null)
                    currentRun.set(null)
                }
            }
            quick.close()
            controller.pause().stop().destroy()
        }
    }

    private fun assertPair(root: View, url: NativeLabeledTextField, clientId: NativeLabeledTextField,
        expected: PhoneTunnel.QuickConnectionDetails) {
        assertEquals(listOf(url, clientId), shownFields(root))
        assertEquals(expected.mcpUrl, url.editor.text.toString())
        assertEquals(expected.fallbackClientId, clientId.editor.text.toString())
    }

    private fun field(root: View, label: String) = shownFields(root).single {
        val node = it.editor.createAccessibilityNodeInfo()
        try {
            node.hintText?.toString() == label
        } finally {
            node.recycle()
        }
    }

    private fun shownFields(root: View) =
        descendants(root).filterIsInstance<NativeLabeledTextField>().filter { it.isShown }

    private fun clickCopy(field: NativeLabeledTextField, label: String) {
        val trailing = field.trailingHost
        trailing.requestRectangleOnScreen(Rect(0, 0, trailing.width, trailing.height), true)
        settle()
        val action = descendants(trailing).single { view ->
            val node = view.createAccessibilityNodeInfo()
            try {
                node != null && node.isVisibleToUser && node.isEnabled &&
                    node.contentDescription?.toString() == label &&
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK in node.actionList
            } finally {
                node?.recycle()
            }
        }
        val bounds = Rect()
        assertTrue(action.getGlobalVisibleRect(bounds))
        assertEquals(action.width, bounds.width())
        assertEquals(action.height, bounds.height())
        assertTrue(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        settle()
    }

    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) {
            (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        } else emptyList()

    private fun capture(host: Activity, name: String) {
        val directory = System.getProperty("control.quickConnection.output") ?: return
        val decor = host.window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try {
            decor.draw(Canvas(bitmap))
            Files.newOutputStream(Path.of(directory, "$name.png")).use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun settle() =
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
}
