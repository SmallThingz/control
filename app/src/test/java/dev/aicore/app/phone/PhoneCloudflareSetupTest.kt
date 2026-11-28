package dev.aicore.app.phone

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.Base64
import java.util.UUID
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

/** Actual controller, login facade/Child and management/setup operations. Synthetic Process,
 * queued main/HTTP work and an interceptor which never proceeds: no browser/account/network.
 */
class PhoneCloudflareSetupTest {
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

    private class Host : PhoneCloudflareSetup.Host {
        var attached = true
        var opened = 0
        var delivered = 0
        var closed = 0
        var accepted = true
        var result: CloudflarePreparedNamedSetup? = null
        var resultJournal: CloudflareSetupJournal? = null
        override fun render() { check(attached) }
        override fun selectionChanged() { check(attached) }
        override fun openBrowser(url: String): Boolean { check(attached); assertEquals(loginUrl(), url); opened++; return true }
        override fun prepared(value: CloudflarePreparedNamedSetup, journal: CloudflareSetupJournal): Boolean {
            check(attached); result = value; resultJournal = journal; delivered++; return accepted
        }
        override fun closed() { check(attached); closed++ }
        override fun close() { attached = false }
    }

    private class Fixture(private val pending: CloudflareSetupJournalSnapshot? = null) : AutoCloseable {
        val home = Files.createTempDirectory("control-setup-controller-").toFile()
        val process = Process()
        val main = LinkedBlockingQueue<() -> Unit>()
        val worker = Worker()
        val journal = mutableListOf<CloudflareSetupEvent>()
        val journalSink = CloudflareSetupJournal { journal += it }
        var journalOpens = 0
        var openedResume: CloudflareSetupJournalSnapshot? = null
        var historyReads = 0
        val requests = mutableListOf<Pair<String, String>>()
        val host = Host()
        private val launched = CountDownLatch(1)
        private val login = CloudflareAccountLogin.controlled(
            launch = { ticket, callback ->
                CloudflareLoginProcess.launchOwned(home, ticket, callback, { process }).also { launched.countDown() }
            }, post = { main.add(it) })
        private val http = CloudflareManagementHttp(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath.removePrefix("/client/v4")
            requests += request.method to path
            // A successful create is deliberately not synthesized by the failure control.
            if (request.method == "POST") {
                assertEquals("/accounts/$ACCOUNT/cfd_tunnel", path)
                throw IOException("synthetic uncertain create response")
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
                "/accounts/$ACCOUNT/cfd_tunnel/$TUNNEL/token" -> "synthetic-connector-token"
                else -> error("Unexpected synthetic operation")
            }
            val envelope = JSONObject().put("success", true).put("result", value)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("synthetic")
                .body(envelope.toString().toResponseBody("application/json".toMediaType())).build()
        }.build())
        val setup = PhoneCloudflareSetup(login, SERVICE, object : PhoneCloudflareSetup.Journals {
            override fun history(): List<CloudflareSetupJournalSnapshot> {
                historyReads++
                return listOfNotNull(pending)
            }
            override fun open(resume: CloudflareSetupJournalSnapshot?): CloudflareSetupJournal {
                assertEquals(pending, resume)
                openedResume = resume
                journalOpens++
                return journalSink
            }
        }, http, worker) { main.add(it) }
        var attachment = setup.attachHost(host)

        fun begin() {
            setup.beginLogin()
            assertTrue(launched.await(3, TimeUnit.SECONDS))
            until { host.opened == 1 }
            assertTrue(process.isAlive)
        }

        fun beginDetached() {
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

        fun choices() {
            begin(); finishLogin(); worker.runNext()
            until { setup.phase == PhoneCloudflareSetup.Phase.CHOOSING }
            assertTrue(requests.all { it.first == "GET" })
            assertTrue(journal.isEmpty())
            assertEquals(0, journalOpens)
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
            until { !home.exists() }
            while (true) (main.poll() ?: break).invoke()
            assertFalse(process.isAlive)
            assertTrue(worker.isTerminated)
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

    @Test fun confirmedAdoptionWaitsForCurrentAttachmentAndStagesOnlyOnce() = Fixture().use { f ->
        f.choices()
        f.setup.select(1); f.setup.review()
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
        f.choices(); f.setup.select(1); f.setup.review(); f.setup.confirm()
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
        val count = f.requests.size
        f.setup.confirm(); f.setup.beginLogin()
        assertEquals(count, f.requests.size)
        assertEquals(0, f.host.delivered)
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
            val catalogueRequests = f.requests.size
            assertTrue(f.requests.none { it.second.endsWith("/token") })
            f.setup.select(1); f.setup.review()
            assertEquals(catalogueRequests, f.requests.size)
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
    }
}
