package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.Base64
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.aicore.app.R
import java.nio.file.Path
import java.time.Duration
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import smallthingz.ui.components.NativePermissionDialog

/** Actual controller and Reverb window; synthetic Process/PEM and intercepted HTTP only.
 * Existing constructor seams drive the real login/parse/catalogue path; no private phase,
 * attempt or catalogue writes. No provider authorization, browser or network claim.
 * Selection/review/Back/Cancel must never invoke confirmation or produce a journal entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, qualifiers = "en-rUS-w420dp-h800dp-mdpi",
    instrumentedPackages = ["smallthingz.ui.animation.view"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class PhoneCloudflareSetupHostPresentationTest {
    class Host : Activity() {
        override fun onCreate(state: Bundle?) {
            setTheme(android.R.style.Theme_Material_Light_NoActionBar)
            super.onCreate(state)
            setContentView(FrameLayout(this))
        }
    }
    private lateinit var controller: ActivityController<Host>
    private lateinit var activity: Host
    private var current: Fixture? = null

    private class Process : java.lang.Process() {
        private val ended = CountDownLatch(1)
        @Volatile private var alive = true
        @Volatile private var code = 0
        private val input = ByteArrayInputStream((loginUrl() + "\n").toByteArray())
        fun finish(value: Int) { code = value; alive = false; ended.countDown() }
        override fun getInputStream() = input
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun isAlive() = alive
        override fun waitFor(): Int { ended.await(); return code }
        override fun waitFor(timeout: Long, unit: TimeUnit) = ended.await(timeout, unit)
        override fun exitValue(): Int { check(!alive); return code }
        override fun destroy() = finish(137)
        override fun destroyForcibly(): java.lang.Process { destroy(); return this }
    }

    private class Worker : AbstractExecutorService() {
        private val tasks = ArrayDeque<Runnable>()
        private var stopped = false
        override fun execute(command: Runnable) { check(!stopped); tasks.add(command) }
        fun runNext() { check(tasks.isNotEmpty()); tasks.removeFirst().run() }
        fun drain() { while (tasks.isNotEmpty()) runNext() }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> { shutdown(); return tasks.toMutableList().also { tasks.clear() } }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && tasks.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
    }

    private inner class Fixture : AutoCloseable {
        val home = Files.createTempDirectory("control-setup-controller-").toFile()
        val process = Process()
        val main = LinkedBlockingQueue<() -> Unit>()
        val worker = Worker()
        val journal = mutableListOf<CloudflareSetupEvent>()
        var journalOpens = 0
        private val journals = object : PhoneCloudflareSetup.Journals {
            override fun history(): List<CloudflareSetupJournalSnapshot> = emptyList()
            override fun open(resume: CloudflareSetupJournalSnapshot?): CloudflareSetupJournal {
                assertNull("This presentation fixture has no resumable history", resume)
                journalOpens++
                return CloudflareSetupJournal { journal += it }
            }
        }
        val requests = mutableListOf<Pair<String, String>>()
        var browserOpened = 0
        var preparedCalls = 0
        var closedCalls = 0
        private val launched = CountDownLatch(1)
        private val login = CloudflareAccountLogin.controlled(
            launch = { ticket, callback ->
                CloudflareLoginProcess.launchOwned(home, ticket, callback, { process }).also { launched.countDown() }
            }, post = { main.add(it) })
        private val http = CloudflareManagementHttp(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath.removePrefix("/client/v4")
            requests += request.method to path
            // Every response is local synthetic data. This interceptor never calls proceed.
            if (request.method == "POST") {
                assertEquals("/accounts/$ACCOUNT/cfd_tunnel", path)
                error("Presentation must never submit a remote mutation")
            }
            assertEquals("GET", request.method)
            val value: Any = when (path) {
                "/zones/$ZONE" -> JSONObject().put("id", ZONE).put("name", "example.invalid").put("status", "active")
                    .put("account", JSONObject().put("id", ACCOUNT).put("name", "Synthetic account"))
                "/accounts/$ACCOUNT/cfd_tunnel" -> JSONArray().put(tunnel(TUNNEL, true)).put(tunnel(LOCAL, false))
                "/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations" -> JSONObject().put("config", configuration())
                "/zones/$ZONE/dns_records" -> if (request.url.queryParameter("name") == HOSTNAME) JSONArray().put(
                    JSONObject().put("id", DNS).put("name", HOSTNAME).put("type", "CNAME")
                        .put("content", "$TUNNEL.cfargotunnel.com").put("proxied", true)) else JSONArray()
                else -> error("Unexpected synthetic operation")
            }
            val envelope = JSONObject().put("success", true).put("result", value)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("synthetic")
                .body(envelope.toString().toResponseBody("application/json".toMediaType())).build()
        }.build())
        val setup = PhoneCloudflareSetup(login, SERVICE, journals, http, worker) { main.add(it) }
        var attachment = setup.attach(activity,
            onOpenBrowser = { assertEquals(loginUrl(), it); browserOpened++; true },
            onPrepared = { _, _ -> preparedCalls++; false }, onClosed = { closedCalls++ })

        fun begin() {
            click(dialog(), R.string.rc_cloudflare_sign_in)
            assertTrue(launched.await(3, TimeUnit.SECONDS))
            until { browserOpened == 1 }
            assertTrue(process.isAlive)
        }

        fun finishLogin() {
            val directory = home.resolve(".cloudflared").also { check(it.mkdir()) }
            directory.resolve("cert.pem").writeBytes(syntheticPem())
            process.finish(0)
            until { setup.phase == PhoneCloudflareSetup.Phase.LOADING }
            assertFalse(home.exists())
        }

        fun choices() {
            begin(); finishLogin(); worker.runNext()
            until { setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
            assertTrue(requests.all { it.first == "GET" })
            assertTrue(journal.isEmpty())
            assertEquals("Browsing choices must not open a journal", 0, journalOpens)
        }

        fun until(predicate: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!predicate() && System.nanoTime() < deadline) main.poll(100, TimeUnit.MILLISECONDS)?.invoke()
            assertTrue("bounded controller delivery", predicate())
        }

        override fun close() {
            setup.close()
            process.finish(137)
            worker.drain()
            if (launched.count != 0L) {
                // No child ever owned this directory; only remove our still-empty fixture home.
                assertTrue(home.listFiles().orEmpty().isEmpty())
                Files.deleteIfExists(home.toPath())
            } else until { !home.exists() }
            while (true) (main.poll() ?: break).invoke()
            assertFalse(process.isAlive)
            assertTrue(worker.isTerminated)
            assertEquals("Selection/review/Cancel never opens a journal", 0, journalOpens)
            assertTrue(journal.isEmpty())
        }
    }


    private fun start(compact: Boolean): Fixture {
        for (type in listOf(PhoneCloudflareSetup::class.java, CloudflareAccountLogin::class.java,
            CloudflareLoginProcess::class.java, CloudflareCertificateSession::class.java,
            CloudflareManagementClient::class.java, CloudflareNamedSetup::class.java)) bind(type, "control.cfPresentation.overlay")
        bind(R::class.java, "control.cfPresentation.rclasses")
        bind(PhoneCloudflareSetupHostPresentationTest::class.java, "control.cfPresentation.fixtureClasses")
        val shared = Path.of(System.getProperty("control.cfPresentation.sharedJar")).toRealPath()
        val entry = NativePermissionDialog::class.java.name.replace('.', '/') + ".class"
        assertEquals("jar:" + shared.toUri().toURL() + "!/" + entry,
            requireNotNull(NativePermissionDialog::class.java.getResource("/" + entry)).toString())
        RuntimeEnvironment.setQualifiers(if (compact) "en-rUS-w380dp-h297dp-mdpi" else "en-rUS-w420dp-h800dp-mdpi")
        RuntimeEnvironment.setFontScale(if (compact) 2f else 1f)
        controller = Robolectric.buildActivity(Host::class.java).setup().visible()
        activity = controller.get()
        controller.windowFocusChanged(true)
        settle()
        return Fixture().also { current = it }
    }

    @Test fun selectionReviewBackCancel() {
        val f = start(false)
        f.choices()
        val choosing = dialog()
        assertFalse(action(choosing, R.string.rc_onboarding_continue).isEnabled)
        val selected = choice(choosing, activity.getString(R.string.rc_cloudflare_use_connection) + "\nhttps://" + HOSTNAME)
        reveal(selected)
        activate(selected)
        assertTrue(selected.createAccessibilityNodeInfo().isChecked)
        assertTrue(action(choosing, R.string.rc_onboarding_continue).isEnabled)
        val reads = f.requests.toList()
        capture(choosing, "01-selected-existing")
        click(choosing, R.string.rc_onboarding_continue)
        assertEquals(PhoneCloudflareSetup.Phase.REVIEW, f.setup.phase)
        val review = dialog()
        assertTrue(descendants(review.window!!.decorView).filterIsInstance<TextView>().any {
            it.text.toString() == activity.getString(R.string.rc_cloudflare_confirm_use, "https://" + HOSTNAME)
        })
        capture(review, "02-review-existing")
        val retiredReviewAction = action(review, R.string.rc_cloudflare_use_connection)
        click(review, R.string.rc_browser_back)
        val returned = dialog()
        assertTrue(choice(returned, activity.getString(R.string.rc_cloudflare_use_connection) + "\nhttps://" + HOSTNAME)
            .createAccessibilityNodeInfo().isChecked)
        retiredReviewAction.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(PhoneCloudflareSetup.Phase.CHOOSING, f.setup.phase)
        assertEquals(reads, f.requests)
        assertTrue(f.journal.isEmpty())
        click(returned, R.string.rc_main_cancel)
        assertEquals(PhoneCloudflareSetup.Phase.CLOSED, f.setup.phase)
        assertFalse(returned.isShowing)
        assertEquals(1, f.closedCalls)
        assertEquals(0, f.preparedCalls)
        assertEquals(reads, f.requests)
        assertTrue(f.journal.isEmpty())
    }

    @Test fun compactFontTwoSelectionAndReview() {
        val f = start(true)
        f.choices()
        assertEquals(380, activity.resources.displayMetrics.widthPixels)
        assertEquals(297, activity.resources.displayMetrics.heightPixels)
        assertEquals(2f, activity.resources.configuration.fontScale, 0f)
        val choosing = dialog()
        val decor = choosing.window!!.decorView
        assertTrue(decor.width <= 380 && decor.height <= 297)
        assertEquals(2f, decor.resources.configuration.fontScale, 0f)
        val selected = descendants(decor).filterIsInstance<TextView>().single {
            it.isClickable && it.text.toString().startsWith(activity.getString(R.string.rc_cloudflare_create_connection) + "\n")
        }
        assertTrue("Choice uses actual enlarged typography", selected.textSize > 20f)
        reveal(selected)
        val choiceVisible = Rect()
        assertTrue("Actual selectable row is in the scroll viewport", selected.getGlobalVisibleRect(choiceVisible))
        activate(selected)
        assertTrue(selected.createAccessibilityNodeInfo().isChecked)
        reachable(action(choosing, R.string.rc_main_cancel))
        reachable(action(choosing, R.string.rc_onboarding_continue))
        capture(choosing, "03-compact-font2-selection")
        val reads = f.requests.toList()
        click(choosing, R.string.rc_onboarding_continue)
        val review = dialog()
        descendants(review.window!!.decorView).filterIsInstance<ScrollView>().forEach { it.fullScroll(View.FOCUS_DOWN) }
        settle()
        reachable(action(review, R.string.rc_browser_back))
        reachable(action(review, R.string.rc_cloudflare_create_connection))
        capture(review, "04-compact-font2-review")
        click(review, R.string.rc_browser_back)
        click(dialog(), R.string.rc_main_cancel)
        assertEquals(PhoneCloudflareSetup.Phase.CLOSED, f.setup.phase)
        assertEquals(reads, f.requests)
        assertTrue(f.journal.isEmpty())
        assertEquals(0, f.preparedCalls)
    }

    private fun dialog(): Dialog {
        settle()
        val result = requireNotNull(ShadowDialog.getLatestDialog())
        assertTrue(result.isShowing)
        controller.windowFocusChanged(false)
        val decor = result.window!!.decorView
        val root: ShadowViewRootImpl = Shadow.extract(decor.parent)
        root.callWindowFocusChanged(true)
        settle()
        assertTrue(decor.hasWindowFocus())
        assertFalse(activity.hasWindowFocus())
        return result
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun choice(dialog: Dialog, label: String): View = descendants(dialog.window!!.decorView).single {
        it.isClickable && it is TextView && it.text.toString() == label
    }
    private fun action(dialog: Dialog, id: Int): View = descendants(dialog.window!!.decorView).single {
        val node = it.createAccessibilityNodeInfo()
        it.isClickable && (node?.contentDescription?.toString() == activity.getString(id) ||
            node?.text?.toString() == activity.getString(id))
    }
    private fun reveal(view: View) { view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true); settle() }
    private fun activate(view: View) {
        assertTrue(view.isEnabled && view.isShown && view.isAttachedToWindow)
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        settle()
    }
    private fun click(dialog: Dialog, id: Int) = activate(action(dialog, id))
    private fun reachable(view: View) {
        val visible = Rect()
        assertTrue(view.getGlobalVisibleRect(visible))
        assertEquals(view.width, visible.width())
        assertEquals(view.height, visible.height())
        assertTrue(view.height >= 48 * activity.resources.displayMetrics.density)
    }
    private fun capture(dialog: Dialog, name: String) {
        val directory = Path.of(System.getProperty("control.cfPresentation.output")).toRealPath()
        val decor = dialog.window!!.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try { Files.newOutputStream(directory.resolve(name + ".png")).use {
            decor.draw(Canvas(bitmap)); assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        } } finally { bitmap.recycle() }
    }
    private fun bind(type: Class<*>, property: String) {
        val path = Path.of(System.getProperty(property)).toRealPath().resolve(type.name.replace('.', '/') + ".class")
        val actual = requireNotNull(type.getResource("/" + type.name.replace('.', '/') + ".class"))
        assertEquals(path.toUri().toURL(), actual)
        actual.openStream().use { assertArrayEquals(Files.readAllBytes(path), it.readBytes()) }
    }
    private fun settle() { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500)) }
    @After fun close() {
        try { current?.close() } finally {
            if (::controller.isInitialized) controller.pause().stop().destroy()
        }
    }
    companion object {
        private const val ACCOUNT = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        private const val ZONE = "cccccccccccccccccccccccccccccccc"
        private const val TUNNEL = "11111111-2222-4333-8444-555555555555"
        private const val LOCAL = "22222222-2222-4333-8444-555555555555"
        private const val DNS = "dddddddddddddddddddddddddddddddd"
        private const val HOSTNAME = "control-existing.example.invalid"
        private const val SERVICE = "http://127.0.0.1:18888"
        private fun tunnel(id: String, remote: Boolean) = JSONObject().put("id", id).put("name", "Synthetic connection")
            .put("config_src", if (remote) "cloudflare" else "local").put("deleted_at", JSONObject.NULL)
        private fun configuration() = JSONObject().put("ingress", JSONArray().put(JSONObject()
            .put("hostname", HOSTNAME).put("service", SERVICE)
            .put("originRequest", JSONObject().put("httpHostHeader", SERVICE.removePrefix("http://"))))
            .put(JSONObject().put("service", "http_status:404")))
        private fun loginUrl(): String {
            val key = Base64.getUrlEncoder().encodeToString(ByteArray(32) { 7 })
            return "https://dash.cloudflare.com/argotunnel?aud=&callback=https%3A%2F%2Flogin.cloudflareaccess.org%2F" + key.replace("=", "%3D")
        }

        private fun syntheticPem(): ByteArray {
            val payload = JSONObject().put("accountID", ACCOUNT).put("zoneID", ZONE)
                .put("apiToken", "synthetic-presentation-only-not-a-credential").toString().toByteArray()
            return ("-----BEGIN ARGO TUNNEL TOKEN-----\n" + Base64.getEncoder().encodeToString(payload)
                + "\n-----END ARGO TUNNEL TOKEN-----\n").toByteArray()
        }
        @JvmStatic fun main(args: Array<String>) {
            require(args.size == 1 && args[0] in setOf("selectionReviewBackCancel", "compactFontTwoSelectionAndReview"))
            val core = org.junit.runner.JUnitCore()
            var assumptions = 0
            core.addListener(object : org.junit.runner.notification.RunListener() {
                override fun testAssumptionFailure(failure: org.junit.runner.notification.Failure) { assumptions++ }
            })
            val result = core.run(org.junit.runner.Request.method(PhoneCloudflareSetupHostPresentationTest::class.java, args[0]))
            result.failures.forEach { System.err.println(it.trace) }
            println("HOST_PRESENTATION run=" + result.runCount + " failures=" + result.failureCount
                + " ignored=" + result.ignoreCount + " assumptions=" + assumptions)
            kotlin.system.exitProcess(if (result.wasSuccessful() && result.runCount == 1
                && result.ignoreCount == 0 && assumptions == 0) 0 else 1)
        }
    }
}
