package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginReplacementTest {
    @get:Rule val temp = TemporaryFolder()
    private fun manifest(version: String = "1", id: String = "test.replacement") =
        """{"id":"$id","name":"Replacement test","version":"$version","description":"Fixture","backend":"app","runtime":"shell","hooks":{"enable":"enable.sh","disable":"disable.sh"}}"""
    private fun archive(raw: String = manifest()): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in listOf("plugin.json" to raw, "enable.sh" to "exit 0", "disable.sh" to "exit 0")) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
    }.toByteArray()
    private fun receipt(event: String, status: String, revision: Long) =
        PluginReceipt("request/$revision", "test.replacement", event, status, "", revision)

    @Test fun onlyEquivalentVerifiedRootReplacementRetainsExistingApproval() {
        val store = PluginStore(temp.newFolder())
        fun install(version: String, previous: InstalledPlugin?): InstalledPlugin {
            val raw = manifest(version).replace("\"app\"", "\"root\"")
            val bytes = archive(raw)
            val pin = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "v$version",
                "fixture.zip", catalogDigest(bytes), "fixture/plugin.json")
            return store.installChecked(bytes.inputStream(), previous != null, PluginManifest.parse(raw),
                previous?.installationId, null, pin)
        }
        val old = install("1", null)
        val next = install("2", old)
        fun retained(candidate: InstalledPlugin) = sharesRootApproval(old, candidate)
        assertTrue(retained(next))
        assertFalse(isConfirmedCpuEnable(next.installationId, old.installationId, "enable", "success"))
        val pin = requireNotNull(next.sourcePin)
        assertFalse(retained(next.copy(sourcePin = null)))
        assertFalse(retained(next.copy(sourcePin = pin.copy(manifestPath = "other/plugin.json"))))
        assertFalse(retained(next.copy(sourcePin = pin.copy(repository = "https://github.com/other/plugins"))))
        val manifest = next.manifest
        assertFalse(retained(next.copy(manifest = manifest.copy(backend = "shizuku"))))
        assertFalse(retained(next.copy(manifest = manifest.copy(triggers = manifest.triggers.copy(boot = true)))))
        assertFalse(retained(next.copy(manifest = manifest.copy(hooks = manifest.hooks.copy(run = "run.sh")))))
    }

    @Test fun approvalAndSettingsSurviveLossOnEitherSideOfPublication() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val raw = manifest().replace("\"app\"", "\"root\"")
        val bytes = archive(raw)
        val pin = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "v1",
            "fixture.zip", catalogDigest(bytes), "fixture/plugin.json")
        val old = store.installChecked(bytes.inputStream(), false, PluginManifest.parse(raw), null, null, pin)
        val savedApproval = old.installationId
        File(old.stateDirectory, ".injector-inputs.json").writeText("""{"choice":"keep"}""")
        val binary = raw.replace("shell", "binary").replace("enable.sh", "disable.sh")
        val updated = archive(binary)
        for (afterPublication in listOf(false, true)) {
            assertThrows(IllegalStateException::class.java) {
                store.installChecked(updated.inputStream(), true, PluginManifest.parse(binary), old.installationId,
                    { publish ->
                        if (afterPublication) publish()
                        error("Process lost")
                    }, pin.copy(tag = "v2", sha256 = catalogDigest(updated)))
            }
            val installed = requireNotNull(PluginStore(root).get(old.manifest.id))
            assertEquals(afterPublication, installed.installationId != old.installationId)
            assertTrue(installed.approvedBy(savedApproval))
            assertFalse(installed.approvedBy(null))
            assertFalse(installed.approvedBy("unrelated"))
            assertEquals("""{"choice":"keep"}""", File(installed.stateDirectory, ".injector-inputs.json").readText())
            if (afterPublication) assertFalse(isConfirmedCpuEnable(installed.installationId, old.installationId, "enable", "success"))
        }
        val imported = store.install(updated.inputStream(), replace = true)
        assertFalse(imported.approvedBy(savedApproval))
    }

    @Test fun catalogPinFollowsThePublishedGenerationAndZipReplacementClearsIt() {
        val store = PluginStore(temp.newFolder())
        val raw = manifest()
        val old = store.install(archive(raw).inputStream())
        assertNull(store.get(old.manifest.id)?.sourcePin)
        val bytes = archive(raw)
        val pin = GithubReleasePin("https://github.com/example/plugins", "a".repeat(40), "pre-alpha",
            "replacement.zip", catalogDigest(bytes), "plugin.json")
        val next = store.installChecked(bytes.inputStream(), true, PluginManifest.parse(raw),
            old.installationId, null, pin)
        assertEquals(pin, store.get(next.manifest.id)?.sourcePin)
        assertThrows(IllegalStateException::class.java) {
            store.installChecked(bytes.inputStream(), true, PluginManifest.parse(raw),
                old.installationId, null, pin.copy(commit = "c".repeat(40)))
        }
        assertEquals(next, store.get(next.manifest.id))
        store.install(bytes.inputStream(), replace = true)
        assertNull(store.get(next.manifest.id)?.sourcePin)
    }

    @Test fun reviewedCatalogReplacementsEstablishPinsForLegacyDefaultPluginsAtSameVersion() {
        val root = temp.newFolder()
        val store = PluginStore(root)
        for (id in listOf("cpu-control", "battery-charge-limit", "caffeine")) {
            val raw = manifest("0.1", id)
            val bytes = archive(raw)
            val legacy = store.install(bytes.inputStream())
            val pointer = File(root, "installed/$id")
            assertEquals(listOf(legacy.installationId, legacy.stateDirectory.name), pointer.readLines())
            assertNull(store.get(id)?.sourcePin)
            val pin = GithubReleasePin("https://github.com/SmallThingz/injector-plugins", "a".repeat(40),
                "pre-alpha", "$id.zip", catalogDigest(bytes), "plugins/$id/plugin.json")
            verifyCatalogPackageHash(catalogDigest(bytes), pin)
            store.installChecked(bytes.inputStream(), true, PluginManifest.parse(raw), legacy.installationId, null, pin)
            val reviewed = requireNotNull(PluginStore(root).get(id))
            assertEquals(pin, reviewed.sourcePin)
            assertEquals(legacy.stateDirectory, reviewed.stateDirectory)
            val later = CatalogEntry(id, "", pin.copy(commit = "b".repeat(40)), CatalogIcon())
            val discovery = discoverCatalog(listOf(later), mapOf(id to requireNotNull(reviewed.sourcePin)),
                compare = { CatalogCommitRelation.AHEAD }) { id }
            assertEquals(later, discovery.updates[id])
        }
    }

    @Test fun replacementKeepsStateBytesAndIsDisabled() {
        val store = PluginStore(temp.newFolder())
        val old = store.install(archive().inputStream())
        val saved = byteArrayOf(0, 1, -1, 42)
        File(old.stateDirectory, "opaque-state").writeBytes(saved)
        val inputs = "{\"old_cpu_percent\":90,\"unknown_key\":\"keep\"}"
        File(old.stateDirectory, ".injector-inputs.json").writeText(inputs)
        val expected = PluginManifest.parse(manifest("2"))
        val next = store.installChecked(archive(manifest("2")).inputStream(), true, expected, old.installationId)
        assertNotEquals(old.installationId, next.installationId)
        assertEquals(expected, next.manifest)
        assertEquals(old.stateDirectory, next.stateDirectory)
        assertArrayEquals(saved, File(next.stateDirectory, "opaque-state").readBytes())
        assertEquals(inputs, File(next.stateDirectory, ".injector-inputs.json").readText())
        assertFalse(next.enabled)
        assertFalse(old.directory.exists())
    }

    @Test fun staleGenerationCannotOverwriteAnotherReplacement() {
        val store = PluginStore(temp.newFolder())
        val old = store.install(archive().inputStream())
        val newer = store.install(archive(manifest("2")).inputStream(), true)
        assertThrows(IllegalStateException::class.java) {
            store.installChecked(archive(manifest("3")).inputStream(), true,
                PluginManifest.parse(manifest("3")), old.installationId)
        }
        assertEquals(newer, store.get(old.manifest.id))
        assertTrue(newer.directory.isDirectory)
    }

    @Test fun reviewedManifestMismatchLeavesOldInstallation() {
        val store = PluginStore(temp.newFolder())
        val old = store.install(archive().inputStream())
        assertThrows(IllegalArgumentException::class.java) {
            store.installChecked(archive(manifest("3")).inputStream(), true,
                PluginManifest.parse(manifest("2")), old.installationId)
        }
        assertEquals(old, store.get(old.manifest.id))
        assertTrue(old.directory.isDirectory)
    }

    @Test fun publisherRunsOnlyAfterVerificationAndOwnsSingleClaim() {
        val store = PluginStore(temp.newFolder())
        val old = store.install(archive().inputStream())
        var calls = 0
        val publish: (() -> InstalledPlugin) -> InstalledPlugin = { action ->
            calls++
            store.claimRun(old.manifest.id).use { action() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.installChecked(archive(manifest("3")).inputStream(), true,
                PluginManifest.parse(manifest("2")), old.installationId, publish)
        }
        assertEquals(0, calls)
        val next = store.installChecked(archive(manifest("2")).inputStream(), true,
            PluginManifest.parse(manifest("2")), old.installationId, publish)
        assertEquals(1, calls)
        assertEquals(next, store.get(old.manifest.id))
    }

    @Test fun enablementRaceIsRecheckedAtPublication() {
        val store = PluginStore(temp.newFolder())
        val old = store.install(archive().inputStream())
        assertThrows(IllegalStateException::class.java) {
            store.installChecked(archive(manifest("2")).inputStream(), true,
                PluginManifest.parse(manifest("2")), old.installationId) { publish ->
                store.claimRun(old.manifest.id).use {
                    store.setEnabled(old.manifest.id, true)
                    publish()
                }
            }
        }
        assertEquals(old.installationId, store.get(old.manifest.id)?.installationId)
        assertTrue(old.directory.isDirectory)
    }

    @Test fun rejectedRuntimeGuardDoesNotPublishOrTouchState() {
        val store = PluginStore(temp.newFolder())
        val old = store.install(archive().inputStream())
        File(old.stateDirectory, "receipt").writeText("unconfirmed")
        assertThrows(IllegalStateException::class.java) {
            store.installChecked(archive(manifest("2")).inputStream(), true,
                PluginManifest.parse(manifest("2")), old.installationId) { error("Restoration is unconfirmed") }
        }
        assertEquals(old, store.get(old.manifest.id))
        assertEquals("unconfirmed", File(old.stateDirectory, "receipt").readText())
    }

    @Test fun unusedDisabledInstallationNeedsNoInventedRestore() {
        assertNull(replacementReceiptBlock(emptyList(), false))
    }
    @Test fun anyActiveReceiptBlocksEvenWhenNewerFailureExists() {
        for (status in listOf("running", "waiting")) assertNotNull(replacementReceiptBlock(listOf(
            receipt("enable", status, 1), receipt("enable", "fail", 2)), true))
    }
    @Test fun newerFailureCannotHideUnknownOutcome() {
        for (managed in listOf(false, true)) assertNotNull(replacementReceiptBlock(listOf(
            receipt("run", "unknown", 1), receipt("enable", "fail", 2)), managed))
    }
    @Test fun confirmedDisableResolvesEarlierUnknownButNotLaterOne() {
        assertNull(replacementReceiptBlock(listOf(receipt("run", "unknown", 1), receipt("disable", "success", 2)), false))
        assertNotNull(replacementReceiptBlock(listOf(receipt("disable", "success", 1), receipt("run", "unknown", 2)), true))
    }
    @Test fun legacySideEffectsNeedConfirmedDisable() {
        for (status in listOf("success", "fail")) assertNotNull(replacementReceiptBlock(listOf(receipt("run", status, 1)), false))
        assertNull(replacementReceiptBlock(listOf(receipt("run", "fail", 1), receipt("disable", "success", 2)), false))
    }
    @Test fun missingDisableHookCannotTurnAFlagChangeIntoRestorationProof() {
        assertNotNull(replacementReceiptBlock(listOf(receipt("enable", "success", 1),
            receipt("disable", "success", 2)), false, hasDisableHook = false))
        assertNull(replacementReceiptBlock(emptyList(), false, hasDisableHook = false))
        assertNull(replacementReceiptBlock(listOf(receipt("enable", "cancelled", 1),
            receipt("disable", "success", 2)), false, hasDisableHook = false))
    }
    @Test fun managedRestorationCanEndWithFailureWithoutLeavingSideEffects() {
        assertNull(replacementReceiptBlock(listOf(receipt("disable", "fail", 1)), true))
        assertNotNull(replacementReceiptBlock(listOf(receipt("disable", "unknown", 1)), true))
    }
}
