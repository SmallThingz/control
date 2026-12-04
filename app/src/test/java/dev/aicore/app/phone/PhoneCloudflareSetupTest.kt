package dev.aicore.app.phone

import dev.aicore.app.R
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.Base64
import java.util.UUID
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Actual controller, login facade/Child and management/setup operations. Synthetic Process,
 * queued main/HTTP work and an interceptor which never proceeds: no browser/account/network.
 */
class PhoneCloudflareSetupTest {
    internal class Process : java.lang.Process() {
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

    internal class Worker : AbstractExecutorService() {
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

    internal class Host : PhoneCloudflareSetup.Host {
        var attached = true
        var opened = 0
        var renders = 0
        var selectionChanges = 0
        var delivered = 0
        var closed = 0
        var accepted = true
        var result: CloudflarePreparedNamedSetup? = null
        var resultJournal: CloudflareSetupJournal? = null
        override fun render() { check(attached); renders++ }
        override fun selectionChanged() { check(attached); selectionChanges++ }
        override fun openBrowser(url: String): Boolean { check(attached); assertEquals(loginUrl(), url); opened++; return true }
        override fun prepared(value: CloudflarePreparedNamedSetup, journal: CloudflareSetupJournal): Boolean {
            check(attached); result = value; resultJournal = journal; delivered++; return accepted
        }
        override fun closed() { check(attached); closed++ }
        override fun close() { attached = false }
    }

    internal class Fixture(pending: CloudflareSetupJournalSnapshot? = null,
        journalsOverride: PhoneCloudflareSetup.Journals? = null) : AutoCloseable {
        val home = Files.createTempDirectory("control-setup-controller-").toFile()
        val process = Process()
        val main = LinkedBlockingQueue<() -> Unit>()
        val worker = Worker()
        val journal = mutableListOf<CloudflareSetupEvent>()
        val journalSink = CloudflareSetupJournal { journal += it }
        var journalOpens = 0
        var openedResume: CloudflareSetupJournalSnapshot? = null
        var historyReads = 0
        var history = listOfNotNull(pending)
        var zoneStatus = 200
        var listStatus = 200
        var dnsId = DNS
        var metadata: ((Int) -> JSONObject)? = null
        var beforeResponse: ((Request) -> Unit)? = null
        val requests = mutableListOf<Pair<String, String>>()
        val requestUrls = mutableListOf<okhttp3.HttpUrl>()
        val diagnostics = CopyOnWriteArrayList<String>()
        val host = Host()
        private val launched = CountDownLatch(1)
        private var loginRequested = false
        private var loginTerminalDelivered = false
        private val login = CloudflareAccountLogin.controlled(
            launch = { ticket, callback ->
                CloudflareLoginProcess.launchOwned(home, ticket, callback, { process }).also { launched.countDown() }
            }, post = { deliver ->
                // Classify at post time: a queued browser/cleaning callback can run after
                // HOME removal. Only finish() posts before launch or after cleanup.
                val terminal = launched.count != 0L || !home.exists()
                main.add {
                    deliver()
                    if (terminal) loginTerminalDelivered = true
                }
            }, record = { diagnostics.add(it.message()) })
        private val http = CloudflareManagementHttp(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath.removePrefix("/client/v4")
            requests += request.method to path
            requestUrls += request.url
            beforeResponse?.invoke(request)
            // A successful create is deliberately not synthesized by the failure control.
            if (request.method == "POST") {
                assertEquals("/accounts/$ACCOUNT/cfd_tunnel", path)
                throw IOException("synthetic uncertain create response")
            }
            assertEquals("GET", request.method)
            val value: Any = when (path) {
                "/zones/$ZONE" -> JSONObject().put("id", ZONE).put("name", "example.invalid").put("status", "active")
                    .put("account", JSONObject().put("id", ACCOUNT).put("name", "Synthetic account"))
                "/accounts/$ACCOUNT/cfd_tunnel" -> if (request.url.queryParameter("page") == "1")
                    JSONArray().put(tunnel(TUNNEL, true)).put(tunnel(LOCAL, false)) else JSONArray()
                "/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations" -> JSONObject().put("config", configuration())
                "/accounts/$ACCOUNT/cfd_tunnel/$OTHER_TUNNEL/configurations" -> JSONObject().put("config", configuration(OTHER_HOST))
                "/zones/$ZONE/dns_records" -> {
                    val hostname = request.url.queryParameter("name")
                    if (request.url.queryParameter("page") == "1" && (hostname == HOSTNAME || hostname == OTHER_HOST)) JSONArray().put(
                        JSONObject().put("id", dnsId).put("name", hostname).put("type", "CNAME")
                            .put("content", "${if (hostname == HOSTNAME) TUNNEL else OTHER_TUNNEL}.cfargotunnel.com").put("proxied", true))
                    else JSONArray()
                }
                "/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/token" -> "synthetic-connector-token"
                "/accounts/$ACCOUNT/cfd_tunnel/$OTHER_TUNNEL/token" -> "synthetic-other-connector-token"
                else -> error("Unexpected synthetic operation")
            }
            val isList = path == "/accounts/$ACCOUNT/cfd_tunnel"
            val envelope = if (isList && metadata != null) metadata!!.invoke(request.url.queryParameter("page")!!.toInt())
                else JSONObject().put("success", true).put("result", value)
            val status = when {
                isList -> listStatus
                path == "/zones/$ZONE" -> zoneStatus
                else -> 200
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("synthetic")
                .body(envelope.toString().toResponseBody("application/json".toMediaType())).build()
        }.build())
        val setup = PhoneCloudflareSetup(login, SERVICE, journalsOverride ?: object : PhoneCloudflareSetup.Journals {
            override fun history(): List<CloudflareSetupJournalSnapshot> {
                historyReads++
                return history.toList()
            }
            override fun open(resume: CloudflareSetupJournalSnapshot?): CloudflareSetupJournal {
                openedResume = resume
                journalOpens++
                if (resume != null) check(history.any { it == resume && it.pending })
                else if (history.size >= 8) throw CloudflareSetupJournalCapacityException()
                return journalSink
            }
        }, http, worker, record = { diagnostics.add(it.message()) }) { main.add(it) }
        var attachment = setup.attachHost(host)

        fun begin() {
            loginRequested = true
            setup.beginLogin()
            assertTrue(launched.await(3, TimeUnit.SECONDS))
            until { host.opened == 1 }
            assertTrue(process.isAlive)
        }

        fun beginDetached() {
            loginRequested = true
            setup.beginLogin()
            assertTrue(launched.await(3, TimeUnit.SECONDS))
            attachment.close()
            val delivery = main.poll(5, TimeUnit.SECONDS)
            assertNotNull("queued browser URL", delivery)
            delivery!!.invoke()
            assertEquals(0, host.opened)
            assertTrue(process.isAlive)
        }

        fun finishLogin() {
            val directory = home.resolve(".cloudflared").also { check(it.mkdir()) }
            directory.resolve("cert.pem").writeBytes(CloudflareCertificateSessionTest.pem())
            process.finish(0)
            until { setup.phase == PhoneCloudflareSetup.Phase.LOADING }
            assertFalse(home.exists())
        }

        fun startListing() {
            begin(); finishLogin(); worker.runNext()
            until { setup.phase == PhoneCloudflareSetup.Phase.PAGE_LOADING }
        }

        fun choices() {
            startListing(); worker.runNext()
            until { setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
            assertTrue(requests.all { it.first == "GET" })
            assertTrue(journal.isEmpty())
            assertEquals(0, journalOpens)
        }

        fun openSecondPage() {
            metadata = { number ->
                envelope(JSONArray().put(tunnel(if (number == 1) TUNNEL else OTHER_TUNNEL, true)))
            }
            choices()
            setup.loadPage(2)
            finishPageLoad()
            assertEquals(2, setup.page?.number)
            assertEquals(OTHER_TUNNEL, setup.page?.items?.single()?.id)
        }

        fun finishPageLoad() {
            worker.runNext()
            until { setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
        }

        fun listPages() = requestUrls.filter { it.encodedPath.endsWith("/cfd_tunnel") }
            .map { it.queryParameter("page") }

        fun existing() {
            assertEquals(1, setup.page?.number)
            assertNull(setup.browsingError)
        }

        fun inspect(id: String = TUNNEL) {
            setup.selectTunnel(id); setup.review(); worker.runNext()
            until { setup.phase == PhoneCloudflareSetup.Phase.REVIEW }
            assertEquals(id, setup.reviewedTunnelId)
            assertTrue(journal.isEmpty()); assertEquals(0, journalOpens)
            assertTrue(requests.none { it.second.endsWith("/token") })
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
            if (loginRequested) until { loginTerminalDelivered }
            if (launched.count != 0L) Files.deleteIfExists(home.toPath()) // Empty, never child-owned.
            assertFalse(home.exists())
            while (true) (main.poll() ?: break).invoke()
            assertFalse(process.isAlive)
            assertTrue(worker.isTerminated)
        }
    }

    @Test fun namedLoginDiagnosticsDistinguishChildExitAndCertificateFailures() {
        for ((code, certificate) in listOf(23 to null, 0 to null, 0 to "invalid-certificate-canary")) {
            Fixture().use { f ->
                f.begin()
                if (certificate != null) {
                    val config = f.home.resolve(".cloudflared").also { check(it.mkdir()) }
                    config.resolve("cert.pem").writeText(certificate)
                }
                f.process.finish(code)
                f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
                val category = if (code != 0) " category=unclassified" else ""
                val expected = mutableListOf("stage=named-login-child-exit exit_code=$code$category")
                if (code == 0) {
                    val result = if (certificate == null) "missing" else "invalid"
                    expected += "stage=named-login-certificate result=$result"
                }
                assertEquals(expected, f.diagnostics)
                assertTrue(f.requests.isEmpty())
                assertFalse(f.home.exists())
            }
        }
    }

    @Test fun namedLoginDiagnosticsDistinguishZoneAndInitialTunnelListUnauthorized() {
        for (zoneDenied in listOf(true, false)) {
            Fixture().use { f ->
                if (zoneDenied) f.zoneStatus = 401 else f.listStatus = 401
                f.begin(); f.finishLogin(); f.worker.runNext()
                if (!zoneDenied) {
                    f.until { f.setup.phase == PhoneCloudflareSetup.Phase.PAGE_LOADING }
                    f.worker.runNext()
                }
                f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
                val expected = mutableListOf(
                    "stage=named-login-child-exit exit_code=0",
                    "stage=named-login-certificate result=accepted_in_memory",
                )
                if (!zoneDenied) expected += "stage=named-login-management operation=zone_details result=ok"
                val operation = if (zoneDenied) "zone_details" else "tunnel_list"
                expected += "stage=named-login-management operation=$operation result=failed failure=login_required http_status=401"
                assertEquals(expected, f.diagnostics)
                assertEquals(if (zoneDenied) 1 else 2, f.requests.size)
                assertEquals(0, f.journalOpens)
            }
        }
    }

    @Test fun browserPauseAndConfigurationDetachDoNotCancelOrRelaunchLogin() = Fixture().use { f ->
        f.begin()
        f.attachment.close()
        assertTrue(f.process.isAlive)
        assertFalse(f.host.attached)
        val replacement = Host()
        f.attachment = f.setup.attachHost(replacement)
        assertEquals(0, replacement.opened)
        f.finishLogin(); f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.PAGE_LOADING }
        f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
        assertEquals(0, f.host.delivered)
        assertTrue(f.journal.isEmpty())
        val count = f.requests.size
        f.setup.select(0); f.setup.review(); f.setup.back()
        assertEquals(count, f.requests.size)
        assertTrue(f.journal.isEmpty())
        assertEquals(0, f.journalOpens)
    }

    @Test fun browserUrlReceivedWhileDetachedWaitsForForegroundAttachment() = Fixture().use { f ->
        f.beginDetached()
        val replacement = Host()
        f.attachment = f.setup.attachHost(replacement)
        assertEquals(1, replacement.opened)
        assertTrue(f.process.isAlive)
        assertTrue(f.requests.isEmpty())
        assertTrue(f.journal.isEmpty())
        assertEquals(0, f.journalOpens)
        f.attachment.close()
        val next = Host()
        f.attachment = f.setup.attachHost(next)
        assertEquals(0, next.opened)
    }

    @Test fun expiredBrowserRequestIsNotLaunchedWhenSettingsReattaches() = Fixture().use { f ->
        f.beginDetached()
        f.process.finish(1)
        // Resume Settings before main receives the login worker's terminal callback.
        val replacement = Host()
        f.attachment = f.setup.attachHost(replacement)
        assertEquals("An expired login link must not open in the browser", 0, replacement.opened)
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
        assertEquals(0, replacement.opened)
        assertTrue(f.requests.isEmpty())
        assertEquals(0, f.journalOpens)
    }

    @Test fun confirmedAdoptionWaitsForCurrentAttachmentAndStagesOnlyOnce() = Fixture().use { f ->
        f.choices()
        f.existing(); f.inspect()
        assertTrue(f.journal.isEmpty())
        f.setup.confirm(); f.attachment.close()
        f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.READY }
        assertEquals(0, f.host.delivered)
        val replacement = Host()
        f.attachment = f.setup.attachHost(replacement)
        assertEquals(1, replacement.delivered)
        assertSame(f.journalSink, replacement.resultJournal)
        assertEquals(1, f.journalOpens)
        assertEquals("https://$HOSTNAME", replacement.result!!.binding.publicOrigin)
        assertTrue(replacement.result!!.binding.resources.all { it.provenance == CloudflareSetupResource.Provenance.ADOPTED })
        assertEquals(1, replacement.closed)
        assertFalse(replacement.attached)
        assertEquals(PhoneCloudflareSetup.Phase.CLOSED, f.setup.phase)
        assertTrue(f.requests.all { it.first == "GET" })
        assertTrue(f.journal.last() is CloudflareSetupEvent.Prepared)
        f.setup.confirm(); f.setup.close()
        assertEquals(1, replacement.delivered)
    }

    @Test fun cancelAfterPreparedButBeforeMainDeliveryCannotStageOrRetry() = Fixture().use { f ->
        f.choices(); f.existing(); f.inspect(); f.setup.confirm()
        f.worker.runNext()
        assertTrue(f.journal.last() is CloudflareSetupEvent.Prepared)
        val count = f.requests.size
        f.setup.close()
        while (true) (f.main.poll() ?: break).invoke()
        assertEquals(0, f.host.delivered)
        assertEquals(count, f.requests.size)
        assertEquals(PhoneCloudflareSetup.Phase.CLOSED, f.setup.phase)
    }

    @Test fun cancellationBeforeQueuedReadMakesNoManagementRequest() = Fixture().use { f ->
        f.begin(); f.finishLogin()
        f.setup.close(); f.worker.runNext()
        while (true) (f.main.poll() ?: break).invoke()
        assertTrue(f.requests.isEmpty())
        assertTrue(f.journal.isEmpty())
        assertEquals(0, f.journalOpens)
        assertEquals(0, f.host.delivered)
    }

    @Test fun createRequiresConfirmationAndUncertainFailureIsJournaledWithoutRetry() = Fixture().use { f ->
        f.choices(); f.setup.select(0); f.setup.review()
        assertTrue(f.requests.all { it.first == "GET" })
        f.setup.confirm(); f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
        assertEquals(1, f.requests.count { it.first == "POST" })
        assertTrue(f.journal.any { it is CloudflareSetupEvent.BeforeMutation && it.step == CloudflareSetupEvent.Step.CREATE_TUNNEL })
        assertTrue(f.journal.any { it is CloudflareSetupEvent.MutationUncertain })
        assertTrue(f.setup.remoteEffectsPossible)
        val count = f.requests.size
        f.setup.confirm(); f.setup.beginLogin()
        assertEquals(count, f.requests.size)
        assertEquals(0, f.host.delivered)
    }

    @Test fun idleSelectionsRetainPresentationButBusyAndErrorSelectionsRebuild() = Fixture().use { f ->
        f.choices(); f.existing()
        val renders = f.host.renders
        val selections = f.host.selectionChanges
        f.setup.selectCreate(); f.setup.selectTunnel(TUNNEL)
        assertEquals(renders, f.host.renders); assertEquals(selections + 2, f.host.selectionChanges)
        f.setup.review()
        assertEquals(PhoneCloudflareSetup.Phase.INSPECTING, f.setup.phase)
        val busyRenders = f.host.renders
        val beforeHttp = f.requests.size
        f.setup.selectCreate()
        assertEquals(busyRenders + 1, f.host.renders)
        assertEquals(PhoneCloudflareSetup.Phase.CHOOSING, f.setup.phase)
        f.worker.runNext(); while (true) (f.main.poll() ?: break).invoke()
        assertEquals(beforeHttp, f.requests.size); assertNull(f.setup.reviewedTunnelId)
        f.listStatus = 403; f.setup.browse(); f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
        assertNotNull(f.setup.browsingError)
        val errorRenders = f.host.renders
        f.setup.selectCreate()
        assertEquals(errorRenders + 1, f.host.renders); assertNull(f.setup.browsingError)
        assertEquals(selections + 2, f.host.selectionChanges)
        assertEquals(0, f.journalOpens); assertTrue(f.journal.isEmpty())
    }

    @Test fun firstPageLoadsWithoutSelectingOrInspectingATunnel() = Fixture().use { f ->
        f.choices()
        assertEquals(TUNNEL, f.setup.page?.items?.singleOrNull { it.remote }?.id)
        f.setup.review()
        f.setup.confirm()
        assertEquals(PhoneCloudflareSetup.Phase.CHOOSING, f.setup.phase)
        assertNull(f.setup.reviewedTunnelId)
        assertEquals(listOf("GET" to "/zones/$ZONE", "GET" to "/accounts/$ACCOUNT/cfd_tunnel"), f.requests)
        assertEquals(0, f.journalOpens)
        assertEquals(0, f.host.delivered)
    }

    @Test fun createReviewCanCancelQueuedAutomaticListing() = Fixture().use { f ->
        f.startListing()
        f.setup.select(0); f.setup.review(); f.worker.runNext()
        assertEquals(PhoneCloudflareSetup.Phase.REVIEW, f.setup.phase)
        assertEquals(listOf("GET" to "/zones/$ZONE"), f.requests)
        assertEquals(0, f.historyReads); assertEquals(0, f.journalOpens)
        assertTrue(f.journal.isEmpty()); assertNull(f.setup.reviewedTunnelId)
    }

    @Test fun rejectedLoginWhileListingEndsSetupBeforeAnotherOperation() {
        for (reload in listOf(false, true)) Fixture().use { f ->
            if (reload) {
                f.choices()
                f.existing()
                f.listStatus = 401
                f.setup.browse()
            } else {
                f.listStatus = 401
                f.startListing()
            }
            f.worker.runNext()
            f.until { f.setup.phase != PhoneCloudflareSetup.Phase.PAGE_LOADING }
            assertEquals(PhoneCloudflareSetup.Phase.FAILED, f.setup.phase)
            assertNull(f.setup.page)
            f.setup.browse()
            f.setup.selectTunnel(TUNNEL)
            f.setup.selectCreate()
            f.setup.review()
            f.setup.confirm()
            f.worker.drain()
            val listing = "GET" to "/accounts/$ACCOUNT/cfd_tunnel"
            val expected = listOf("GET" to "/zones/$ZONE", listing)
            assertEquals(if (reload) expected + listing else expected, f.requests)
            assertEquals(0, f.journalOpens)
            assertFalse(f.setup.remoteEffectsPossible)
            assertEquals(0, f.host.delivered)
        }
    }

    @Test fun explicitReloadTransportAndServerFailuresRestorePageAndPaginationIds() {
        for (status in listOf(null, 503)) Fixture().use { f ->
            f.openSecondPage()
            val second = checkNotNull(f.setup.page)
            f.setup.selectTunnel(OTHER_TUNNEL)
            if (status == null) f.beforeResponse = { throw IOException("synthetic reload transport failure") }
            else f.listStatus = status

            f.setup.browse()
            assertNull(f.setup.page)
            f.finishPageLoad()
            assertSame(second, f.setup.page)
            assertEquals(R.string.rc_cloudflare_setup_failed, f.setup.browsingError)
            val requests = f.requests.toList()
            f.setup.review()
            f.setup.confirm()
            assertEquals(PhoneCloudflareSetup.Phase.CHOOSING, f.setup.phase)
            assertEquals(requests, f.requests)
            assertNull(f.setup.reviewedTunnelId)
            assertEquals(0, f.historyReads)
            assertEquals(0, f.journalOpens)
            assertFalse(f.setup.remoteEffectsPossible)
            assertEquals(0, f.host.delivered)

            f.beforeResponse = null
            f.listStatus = 200
            // A new page 3 containing page 1's ID still overlaps the restored catalogue.
            f.metadata = { envelope(JSONArray().put(tunnel(TUNNEL, true))) }
            f.setup.loadPage(3)
            f.finishPageLoad()
            assertSame(second, f.setup.page)
            assertNotNull(f.setup.browsingError)
            assertEquals(listOf("1", "2", "1", "3"), f.listPages())
            f.inspect(OTHER_TUNNEL)
        }
    }

    @Test fun explicitReloadSuccessResetsPaginationIds() = Fixture().use { f ->
        f.openSecondPage()
        f.setup.selectTunnel(OTHER_TUNNEL)
        // Both IDs can move to different pages in the new catalogue.
        f.metadata = { number ->
            envelope(JSONArray().put(tunnel(if (number == 1) OTHER_TUNNEL else TUNNEL, true)))
        }
        f.setup.browse()
        f.finishPageLoad()
        assertEquals(1, f.setup.page?.number)
        assertEquals(OTHER_TUNNEL, f.setup.page?.items?.single()?.id)
        assertNull(f.setup.browsingError)
        f.setup.review()
        assertEquals(PhoneCloudflareSetup.Phase.CHOOSING, f.setup.phase)
        f.setup.loadPage(2)
        f.finishPageLoad()
        assertEquals(2, f.setup.page?.number)
        assertEquals(TUNNEL, f.setup.page?.items?.single()?.id)
        assertNull(f.setup.browsingError)
        assertEquals(listOf("1", "2", "1", "2"), f.listPages())
    }

    @Test fun explicitReloadPermissionDenialDoesNotRestorePageOrIds() = Fixture().use { f ->
        f.openSecondPage()
        f.setup.selectTunnel(OTHER_TUNNEL)
        f.listStatus = 403
        f.setup.browse()
        f.finishPageLoad()
        assertNull(f.setup.page)
        assertEquals(R.string.rc_cloudflare_capability_denied, f.setup.browsingError)
        f.setup.selectTunnel(OTHER_TUNNEL)
        f.setup.review()
        assertEquals(PhoneCloudflareSetup.Phase.CHOOSING, f.setup.phase)
        assertEquals(listOf("1", "2", "1"), f.listPages())
        assertEquals(0, f.journalOpens)

        f.listStatus = 200
        f.metadata = { envelope(JSONArray().put(tunnel(OTHER_TUNNEL, true))) }
        f.setup.loadPage(1)
        f.finishPageLoad()
        assertEquals(OTHER_TUNNEL, f.setup.page?.items?.single()?.id)
        assertNull(f.setup.browsingError)
        assertEquals(listOf("1", "2", "1", "1"), f.listPages())
    }

    @Test fun createDoesNotDependOnAnyListPermissionAndListFailureKeepsCreate() = Fixture().use { f ->
        f.listStatus = 403
        f.choices()
        assertNull(f.setup.page)
        assertEquals(R.string.rc_cloudflare_capability_denied, f.setup.browsingError)
        assertEquals(2, f.requests.size)
        f.setup.selectCreate(); f.setup.review()
        assertEquals(PhoneCloudflareSetup.Phase.REVIEW, f.setup.phase)
        assertEquals(2, f.requests.size); assertEquals(0, f.journalOpens)
        // Normal confirmation still reaches endpoint-specific checks; the browsing error did not release login.
        f.setup.confirm(); f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
        assertEquals(1, f.requests.count { it.first == "POST" })
    }

    @Test fun localOnlyPageKeepsNextAndSecondPageChecksOnlySelectedRemote() = Fixture().use { f ->
        f.metadata = { page -> if (page == 1) envelope(localPage()) else envelope(JSONArray().put(tunnel(TUNNEL, true))) }
        f.choices(); f.existing()
        assertEquals(50, f.setup.page!!.items.size)
        assertTrue(f.setup.page!!.items.none { it.remote }); assertEquals(2, f.setup.page!!.next)
        assertEquals(2, f.requests.size); assertEquals(0, f.historyReads)
        f.setup.loadPage(2); f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
        assertEquals(TUNNEL, f.setup.page!!.items.single().id)
        assertEquals(3, f.requests.size)
        assertEquals(listOf("1", "2"), f.requestUrls.filter { it.encodedPath.endsWith("/cfd_tunnel") }.map { it.queryParameter("page") })
        f.inspect()
        assertEquals(listOf(
            "GET" to "/zones/$ZONE", "GET" to "/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/configurations",
            "GET" to "/zones/$ZONE/dns_records", "GET" to "/zones/$ZONE/dns_records",
        ), f.requests.drop(3))
    }

    @Test fun malformedSecondPageAndCrossPageDuplicateNeverReplacePageOrBlockCreate() {
        for (duplicate in listOf(false, true)) Fixture().use { f ->
            f.metadata = { page -> if (page == 1) envelope(localPage()) else if (duplicate)
                envelope(JSONArray().put(tunnel(numberedId(1), true)).put(tunnel(TUNNEL, true)))
                else envelope(JSONArray().put(tunnel(TUNNEL, true))).put("result_info", JSONObject().put("page", 1)) }
            f.choices(); f.existing()
            val first = f.setup.page
            f.setup.loadPage(2); f.worker.runNext()
            f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
            assertNotNull(f.setup.browsingError); assertSame(first, f.setup.page)
            assertEquals(3, f.requests.size); assertEquals(0, f.historyReads)
            f.setup.selectCreate(); f.setup.review()
            assertEquals(PhoneCloudflareSetup.Phase.REVIEW, f.setup.phase)
            assertNull(f.setup.reviewedTunnelId); assertEquals(0, f.journalOpens)
        }
    }

    @Test fun postedInspectionCannotAttachAReceiptToCreateOrAnotherTunnel() {
        for (create in listOf(true, false)) Fixture(preparedReceipt()).use { f ->
            f.metadata = { page -> envelope(if (page == 1)
                JSONArray().put(tunnel(TUNNEL, true)).put(tunnel(OTHER_TUNNEL, true)) else JSONArray()) }
            f.choices(); f.existing()
            f.setup.selectTunnel(TUNNEL); f.setup.review(); f.worker.runNext() // A inspection posted, not delivered.
            if (create) f.setup.selectCreate() else f.setup.selectTunnel(OTHER_TUNNEL)
            f.setup.review()
            while (true) (f.main.poll() ?: break).invoke()
            assertNull(f.setup.reviewedTunnelId); assertEquals(0, f.journalOpens)
            if (!create) {
                assertEquals(PhoneCloudflareSetup.Phase.INSPECTING, f.setup.phase)
                f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.REVIEW }
                assertEquals(OTHER_TUNNEL, f.setup.reviewedTunnelId)
            }
            f.setup.confirm(); f.worker.runNext()
            f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CLOSED || f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
            assertNull(f.openedResume) // A's exact pending receipt never became B/Create's receipt.
            if (!create) assertEquals(OTHER_TUNNEL, f.host.result!!.binding.tunnelId)
        }
    }

    @Test fun sameRowOnAnotherPageCannotReceivePostedInspectionOrResume() = Fixture(preparedReceipt()).use { f ->
        f.metadata = { page -> if (page == 1) envelope(JSONArray().put(tunnel(TUNNEL, true)))
            .put("result_info", JSONObject().put("page", 1).put("total_pages", 2))
            else envelope(JSONArray().put(tunnel(OTHER_TUNNEL, true))) }
        f.choices(); f.existing()
        f.setup.select(1); f.setup.review(); f.worker.runNext()
        f.setup.loadPage(2)
        while (true) (f.main.poll() ?: break).invoke()
        assertEquals(PhoneCloudflareSetup.Phase.PAGE_LOADING, f.setup.phase)
        assertNull(f.setup.reviewedTunnelId)
        f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
        f.inspect(OTHER_TUNNEL)
        assertEquals(0, f.journalOpens)
    }

    @Test fun ordinaryDetachRetainsInspectionAndRendersOnlyReplacementHost() = Fixture(preparedReceipt()).use { f ->
        f.choices(); f.existing()
        f.setup.selectTunnel(TUNNEL); f.setup.review(); f.attachment.close()
        f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.REVIEW }
        assertEquals(TUNNEL, f.setup.reviewedTunnelId)
        assertEquals(0, f.host.delivered); assertEquals(0, f.journalOpens)
        val replacement = Host(); f.attachment = f.setup.attachHost(replacement)
        f.setup.confirm(); f.worker.runNext()
        f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CLOSED }
        assertEquals(1, replacement.delivered); assertEquals(0, f.host.delivered)
        assertEquals(preparedReceipt(), f.openedResume)
    }

    @Test fun queuedActiveAndPostedReadCancellationCannotPublishOrOpenJournal() {
        for (stage in listOf("queued", "active", "posted")) Fixture(preparedReceipt()).use { f ->
            f.choices(); f.existing()
            val baseline = f.requests.size
            f.setup.selectTunnel(TUNNEL); f.setup.review()
            if (stage == "active") f.beforeResponse = { if (it.url.encodedPath.endsWith("/configurations")) f.setup.close() }
            if (stage == "queued") f.setup.close()
            f.worker.runNext()
            if (stage == "posted") f.setup.close()
            f.worker.drain()
            while (true) (f.main.poll() ?: break).invoke()
            assertEquals(PhoneCloudflareSetup.Phase.CLOSED, f.setup.phase)
            assertNull(f.setup.reviewedTunnelId)
            assertEquals(0, f.journalOpens); assertTrue(f.journal.isEmpty()); assertEquals(0, f.host.delivered)
            if (stage == "queued") assertEquals(baseline, f.requests.size)
            if (stage == "active") assertTrue(f.requests.none { it.second.endsWith("/dns_records") })
        }
    }

    @Test fun pageCompletionAfterCreateAndBackCannotOverwriteOwnerState() = Fixture().use { f ->
        f.startListing(); f.worker.runNext()
        f.setup.selectCreate(); f.setup.review()
        while (true) (f.main.poll() ?: break).invoke()
        assertEquals(PhoneCloudflareSetup.Phase.REVIEW, f.setup.phase); assertNull(f.setup.page)
        f.setup.back(); f.setup.browse(); f.setup.back(); f.worker.runNext()
        while (true) (f.main.poll() ?: break).invoke()
        assertEquals(PhoneCloudflareSetup.Phase.CHOOSING, f.setup.phase); assertNull(f.setup.page)
        assertEquals(2, f.requests.size); assertEquals(0, f.journalOpens)
    }

    @Test fun exactLaterPreparedWinsOverPartialAndOlderFingerprintWithoutNewSlot() = Fixture().use { f ->
        val exact = preparedReceipt(8)
        val partial = preparedReceipt(1).let { it.copy(events = it.events.dropLast(1)) }
        f.history = listOf(partial) + (2..7).map { preparedReceipt(it, "0".repeat(64)) } + exact
        f.choices(); f.existing(); f.inspect()
        assertEquals(0, f.journalOpens); assertTrue(f.journal.isEmpty())
        f.setup.confirm(); f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CLOSED }
        assertEquals(exact, f.openedResume)
        assertEquals(exact.prepared, f.host.result!!.binding)
        assertEquals(1, f.journalOpens); assertTrue(f.journal.isEmpty())
        assertEquals(8, f.history.size)
    }

    @Test fun eightPreparedReceiptsReopenExactOwnerWithoutAppendedEvents() = Fixture().use { f ->
        f.history = (1..8).map { preparedReceipt(it) }
        val original = f.history
        f.choices(); f.existing(); f.inspect()
        assertEquals(0, f.journalOpens); assertTrue(f.journal.isEmpty())
        f.setup.confirm(); f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.CLOSED }
        assertEquals(original.first(), f.openedResume)
        assertEquals(original.first().prepared, f.host.result!!.binding)
        assertEquals(original, f.history)
        assertEquals(1, f.journalOpens); assertTrue(f.journal.isEmpty())
    }

    @Test fun activeInspectionRetiredByCreateCannotPublishFailureOrReceipt() = Fixture(preparedReceipt()).use { f ->
        f.choices(); f.existing()
        f.beforeResponse = { if (it.url.encodedPath.endsWith("/configurations")) {
            f.setup.selectCreate(); f.setup.review()
        } }
        f.setup.selectTunnel(TUNNEL); f.setup.review(); f.worker.runNext()
        while (true) (f.main.poll() ?: break).invoke()
        assertEquals(PhoneCloudflareSetup.Phase.REVIEW, f.setup.phase)
        assertNull(f.setup.reviewedTunnelId); assertNull(f.setup.browsingError)
        assertTrue(f.requests.none { it.second.endsWith("/dns_records") || it.second.endsWith("/token") })
        assertEquals(0, f.historyReads); assertEquals(0, f.journalOpens); assertTrue(f.journal.isEmpty())
        assertTrue(f.diagnostics.none { it.startsWith("stage=named-setup-inspect ") })

        f.beforeResponse = null
        f.setup.back()
        f.inspect()
        assertEquals(listOf("stage=named-setup-inspect operation=dns_validation result=ok"),
            f.diagnostics.filter { it.startsWith("stage=named-setup-inspect ") })
    }

    @Test fun eightPartialReceiptsCannotResumeOrBypassExistingCapacity() = Fixture().use { f ->
        f.history = (1..8).map { index ->
            val item = preparedReceipt(index)
            item.copy(events = if (index % 2 == 0) item.events.take(3) // Created tunnel only.
                else item.events.take(2) + CloudflareSetupEvent.MutationUncertain(
                    item.events.filterIsInstance<CloudflareSetupEvent.Started>().single().operationId,
                    CloudflareSetupEvent.Step.CREATE_TUNNEL)) // No returned resource IDs.
        }
        assertTrue(f.history.all { it.pending && it.prepared == null })
        assertEquals(4, f.history.count { it.resources.isEmpty() })
        val original = f.history
        f.choices(); f.existing(); f.inspect()
        assertEquals(0, f.journalOpens)
        val before = f.requests.size
        f.setup.confirm(); f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
        assertNull(f.openedResume); assertEquals(1, f.journalOpens)
        assertEquals(before, f.requests.size); assertTrue(f.journal.isEmpty()); assertEquals(original, f.history)
        assertFalse(f.setup.remoteEffectsPossible)
        assertEquals(0, f.host.delivered)
    }

    @Test fun changedDnsAfterPreparedInspectionFailsWithoutTokenEventsOrFallback() = Fixture(preparedReceipt()).use { f ->
        f.choices(); f.existing(); f.inspect()
        val original = f.history
        f.dnsId = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
        f.setup.confirm(); f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
        assertEquals(original.single(), f.openedResume); assertEquals(1, f.journalOpens)
        assertEquals(original, f.history); assertTrue(f.journal.isEmpty()); assertEquals(0, f.host.delivered)
        assertTrue(f.requests.all { it.first == "GET" })
        assertTrue(f.requests.none { it.second.endsWith("/token") })
    }

    @Test fun changedOrResolvedPreparedBeforeOrDuringConfirmNeverFallsBack() {
        for (during in listOf(false, true)) for (resolved in listOf(false, true)) Fixture(preparedReceipt()).use { f ->
            f.choices(); f.existing(); f.inspect()
            fun change() { f.history = f.history.map {
                if (resolved) it.copy(committed = true) else it.copy(owner = UUID.fromString("90000000-0000-4000-8000-000000000001"))
            } }
            if (during) f.beforeResponse = { if (it.url.encodedPath.endsWith("/configurations")) change() }
            else change()
            f.setup.confirm(); f.worker.runNext(); f.until { f.setup.phase == PhoneCloudflareSetup.Phase.FAILED }
            assertEquals(if (during) 1 else 0, f.journalOpens)
            assertEquals(0, f.host.delivered); assertTrue(f.journal.isEmpty())
            assertTrue(f.requests.all { it.first == "GET" })
        }
    }

    @Test fun pendingPreparedExistingChoiceResumesExactReceiptWithoutNewOperation() {
        val operation = "10000000-0000-4000-8000-000000000001"
        val tunnel = CloudflareSetupResource(operation, ACCOUNT, TUNNEL, null, null,
            CloudflareSetupResource.Kind.TUNNEL, CloudflareSetupResource.Provenance.CREATED)
        val dns = CloudflareSetupResource(operation, ACCOUNT, TUNNEL, ZONE, DNS,
            CloudflareSetupResource.Kind.DNS_RECORD, CloudflareSetupResource.Provenance.CREATED)
        val binding = CloudflareNamedBinding(ACCOUNT, TUNNEL, ZONE, DNS, "https://$HOSTNAME", operation,
            CloudflareTunnelConfiguration(configuration().toString()).fingerprint(), listOf(tunnel, dns))
        val pending = CloudflareSetupJournalSnapshot(UUID.fromString("20000000-0000-4000-8000-000000000002"), null,
            listOf(CloudflareSetupEvent.Started(operation, ACCOUNT, ZONE, HOSTNAME),
                CloudflareSetupEvent.BeforeMutation(operation, CloudflareSetupEvent.Step.CREATE_TUNNEL, ACCOUNT, null, ZONE),
                CloudflareSetupEvent.Resource(tunnel),
                CloudflareSetupEvent.BeforeMutation(operation, CloudflareSetupEvent.Step.CONFIGURE_TUNNEL, ACCOUNT, TUNNEL, ZONE),
                CloudflareSetupEvent.BeforeMutation(operation, CloudflareSetupEvent.Step.CREATE_DNS, ACCOUNT, TUNNEL, ZONE),
                CloudflareSetupEvent.Resource(dns), CloudflareSetupEvent.Prepared(binding)), committed = false)
        Fixture(pending).use { f ->
            f.choices()
            f.existing()
            val catalogueRequests = f.requests.size
            assertTrue(f.requests.none { it.second.endsWith("/token") })
            f.inspect()
            assertEquals(catalogueRequests + 4, f.requests.size)
            assertEquals(0, f.journalOpens)
            f.setup.confirm()
            f.attachment.close()
            f.worker.runNext()
            f.until { f.setup.phase == PhoneCloudflareSetup.Phase.READY }
            assertEquals(1, f.journalOpens)
            assertEquals(pending, f.openedResume)
            assertTrue("Receipt rechecked after remote validation", f.historyReads >= 2)
            assertTrue("Resume must not append even Started", f.journal.isEmpty())
            assertTrue(f.requests.all { it.first == "GET" })
            assertEquals(1, f.requests.count { it.second.endsWith("/token") })
            assertEquals(0, f.host.delivered)
            val replacement = Host()
            f.attachment = f.setup.attachHost(replacement)
            assertEquals(1, replacement.delivered)
            assertEquals(binding, replacement.result!!.binding)
            assertSame(f.journalSink, replacement.resultJournal)
            assertEquals(1, replacement.closed)
            assertEquals(PhoneCloudflareSetup.Phase.CLOSED, f.setup.phase)
            val completedRequests = f.requests.size
            f.setup.confirm(); f.setup.close(); f.worker.drain()
            while (true) (f.main.poll() ?: break).invoke()
            assertEquals(1, replacement.delivered)
            assertEquals(completedRequests, f.requests.size)
            assertTrue(f.journal.isEmpty())
        }
    }

    companion object {
        private const val ACCOUNT = CloudflareCertificateSessionTest.ACCOUNT
        private const val ZONE = CloudflareCertificateSessionTest.ZONE
        private const val TUNNEL = "11111111-2222-4333-8444-555555555555"
        private const val LOCAL = "22222222-2222-4333-8444-555555555555"
        private const val OTHER_TUNNEL = "44444444-4444-4444-8444-444444444444"
        private const val OTHER_HOST = "control-other.example.invalid"
        private const val DNS = "dddddddddddddddddddddddddddddddd"
        private const val HOSTNAME = "control-existing.example.invalid"
        private const val SERVICE = "http://127.0.0.1:18888"
        private fun tunnel(id: String, remote: Boolean) = JSONObject().put("id", id).put("name", "Synthetic connection")
            .put("config_src", if (remote) "cloudflare" else "local").put("deleted_at", JSONObject.NULL)
        private fun configuration(hostname: String = HOSTNAME) = JSONObject().put("ingress", JSONArray().put(JSONObject()
            .put("hostname", hostname).put("service", SERVICE)
            .put("originRequest", JSONObject().put("httpHostHeader", SERVICE.removePrefix("http://"))))
            .put(JSONObject().put("service", "http_status:404")))
        private fun envelope(value: Any) = JSONObject().put("success", true).put("result", value)
        private fun numberedId(index: Int) = "33333333-3333-4333-8333-${index.toString().padStart(12, '0')}"
        private fun localPage() = JSONArray().apply { (1..50).forEach { put(tunnel(numberedId(it), false)) } }
        internal fun preparedReceipt(index: Int = 1, fingerprint: String = CloudflareTunnelConfiguration(configuration().toString()).fingerprint()): CloudflareSetupJournalSnapshot {
            val operation = "10000000-0000-4000-8000-${index.toString().padStart(12, '0')}"
            val owner = UUID.fromString("20000000-0000-4000-8000-${index.toString().padStart(12, '0')}")
            val resources = listOf(
                CloudflareSetupResource(operation, ACCOUNT, TUNNEL, null, null, CloudflareSetupResource.Kind.TUNNEL, CloudflareSetupResource.Provenance.CREATED),
                CloudflareSetupResource(operation, ACCOUNT, TUNNEL, ZONE, DNS, CloudflareSetupResource.Kind.DNS_RECORD, CloudflareSetupResource.Provenance.ADOPTED),
            )
            val binding = CloudflareNamedBinding(ACCOUNT, TUNNEL, ZONE, DNS, "https://$HOSTNAME", operation, fingerprint, resources)
            return CloudflareSetupJournalSnapshot(owner, null, listOf(
                CloudflareSetupEvent.Started(operation, ACCOUNT, ZONE, HOSTNAME),
                CloudflareSetupEvent.BeforeMutation(operation, CloudflareSetupEvent.Step.CREATE_TUNNEL, ACCOUNT, null, ZONE),
                CloudflareSetupEvent.Resource(resources[0]), CloudflareSetupEvent.Resource(resources[1]), CloudflareSetupEvent.Prepared(binding),
            ), committed = false)
        }
        private fun loginUrl(): String {
            val key = Base64.getUrlEncoder().encodeToString(ByteArray(32) { 7 })
            return "https://dash.cloudflare.com/argotunnel?aud=&callback=https%3A%2F%2Flogin.cloudflareaccess.org%2F" + key.replace("=", "%3D")
        }
    }
}
