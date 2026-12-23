package dev.aicore.app.phone

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import dev.aicore.app.phone.browser.openResolvedBrowser
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhoneBrowserChoiceTest {
    @Test fun publicOpenRequiresExactResolvedPackageAndFocusThroughDispatch() {
        val wanted = "org.example.public"
        var launches = 0
        for (actual in listOf(null, "org.example.different"))
            assertFalse(openResolvedBrowser(wanted, { true }, { actual }, { launches++ }))
        assertFalse(openResolvedBrowser(wanted, { false }, { error("background lookup") }, { launches++ }))
        var focused = true
        assertFalse(openResolvedBrowser(wanted, { focused }, { focused = false; wanted }, { launches++ }))
        assertEquals(0, launches)
        assertTrue(openResolvedBrowser(wanted, { true }, { wanted }, { launches++ }))
        assertEquals(1, launches)
    }

    @Test fun pollSendsCatalogOnlyWhenRequestedAlongsideTheExactSelection() {
        val seen = LinkedBlockingQueue<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/phone/poll") { exchange ->
            seen.add(JSONObject(exchange.requestBody.bufferedReader().use { it.readText() }).getJSONObject("cdp_backend"))
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".toByteArray()) }
        }
        server.start()
        try {
            val transport = PhoneTransport("http://127.0.0.1:${server.address.port}", "0".repeat(64))
            val selected = PhoneBrowserSelection("org.example.connected", "0".repeat(32))
            transport.post("poll", cdpBackend = selected)
            transport.post("poll", cdpBackend = selected, browserPackages = listOf("org.example.other"), selectedBrowserReady = true)
            assertFalse(seen.remove().has("catalog"))
            val backend = seen.remove()
            assertEquals(selected.packageName, backend.getString("package_name"))
            assertEquals(selected.revision, backend.getString("revision"))
            val catalog = backend.getJSONObject("catalog")
            assertTrue(catalog.getBoolean("selected_ready"))
            assertFalse(catalog.getBoolean("built_in"))
            assertEquals("org.example.other", catalog.getJSONArray("packages").getString(0))
        } finally {
            server.stop(0)
        }
    }

    @Test fun queuedBrowserRouteCannotFollowAReplacementOrDisabledControl() {
        val selected = PhoneBrowserSelection("org.example.browser", "revision1", disableBuiltIn = false)
        for (name in listOf("browser_open", "browser_open_external", "cdp_tabs")) {
            val action = PhoneAction("job", "android", name).bindBrowser(selected)
            assertTrue(action.browserCurrent(selected.copy()))
            assertFalse(action.browserCurrent(selected.copy(packageName = "org.example.other")))
            assertFalse(action.browserCurrent(selected.copy(revision = "revision2")))
            assertFalse(action.browserCurrent(selected.copy(disableBuiltIn = true)))
        }
        val unrelated = PhoneAction("job", "termux", "workspace_status")
        assertSame(unrelated, unrelated.bindBrowser(selected))
    }
}
