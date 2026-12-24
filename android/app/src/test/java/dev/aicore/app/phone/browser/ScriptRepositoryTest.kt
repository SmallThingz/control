package dev.aicore.app.phone.browser

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class ScriptRepositoryTest {
    @Test fun pullProfileProtectsTokenAndRepositoryTogether() {
        val keys = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }
        val key = keys.generateKey()
        val settings = JSONObject().put("repo", "owner/private").put("token", "example-secret-token")
        val sealed = ScriptAutoSync.seal(settings, key)
        assertFalse(String(sealed).contains("example-secret-token"))
        assertFalse(sealed.contentEquals(ScriptAutoSync.seal(settings, key)))
        val restored = ScriptAutoSync.open(sealed, key)
        assertEquals("example-secret-token", restored.getString("token"))
        assertEquals("owner/private", restored.getString("repo"))
        assertTrue(restored.isNull("dataRepo"))
        assertThrows(javax.crypto.AEADBadTagException::class.java) { ScriptAutoSync.open(sealed, keys.generateKey()) }
        sealed[12] = (sealed[12].toInt() xor 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java) { ScriptAutoSync.open(sealed, key) }
        assertThrows(IllegalArgumentException::class.java) { ScriptAutoSync.open(sealed.take(20).toByteArray(), key) }
    }

    @Test fun resumePullThrottlesAndRecoversFromClockRollback() {
        val last = 1_700_000_000_000L
        assertFalse(ScriptAutoSync.due(last, last))
        assertFalse(ScriptAutoSync.due(last, last + 899_999))
        assertTrue(ScriptAutoSync.due(last, last + 900_000))
        assertTrue(ScriptAutoSync.due(last, last - 60_000))
    }

    private val first = "codex-9d3201ff0cc42d4c2f6e0ed556be40cdfea5b578"
    private val second = "codex-059522a14676e86f366c3b250228e16511b03cf8"
    private val site = "https://example.org"
    private val factory = "(api) => ({load(){}, unload(){}})"

    private fun record(id: String = first, origin: String = if (id == second) "all-websites" else site) = JSONObject()
        .put("id", id)
        .put("enabled", true)
        .put("factory", factory)
        .put("assets", JSONObject().put("ui/settings.json", "{}").put("theme.css", "body{}"))
        .put("package", JSONObject().put("name", "Reader").put("namespace", "test")
            .put("origin", origin).put("runAt", "document_start").put("allFrames", true))

    private fun catalog(vararg records: JSONObject) = JSONObject()
        .put("version", 1).put("autoRun", true).put("scripts", JSONArray(records.toList()))

    @Test fun decodesCompiledScriptsAndPreservesOrderedSitesAndFramePolicy() {
        val sites = JSONArray().put(site).put("https://*.example.net")
        val row = record()
        row.getJSONObject("package").put("origins", sites)
        val scripts = ScriptRepository.decode(catalog(row, record(second, "all-websites")))
        val script = scripts.getValue(first)
        assertEquals(factory, script.getString("factory"))
        assertEquals("document_start", script.getString("runAt"))
        assertTrue(script.getBoolean("allFrames"))
        assertTrue(script.getBoolean("enabled"))
        assertEquals(sites.toString(), script.getJSONArray("origins").toString())
        val owners = script.getJSONObject("storageIds")
        assertEquals(first, owners.getString(site))
        assertEquals("codex-862099d8ae7ddae81feb745d8892aefb58f3b20a", owners.getString("https://*.example.net"))
        assertEquals("all-websites", scripts.getValue(second).getJSONArray("origins").getString(0))
    }

    @Test fun globalAndIndividualSwitchesBothControlExecution() {
        val disabled = record().put("enabled", false)
        val catalog = catalog(disabled, record(second))
        assertFalse(ScriptRepository.decode(catalog).getValue(first).getBoolean("enabled"))
        catalog.put("autoRun", false)
        assertTrue(ScriptRepository.decode(catalog).values.none { it.getBoolean("enabled") })
    }

    @Test fun dataOverlaysOnlyTheMatchingScriptsSettings() {
        val prefs = """{"theme":"moon"}"""
        val input = catalog(record(), record(second))
        input.put("data", JSONObject().put("settings", JSONObject().put(first, prefs)))
        val scripts = ScriptRepository.decode(input)
        val assets = scripts.getValue(first).getJSONObject("assets")
        assertEquals(prefs, assets.getString("ui/settings.json"))
        assertEquals("body{}", assets.getString("theme.css"))
        assertEquals("{}", scripts.getValue(second).getJSONObject("assets").getString("ui/settings.json"))
        assertEquals("{}", input.getJSONArray("scripts").getJSONObject(0).getJSONObject("assets").getString("ui/settings.json"))
    }

    @Test fun scriptsOnlyPullKeepsExistingSettingsAndIgnoresEmbeddedData() {
        val incoming = catalog(record()).put("data", JSONObject().put("settings", JSONObject().put(first, "untrusted")))
        val previous = JSONObject().put(first, """{"local":true}""").put(second, "{}")
        ScriptRepository.mergeSettings(incoming, null, previous)
        val settings = incoming.getJSONObject("data").getJSONObject("settings")
        assertEquals(previous.getString(first), settings.getString(first))
        assertFalse(settings.has(second))
        assertTrue(previous.has(second))
        ScriptRepository.mergeSettings(incoming, null, null)
        assertFalse(incoming.has("data"))
    }

    @Test fun wildcardStorageChecksSchemePortAndDomainBoundaries() {
        val wildcard = "https://*.example.org"
        assertTrue(ScriptRepository.matches(wildcard, site))
        assertTrue(ScriptRepository.matches(wildcard, "https://cdn.example.org"))
        assertTrue(ScriptRepository.matches("https://*.example.*", "https://cdn.example.org"))
        for (wrong in listOf("https://notexample.org", "https://example.org.evil", "http://example.org", "https://example.org:8888")) {
            assertFalse(ScriptRepository.matches(wildcard, wrong))
        }
        assertFalse(ScriptRepository.matches("all-websites", "file:///tmp/page"))
        assertFalse(ScriptRepository.matches("all-websites", "null"))
        assertFalse(ScriptRepository.matches(site, "https://cdn.example.org"))
    }

    @Test fun explicitSecondaryOriginHasItsOwnDesktopStorageIdentity() {
        val row = record()
        val secondary = "https://other.example"
        row.getJSONObject("package").put("origins", JSONArray().put(site).put(secondary))
        val owners = ScriptRepository.decode(catalog(row)).getValue(first).getJSONObject("storageIds")
        assertEquals("codex-9692e936953cd62f69f5d99d953770bc2c087e6f", owners.getString(secondary))
    }

    @Test fun rejectsUnsupportedVersionsAndAmbiguousIdentities() {
        for (input in listOf(catalog(record()).put("version", 2), catalog(record(), record()), catalog(record("../local")))) {
            assertThrows(IllegalArgumentException::class.java) { ScriptRepository.decode(input) }
        }
    }

    @Test fun rejectsUnsafeAndMismatchedOrigins() {
        for (origin in listOf("file:///tmp/page", "https://example.org/path", "https://user@example.org")) {
            assertThrows(IllegalArgumentException::class.java) { ScriptRepository.decode(catalog(record(origin = origin))) }
        }
        for (sites in listOf(JSONArray().put("https://other.example"), JSONArray().put(site).put("all-websites"))) {
            val row = record()
            row.getJSONObject("package").put("origins", sites)
            assertThrows(IllegalArgumentException::class.java) { ScriptRepository.decode(catalog(row)) }
        }
    }

    private class Reply(url: URL, private val body: String, private val status: Int = 200) : HttpURLConnection(url) {
        var closed = false
        override fun disconnect() { closed = true }
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = body.byteInputStream()
    }

    @Test fun sameRepositoryUsesOneCommitEvenWhenAddressesDiffer() {
        val sha = "a".repeat(40)
        val replies = mutableListOf<Reply>()
        val remote = ScriptRemote.parse("Owner/control-scripts")
        val same = ScriptRemote.parse("https://github.com/owner/control-scripts.git/")
        assertEquals(remote, same)
        val (scripts, data) = remote.pull(same, "private-key") { url ->
            Reply(url, when (replies.size) {
                0 -> """[{"sha":"$sha"}]"""
                1 -> """{"version":1}"""
                else -> """{"settings":{}}"""
            }).also(replies::add)
        }
        assertEquals(1, scripts.getInt("version"))
        assertTrue(requireNotNull(data).has("settings"))
        assertEquals(listOf("/commits?per_page=1", "/contents/userscripts.json?ref=$sha", "/contents/data.json?ref=$sha"),
            replies.map { it.url.toString().removePrefix("https://api.github.com/repos/owner/control-scripts") })
        for (request in replies) {
            assertEquals("Bearer private-key", request.getRequestProperty("Authorization"))
            assertTrue(request.closed)
            assertFalse(request.instanceFollowRedirects)
            assertFalse(request.useCaches)
        }
        assertEquals("application/vnd.github.raw+json", replies.last().getRequestProperty("Accept"))
    }

    @Test fun gitLabSubgroupsResolveSeparateDataRevisionAndNeverSendTokenInUrl() {
        val scripts = ScriptRemote.parse("https://gitlab.com/group/team/scripts.git")
        val data = ScriptRemote.parse("https://gitlab.com/group/team/data")
        val commits = listOf("1".repeat(40), "2".repeat(64))
        val requests = mutableListOf<Reply>()
        scripts.pull(data, "private-key") { url ->
            val sha = commits[requests.size / 2]
            Reply(url, if (url.path.endsWith("/commits")) """[{"id":"$sha"}]""" else "{}").also(requests::add)
        }
        assertEquals(4, requests.size)
        requests.forEachIndexed { i, conn ->
            val repo = if (i < 2) "scripts" else "data"
            val file = if (i < 2) "userscripts.json" else "data.json"
            val route = if (i % 2 == 0) "commits?per_page=1" else "files/$file/raw?ref=${commits[i / 2]}"
            assertEquals("https://gitlab.com/api/v4/projects/group%2Fteam%2F$repo/repository/$route", conn.url.toString())
            assertEquals("private-key", conn.getRequestProperty("PRIVATE-TOKEN"))
            assertFalse(conn.requestProperties.containsKey("Authorization"))
        }
    }

    @Test fun codebergUsesForgejoRawRouteAndSkipsUnrequestedData() {
        val sha = "0".repeat(40)
        val requests = mutableListOf<Reply>()
        val scripts = ScriptRemote.parse("https://codeberg.org/team/scripts.git")
        val (_, data) = scripts.pull(null, "fixture") { url ->
            Reply(url, if (requests.isEmpty()) """[{"sha":"$sha"}]""" else "{}").also(requests::add)
        }
        assertEquals(null, data)
        assertEquals(2, requests.size)
        assertTrue(requests.first().url.toString().startsWith("https://codeberg.org/api/v1/repos/team/scripts/commits?limit=1"))
        assertEquals("https://codeberg.org/api/v1/repos/team/scripts/raw/userscripts.json?ref=$sha", requests.last().url.toString())
        assertTrue(requests.all { it.getRequestProperty("Authorization") == "token fixture" })
    }

    @Test fun credentialsCannotCrossHostsOrEscapeThroughInvalidAddressesOrFailures() {
        val github = ScriptRemote.parse("owner/project")
        val gitlab = ScriptRemote.parse("https://gitlab.com/team/data")
        for (invalid in listOf("https://user:secret@github.com/team/project", "https://github.com/team/project?key=secret",
            "https://github.com.evil.test/team/project", "https://github.com:80/team/project", "https://github.com/team/%2f",
            "https://gitlab.com/name/../project", "https://codeberg.org/name/.git", "a/b/c", "http://github.com/team/project")) {
            val error = assertThrows(IllegalArgumentException::class.java) { ScriptRemote.parse(invalid) }
            assertFalse(error.message.orEmpty().contains("secret"))
        }
        assertThrows(IllegalArgumentException::class.java) { github.pull(gitlab, "secret") { error("Unexpected network request") } }
        assertThrows(IllegalArgumentException::class.java) { github.pull(null, "secret\nvalue") { error("Unexpected network request") } }
        lateinit var response: Reply
        val error = assertThrows(IllegalStateException::class.java) {
            github.pull(null, "secret") { Reply(it, "secret", 302).also { response = it } }
        }
        assertFalse(error.message.orEmpty().contains("secret"))
        assertTrue(response.closed)
        assertFalse(response.instanceFollowRedirects)
    }

    @Test fun refusesSymbolicOrMalformedCommitsAndDoesNotExposePrivateResponseBodies() {
        for (body in listOf("[]", """[{"sha":"main"}]""", """[{"sha":"../../private"}]""", "private")) {
            var count = 0
            val error = assertThrows(IllegalArgumentException::class.java) {
                ScriptRemote.parse("owner/project").pull(null, "") { url ->
                    count++
                    Reply(url, body)
                }
            }
            assertFalse(error.message.orEmpty().contains("private"))
            assertEquals(1, count)
        }
    }

    @Test fun localManagerRoundTripsLegacySourceAndKeepsDisabledEditsOff() {
        val old = parseScript(site, "Test", "function load(){}").put("enabled", false)
        val pkg = ExtensionManager.localPackage(old)
        assertEquals("isolated", pkg.getString("world"))
        assertEquals("main.js", pkg.getString("entry"))
        assertEquals("function load(){}", pkg.getJSONArray("files").getJSONObject(0).getString("source"))
        val before = ExtensionManager.revision(old)
        pkg.getJSONArray("files").put(JSONObject().put("path", "ui/settings.json").put("source", "{}"))
        val saved = ExtensionManager.localScript(pkg, old)
        assertFalse(saved.getBoolean("enabled"))
        assertEquals("{}", saved.getJSONObject("assets").getString("ui/settings.json"))
        assertEquals(pkg.toString(), ExtensionManager.localPackage(saved).toString())
        val after = ExtensionManager.revision(saved)
        assertFalse(before == after)
        assertEquals(after, ExtensionManager.revision(saved.put("enabled", true)))
    }

    @Test fun localManagerCannotMovePrivateStorageToAnotherSiteOrAcceptUnsupportedPackages() {
        val old = parseScript(site, "Example", "function load(){}")
        for ((key, value) in listOf("origin" to "https://elsewhere.example", "world" to "page",
            "allFrames" to true, "origins" to JSONArray().put(site), "entry" to "missing.js")) {
            val pkg = ExtensionManager.localPackage(old).put(key, value)
            assertThrows(IllegalArgumentException::class.java) { ExtensionManager.localScript(pkg, old) }
        }
        for (path in listOf("../test.js", "main.js", "other.ts", "extra.mjs")) {
            val pkg = ExtensionManager.localPackage(old)
            pkg.getJSONArray("files").put(JSONObject().put("path", path).put("source", ""))
            assertThrows(IllegalArgumentException::class.java) { ExtensionManager.localScript(pkg, old) }
        }
        val pkg = ExtensionManager.localPackage(old).put("origin", "http://example.org")
        assertThrows(IllegalArgumentException::class.java) { ExtensionManager.localScript(pkg, null) }
    }
}
