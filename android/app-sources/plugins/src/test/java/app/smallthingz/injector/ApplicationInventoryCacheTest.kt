package app.smallthingz.injector

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ApplicationInventoryCacheTest {
    private fun withCache(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("inventory-test").toFile()
        try { block(File(dir, "inventory.json")) } finally { dir.deleteRecursively() }
    }
    @Test fun unchangedAppsNeverRescanAcrossRestartsIncludingIncompleteAndNegativeResults() = withCache { file ->
        var scans = 0
        val cache = ApplicationInventoryCache(file)
        val evidence = listOf(SensorEvidence.CODE, SensorEvidence.NONE, SensorEvidence.UNKNOWN)
        repeat(300) { index ->
            cache.resolve("app.$index", "revision1", "App $index", false, false) {
                scans++; evidence[index % evidence.size]
            }
        }
        cache.save()
        val restored = ApplicationInventoryCache(file)
        repeat(300) { index ->
            val value = restored.resolve("app.$index", "revision1", "App $index", false, false) {
                fail("Unchanged APK reopened"); SensorEvidence.UNKNOWN
            }
            assertEquals(evidence[index % evidence.size], value.evidence)
        }
        assertEquals(300, scans)
    }
    @Test fun versionUidSplitOrScannerRevisionChangeInvalidatesOnlyThatApp() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("app.a", "v1", "A", false, false) { SensorEvidence.UNKNOWN }
        cache.resolve("app.b", "v1", "B", false, false) { SensorEvidence.CODE }
        cache.save()
        val restored = ApplicationInventoryCache(file)
        var scans = 0
        assertEquals(SensorEvidence.NONE, restored.resolve("app.a", "v2", "A", false, false) {
            scans++; SensorEvidence.NONE
        }.evidence)
        restored.resolve("app.b", "v1", "B", false, false) { fail("Unchanged neighbor"); SensorEvidence.NONE }
        assertEquals(1, scans)
    }
    @Test fun declaredAndObservedAppsDoNotOpenApks() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        assertEquals(SensorEvidence.DECLARED, cache.resolve("a", "v1", "A", true, false) {
            fail("Declared APK scanned"); SensorEvidence.UNKNOWN
        }.evidence)
        assertTrue(cache.resolve("b", "v1", "B", false, true) {
            fail("Observed APK scanned"); SensorEvidence.UNKNOWN
        }.observed)
        cache.save()
        assertTrue(ApplicationInventoryCache(file).resolve("b", "v1", "B", false, false) {
            fail("Historical observation rescanned"); SensorEvidence.UNKNOWN
        }.observed)
    }
    @Test fun observationCanPromoteNegativeCacheWithoutDiscardingEvidence() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("a", "v1", "A", false, false) { SensorEvidence.NONE }
        val entry = cache.resolve("a", "v1", "A", false, true) { error("scan") }
        assertTrue(entry.observed)
        assertEquals(SensorEvidence.NONE, entry.evidence)
        assertFalse(cache.resolve("a", "v2", "A", false, false) { SensorEvidence.NONE }.observed)
    }
    @Test fun removalPrunesOnlyMissingPackages() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        listOf("a", "b").forEach { cache.resolve(it, "v1", it, false, false) { SensorEvidence.CODE } }
        cache.retain(setOf("b")); cache.save()
        val restored = ApplicationInventoryCache(file)
        assertNull(restored.get("a", "v1")); assertNotNull(restored.get("b", "v1"))
    }
    @Test fun corruptAndUnsupportedCachesRegenerate() = withCache { file ->
        for (data in listOf("broken", """{"schema":999,"apps":{}}""")) {
            file.writeText(data)
            val cache = ApplicationInventoryCache(file)
            var scanned = false
            cache.resolve("a", "v1", "A", false, false) { scanned = true; SensorEvidence.CODE }
            assertTrue(scanned)
            cache.save()
            assertEquals(SensorEvidence.CODE, ApplicationInventoryCache(file).get("a", "v1")!!.evidence)
        }
    }
    @Test fun interruptedWriteCannotReplaceLastCompleteSnapshot() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("a", "v1", "A", false, false) { SensorEvidence.CODE }; cache.save()
        File(file.parentFile, file.name + ".pending").writeText("partial")
        assertEquals(SensorEvidence.CODE, ApplicationInventoryCache(file).get("a", "v1")!!.evidence)
    }
    @Test fun eachCompletedResultSurvivesBeforeInventoryFinishes() = withCache { file ->
        val cache = ApplicationInventoryCache(file)
        cache.resolve("a", "v1", "A", false, false) { SensorEvidence.UNKNOWN }; cache.save()
        // Next APK is still being scanned when the process dies.
        val restored = ApplicationInventoryCache(file)
        assertEquals(SensorEvidence.UNKNOWN, restored.get("a", "v1")!!.evidence)
        assertNull(restored.get("b", "v1"))
    }
}
