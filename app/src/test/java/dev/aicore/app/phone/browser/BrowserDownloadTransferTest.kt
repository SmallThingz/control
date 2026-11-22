package dev.aicore.app.phone.browser

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserDownloadTransferTest {
    @Test
    fun namesRespectExtendedDispositionAndUseOnlyASafeBasename() {
        assertEquals("café+notes.txt", browserDownloadName(
            "attachment; filename=other.txt; filename*=UTF-8''caf%C3%A9+notes.txt", "url.txt",
        ))
        assertEquals("file.txt", browserDownloadName("attachment; filename*=ISO-8859-1''..%2Ffile.txt", "url.txt"))
        assertEquals("a_b.txt", browserDownloadName("attachment; filename=\"..\\..\\a:b.txt\"", "url.txt"))
        assertEquals("plain.txt", browserDownloadName("attachment; filename=\"plain.txt\"; filename*=bad''%GG", "url.txt"))
        assertEquals("part;two.txt", browserDownloadName("attachment; other=\"abc;filename=no\"; filename=\"part;two.txt\"", "url.txt"))
        assertEquals("bidi_file.txt", browserDownloadName(null, "bidi\u202efile.txt"))
        assertEquals("download", browserDownloadName("attachment; filename=\"../..\"", "."))
        val longName = browserDownloadName(null, "🙂".repeat(100) + ".pdf")
        assertTrue(longName.endsWith(".pdf"))
        assertTrue(longName.toByteArray(Charsets.UTF_8).size <= 255)
        assertFalse('\uFFFD' in longName)
    }

    @Test
    fun unsafeSchemesAndCredentialsInUrlsAreRejected() {
        for (url in listOf("data:text/plain,hi", "blob:https://example.com/id", "file:///etc/hosts",
            "content://provider/file", "https://user:secret@example.com/file", "https://example.com:70000/file",
        )) {
            assertNull(BrowserDownloadRequest.from(url, null, null, null, null))
        }
        val request = request("https://Example.com:443/f?signature=fixture#fragment", "https://example.com/page")
        assertEquals("https://example.com", request.sourceOrigin)
        assertEquals("f", request.name)
        assertEquals("https://Example.com:443/f?signature=fixture", request.url.toString())
        assertTrue(request.maySendCookies)
    }

    @Test
    fun cookieIsFetchedPerApprovedSameOriginUrlAndNeverFollowsOriginChanges() {
        val fixture = Fixture(
            "https://files.example.com/a/file" to Response(302, "/b/file"),
            "https://files.example.com/b/file" to Response(302, "?version=2"),
            "https://files.example.com/b/file?version=2" to Response(307, "https://cdn.example.com/file"),
            "https://cdn.example.com/file" to Response(302, "https://files.example.com/c/file"),
            "https://files.example.com/c/file" to Response(),
        )
        fixture.copy(request("https://files.example.com/a/file", "https://files.example.com/approved"))
        assertEquals(listOf(
            "https://files.example.com/a/file",
            "https://files.example.com/b/file",
            "https://files.example.com/b/file?version=2",
        ), fixture.cookieRequests)
        assertEquals(
            listOf("fixture=a", "fixture=b", "fixture=b", null, null),
            fixture.connections.map { it.getRequestProperty("Cookie") },
        )
        assertTrue(fixture.connections.all { it.disconnected && !it.instanceFollowRedirects })
    }

    @Test
    fun differentSourceHostOrPortDoesNotLookUpCookies() {
        for (source in listOf("https://example.com", "https://files.example.com:444", null)) {
            val url = "https://files.example.com/download"
            val fixture = Fixture(url to Response())
            fixture.copy(request(url, source))
            assertTrue(fixture.cookieRequests.isEmpty())
            assertNull(fixture.connections.single().getRequestProperty("Cookie"))
        }
        val url = "https://files.example.com/download"
        val fixture = Fixture(url to Response(301, "https://files.example.com:444/download"),
            "https://files.example.com:444/download" to Response())
        fixture.copy(request(url, url))
        assertEquals(listOf("fixture=download", null), fixture.connections.map { it.getRequestProperty("Cookie") })
    }

    @Test
    fun insecureRedirectAndCleartextDisallowedByPolicyNeverOpenTransport() {
        val url = "https://files.example.com/download"
        val fixture = Fixture(url to Response(302, "http://files.example.com/file"))
        val redirect = assertThrows(BrowserDownloadFailure::class.java) { fixture.copy(request(url, url)) }
        assertEquals(BrowserDownloadFailure.Reason.REDIRECT, redirect.reason)
        assertEquals(1, fixture.connections.size)
        assertFalse(fixture.destination.created)
        val blocked = Fixture()
        val cleartext = assertThrows(BrowserDownloadFailure::class.java) {
            blocked.copy(request("http://files.example.com/download", null))
        }
        assertEquals(BrowserDownloadFailure.Reason.CLEAR_TEXT, cleartext.reason)
        assertTrue(blocked.connections.isEmpty())
    }

    @Test
    fun filePublishesAfterCloseAndCancellationCannotUndoPublication() {
        val url = "https://files.example.com/file"
        val payload = ByteArray(48 * 1024) { it.toByte() }
        val fixture = Fixture(url to Response(body = payload))
        val progress = mutableListOf<Pair<Long, Long>>()
        fixture.copy(request(url, null)) { copied, length -> progress += copied to length }
        assertArrayEquals(payload, fixture.destination.bytes.toByteArray())
        assertTrue(fixture.destination.published)
        assertFalse(fixture.destination.discarded)
        assertFalse(fixture.cancellation.cancel())
        assertEquals(0L to payload.size.toLong(), progress.first())
        assertEquals(payload.size.toLong() to payload.size.toLong(), progress.last())
    }

    @Test
    fun cancellationAndDiskWriteFailureRemovePartialFile() {
        val url = "https://files.example.com/file"
        val body = ByteArray(48 * 1024)
        val cancelling = Fixture(url to Response(body = body))
        assertThrows(BrowserDownloadCancelled::class.java) {
            cancelling.copy(request(url, null)) { copied, _ -> if (copied > 0) cancelling.cancellation.cancel() }
        }
        assertTrue(cancelling.destination.bytes.size() in 1 until body.size)
        assertTrue(cancelling.destination.discarded)
        assertFalse(cancelling.destination.published)
        val failing = Fixture(url to Response(body = body))
        failing.destination.diskFull = true
        assertThrows(IOException::class.java) { failing.copy(request(url, null)) }
        assertTrue(failing.destination.discarded)
        assertFalse(failing.destination.published)
    }

    @Test
    fun shortAndFailedPublicationRemovePartialFile() {
        val url = "https://files.example.com/file"
        val short = Fixture(url to Response(length = 900))
        val incomplete = assertThrows(BrowserDownloadFailure::class.java) { short.copy(request(url, null)) }
        assertEquals(BrowserDownloadFailure.Reason.INCOMPLETE, incomplete.reason)
        assertTrue(short.destination.discarded)
        assertFalse(short.destination.published)
        val failing = Fixture(url to Response())
        failing.destination.publicationFailed = true
        assertThrows(IOException::class.java) { failing.copy(request(url, null)) }
        assertTrue(failing.destination.discarded)
        assertFalse(failing.destination.published)
    }

    @Test
    fun authenticationErrorAndUnexpectedLoginPageDoNotCreateFile() {
        val url = "https://files.example.com/file"
        val unauthorized = Fixture(url to Response(401))
        val status = assertThrows(BrowserDownloadFailure::class.java) { unauthorized.copy(request(url, url)) }
        assertEquals(BrowserDownloadFailure.Reason.HTTP, status.reason)
        assertEquals(401, status.code)
        assertFalse(unauthorized.destination.created)
        val login = Fixture(url to Response(type = "text/html; charset=utf-8"))
        val content = assertThrows(BrowserDownloadFailure::class.java) { login.copy(request(url, url)) }
        assertEquals(BrowserDownloadFailure.Reason.CONTENT, content.reason)
        assertFalse(login.destination.created)
    }

    private fun request(url: String, source: String?) =
        requireNotNull(BrowserDownloadRequest.from(url, "fixture", null, "application/pdf", source))

    private class Fixture(vararg responses: Pair<String, Response>) {
        val cookieRequests = mutableListOf<String>()
        val connections = mutableListOf<Connection>()
        val destination = Destination()
        val cancellation = BrowserDownloadCancellation()
        private val responses = responses.toMap()

        fun copy(request: BrowserDownloadRequest, progress: (Long, Long) -> Unit = { _, _ -> }) {
            BrowserDownloadTransfer(
                cleartextAllowed = { false },
                cookieFor = {
                    cookieRequests += it
                    val path = URI(it).path.trim('/').substringBefore('/')
                    "fixture=$path"
                },
                openConnection = {
                    Connection(it.toURL(), responses.getValue(it.toString())).also(connections::add)
                },
            ).copy(request, cancellation, {
                destination.created = true
                destination
            }, progress)
        }
    }

    private class Destination : BrowserDownloadDestination {
        val bytes = ByteArrayOutputStream()
        var created = false
        var closed = false
        var published = false
        var discarded = false
        var diskFull = false
        var publicationFailed = false

        override fun open() = object : OutputStream() {
            override fun write(b: Int) {
                if (diskFull) throw IOException("fixture")
                bytes.write(b)
            }

            override fun close() { closed = true }
        }

        override fun publish() {
            assertTrue(closed)
            if (publicationFailed) throw IOException("fixture")
            published = true
        }

        override fun discard(): Boolean {
            discarded = true
            return true
        }
    }

    private data class Response(
        val status: Int = 200,
        val redirect: String? = null,
        val type: String = "application/pdf",
        val body: ByteArray = byteArrayOf(1, 2, 3),
        val length: Long = body.size.toLong(),
    )

    private class Connection(url: URL, private val response: Response) : HttpURLConnection(url) {
        var disconnected = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode() = response.status
        override fun getContentType() = response.type
        override fun getContentLengthLong() = response.length
        override fun getHeaderField(name: String?) = if (name == "Location") response.redirect else null
        override fun getInputStream() = ByteArrayInputStream(response.body)
    }
}
