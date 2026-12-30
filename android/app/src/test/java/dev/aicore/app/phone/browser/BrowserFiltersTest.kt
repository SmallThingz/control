package dev.aicore.app.phone.browser

import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BrowserFiltersTest {
    @get:Rule val folder = TemporaryFolder()
    private val now = 1_700_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)

    @Test fun catalogUsesFixedHttpsSourcesAndNoPrivateImports() {
        val groups = BrowserFilters.sources
        assertEquals(25, groups.size)
        assertEquals(5, groups.keys.count { it.startsWith("subscription-") })
        assertFalse("custom.txt" in groups)
        assertTrue(groups.values.all { it.isNotEmpty() })
        groups.values.flatten().map(::URI).forEach {
            assertEquals("https", it.scheme)
            assertTrue(it.host != null && it.userInfo == null && it.query == null && it.fragment == null)
        }
    }

    @Test fun cachedListsLoadBeforeRefreshAndCustomRulesStayLocal() {
        val dir = folder.root
        val old = File(dir, "one.txt").apply { writeText("||old.example^"); setLastModified(now) }
        val custom = File(dir, "custom.txt").apply { writeText("! local\n@@||site.example^\n") }
        val local = File(dir, "retired.txt").apply { writeText("||local.example^") }
        var downloads = 0
        val loads = mutableListOf<List<String>>()
        val cache = BrowserFilters.Cache(dir, mapOf("one.txt" to listOf("one")), { _, file ->
            downloads++
            file.writeText("||new.example^")
        }) { files -> loads.add(files.map { it.readText() }) }
        cache.refresh(24, now)
        cache.refresh(24, now + hour)
        assertEquals(0, downloads)
        assertEquals(listOf(listOf(old.readText(), local.readText(), custom.readText())), loads)
        assertEquals(23 * hour, cache.nextCheck(24, now + hour))
        cache.refresh(6, now + 6 * hour)
        assertEquals(1, downloads)
        assertEquals("||new.example^\n", old.readText())
        assertEquals("! local\n@@||site.example^\n", custom.readText())
        assertEquals("||local.example^", local.readText())
        assertEquals(custom.readText(), loads.last().last())
        assertFalse(File(dir, ".update").exists())
    }

    @Test fun failedGroupsKeepAllTheirOldPartsAndOtherGroupsCanRefresh() {
        val dir = folder.root
        val keep = File(dir, "keep.txt").apply { writeText("||old.example^"); setLastModified(now) }
        val groups = mapOf("keep.txt" to listOf("shared", "missing"), "other.txt" to listOf("shared"))
        val requests = mutableListOf<String>()
        val cache = BrowserFilters.Cache(dir, groups, { url, file ->
            requests.add(url)
            if (url == "missing") throw IOException()
            file.writeText("||updated.example^")
        }) { true }
        cache.refresh(24, now - hour)
        cache.refresh(24, now - hour + 1)
        assertEquals(listOf("shared", "missing"), requests)
        assertEquals("||old.example^", keep.readText())
        assertEquals("||updated.example^\n", File(dir, "other.txt").readText())
        assertEquals(900_000L, cache.nextCheck(24, now))
    }

    @Test fun failedSharedFetchIsAttemptedOncePerPassAndRecoversAtNextScheduledRefresh() {
        val dir = folder.root
        val first = File(dir,"first.txt").apply { writeText("||first-old.example^"); setLastModified(now-24*hour) }
        val second = File(dir,"second.txt").apply { writeText("||second-old.example^"); setLastModified(now-24*hour) }
        val groups = linkedMapOf(
            "first.txt" to listOf("missing","shared"),
            "second.txt" to listOf("missing"),
            "third.txt" to listOf("shared"),
            "fourth.txt" to listOf("shared"))
        val requests = mutableListOf<String>()
        var unavailable = true
        val cache = BrowserFilters.Cache(dir,groups,{ url,file ->
            requests.add(url)
            file.writeText("||$url.example^")
            if (url=="missing" && unavailable) throw IOException("private failed source")
        }) { true }
        cache.refresh(24,now)
        assertEquals(listOf("missing","shared"),requests)
        assertEquals("||first-old.example^",first.readText())
        assertEquals("||second-old.example^",second.readText())
        assertEquals("||shared.example^\n",File(dir,"third.txt").readText())
        assertEquals("||shared.example^\n",File(dir,"fourth.txt").readText())
        cache.refresh(24,now+1)
        assertEquals(listOf("missing","shared"),requests)
        unavailable=false
        requests.clear()
        cache.refresh(24,now+900_000)
        assertEquals(listOf("missing","shared"),requests)
        assertEquals("||missing.example^\n||shared.example^\n",first.readText())
        assertEquals("||missing.example^\n",second.readText())
        assertFalse(File(dir,".update").exists())
    }

    @Test fun malformedSharedSourceIsValidatedOnceAndIndependentGroupsRemainUsable() {
        val dir=folder.root
        val requests=mutableListOf<String>()
        val groups=linkedMapOf("first.txt" to listOf("bad"),"second.txt" to listOf("bad"),
            "third.txt" to listOf("good"),"fourth.txt" to listOf("good"))
        val cache=BrowserFilters.Cache(dir,groups,{url,file ->
            requests.add(url)
            file.writeText(if(url=="bad") "<html>temporary error" else "||good.example^")
        }) { true }
        cache.refresh(24,now)
        assertEquals(listOf("bad","good"),requests)
        assertFalse(File(dir,"first.txt").exists())
        assertFalse(File(dir,"second.txt").exists())
        assertEquals("||good.example^\n",File(dir,"third.txt").readText())
        assertEquals("||good.example^\n",File(dir,"fourth.txt").readText())
    }

    @Test fun malformedDownloadsAndEngineRejectionNeverOverwriteTheWorkingCopy() {
        val dir = folder.root
        val keep = File(dir, "one.txt").apply { writeText("||old.example^"); setLastModified(now) }
        val payloads = listOf("<html>502.example", "! comments only", "||bad\u0000.example^", "||x^", "||rejected.example^")
            .map { it.toByteArray() } + listOf(byteArrayOf(0x80.toByte(), 46))
        var rejected = 0
        for (payload in payloads) {
            val cache = BrowserFilters.Cache(dir, mapOf("one.txt" to listOf("one")), { _, file ->
                file.writeBytes(payload)
            }) { files ->
                if (files.single() == keep) true else { rejected++; false }
            }
            cache.refresh(24, now + 24 * hour)
            assertEquals("||old.example^", keep.readText())
            assertFalse(File(dir, ".update").exists())
        }
        assertEquals(1, rejected)
    }

    @Test fun commentOnlySourceIsAllowedWithinAnActiveComponent() {
        val cache = BrowserFilters.Cache(folder.root, mapOf("merged.txt" to listOf("desktop", "shared")), { url, file ->
            file.writeText(if (url == "desktop") "! Brave desktop filters" else "||shared.example^")
        }) { true }
        cache.refresh(24, now)
        assertEquals("! Brave desktop filters\n||shared.example^\n", File(folder.root, "merged.txt").readText())
    }

    @Test fun bodyLengthIsVerifiedEvenWhenServerOmitsTheHeader() {
        val out = folder.newFile()
        assertThrows(IllegalArgumentException::class.java) {
            BrowserFilters.copyBounded("short".byteInputStream(), out, 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BrowserFilters.copyBounded(ByteArray(8 * 1024 * 1024 + 1).inputStream(), out, -1)
        }
    }
}
