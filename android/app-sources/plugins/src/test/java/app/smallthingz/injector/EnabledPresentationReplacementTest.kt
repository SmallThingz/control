package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EnabledPresentationReplacementTest {
    @get:Rule val temp = TemporaryFolder()

    private val id = "test.presentation"
    private val original = """
        {"id":"$id","name":"Before","version":"0.1","description":"Fixture",
         "backend":"root","runtime":"shell","hooks":{"enable":"hook.sh","disable":"hook.sh","configure":"hook.sh"},
         "ui":{"inputs":[{"id":"activities","label":"Apps","type":"text","default":""}]}}
    """.trimIndent()
    private val updated = original.replace("Before", "After").replace("\"text\"", "\"activities\"")
        .replace("\"hooks\":", "\"quickSettings\":{\"icon\":\"windows\",\"behavior\":\"toggle\"},\"hooks\":")
    private val saved = """{"activities":"example.app/.MainActivity","opaque":"keep"}"""
    private val scheduled = original
        .replace("\"configure\":\"hook.sh\"", "\"configure\":\"hook.sh\",\"run\":\"hook.sh\"")
        .replace("\"ui\":", "\"triggers\":{\"boot\":true,\"intervalMinutes\":15}," +
            "\"liveUpdate\":{\"fromSha256\":\"${"a".repeat(64)}\",\"inspect\":\"hook.sh\"},\"ui\":")
    private val packageChanges = scheduled.replace("\"intervalMinutes\":15", "\"intervalMinutes\":15,\"packageChanges\":true")

    private fun archive(manifest: String, hook: String = "exit 0\n"): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            for ((name, content) in listOf("plugin.json" to manifest, "hook.sh" to hook, "asset" to "keep")) {
                zip.putNextEntry(ZipEntry(name).apply { time = 0L })
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun pin(archive: ByteArray, commit: Char = 'a') = GithubReleasePin(
        "https://github.com/example/plugins", commit.toString().repeat(40), "review-$commit",
        "fixture.zip", catalogDigest(archive), "fixture/plugin.json",
    )

    private inner class Fixture(raw: String = original, pinned: Boolean = false) {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val inputs: File
        val marker: File
        val pointer = File(root, "installed/$id")
        val current: InstalledPlugin

        init {
            val bytes = archive(raw)
            val initial = store.installChecked(bytes.inputStream(), false, PluginManifest.parse(raw), null, null,
                if (pinned) pin(bytes) else null)
            inputs = File(initial.stateDirectory, ".injector-inputs.json").apply { writeText(saved) }
            File(initial.stateDirectory, "opaque-state").writeBytes(byteArrayOf(42, 0, -1))
            store.setEnabled(id, true)
            marker = File(root, "installed/.${initial.stateDirectory.name}.enabled")
            current = requireNotNull(store.get(id))
        }

        val publish: ((() -> InstalledPlugin) -> InstalledPlugin) = { action ->
            store.claimRun(id).use { action() }
        }

        fun replace(raw: String = updated, bytes: ByteArray = archive(raw), source: GithubReleasePin? = pin(bytes, 'b'),
            publication: ((() -> InstalledPlugin) -> InstalledPlugin)? = publish,
            packageChangesOnly: Boolean = false,
        ): InstalledPlugin = store.installChecked(bytes.inputStream(), true, PluginManifest.parse(raw),
            current.installationId, publication, source, presentationOnly = true, packageChangesOnly = packageChangesOnly)
    }

    @Test fun enabledUpdatePersistsNewPointerAndKeepsStateMarkerAndApproval() {
        val fixture = Fixture()
        val before = fixture.current
        val markerTime = FileTime.fromMillis(1_700_000_000_000L)
        Files.setLastModifiedTime(fixture.marker.toPath(), markerTime)
        val next = fixture.replace()
        val readback = requireNotNull(PluginStore(fixture.root).get(id))

        assertNull(before.sourcePin)
        assertEquals(next, readback)
        assertNotEquals(before.installationId, readback.installationId)
        assertEquals("After", readback.manifest.name)
        assertEquals(PluginInputType.ACTIVITIES, readback.manifest.ui!!.inputs.single().type)
        assertNotNull(readback.manifest.quickSettings)
        assertEquals(pin(archive(updated), 'b'), readback.sourcePin)
        assertEquals(before.stateDirectory, readback.stateDirectory)
        assertEquals(saved, fixture.inputs.readText())
        assertArrayEquals(byteArrayOf(42, 0, -1), File(readback.stateDirectory, "opaque-state").readBytes())
        assertTrue(readback.enabled)
        assertEquals(markerTime, Files.getLastModifiedTime(fixture.marker.toPath()))
        assertTrue(readback.approvedBy(before.approvalId))
        assertFalse(readback.approvedBy(readback.installationId))
        assertFalse(readback.approvedBy(null))
        assertEquals("exit 0\n", File(readback.directory, "hook.sh").readText())
        assertFalse(before.directory.exists())
    }

    @Test fun changedPayloadOrManifestLeavesEnabledInstallationIntact() {
        val fixture = Fixture()
        val pointerBefore = fixture.pointer.readBytes()
        val changedHook = archive(updated, "exit 1\n")
        assertThrows(IllegalArgumentException::class.java) { fixture.replace(bytes = changedHook) }
        assertThrows(IllegalArgumentException::class.java) {
            fixture.replace(raw = updated.replace("\"version\":\"0.1\"", "\"version\":\"0.2\""))
        }
        assertArrayEquals(pointerBefore, fixture.pointer.readBytes())
        assertEquals(fixture.current, fixture.store.get(id))
        assertEquals(saved, fixture.inputs.readText())
        assertTrue(fixture.marker.exists())
        assertEquals(listOf(fixture.current.installationId), File(fixture.root, "objects").list()?.toList())
    }

    @Test fun manifestPrecheckCanPermitReviewWithoutAuthorizingChangedPayload() {
        val fixture = Fixture(pinned = true)
        val manifest = PluginManifest.parse(updated)
        val source = pin(archive(updated), 'b')
        checkReplacementPublisher(fixture.current, source)
        assertEquals(mapOf("activities" to "example.app/.MainActivity"),
            requirePresentationOnlyManifest(fixture.current, manifest, updated))

        val changedContract = updated.replace("\"hooks\":", "\"newContractField\":true,\"hooks\":")
        assertEquals(manifest, PluginManifest.parse(changedContract))
        assertThrows(IllegalArgumentException::class.java) {
            requirePresentationOnlyManifest(fixture.current, manifest, changedContract)
        }
        assertThrows(IllegalArgumentException::class.java) {
            fixture.replace(bytes = archive(updated, "exit 1\n"))
        }
        assertEquals(fixture.current, fixture.store.get(id))
    }

    @Test fun disabledOnlyAndUnverifiedPathsCannotReplaceAnEnabledInstallation() {
        val fixture = Fixture()
        val bytes = archive(updated)
        assertThrows(IllegalStateException::class.java) { fixture.store.install(bytes.inputStream(), replace = true) }
        assertThrows(IllegalStateException::class.java) {
            fixture.store.installChecked(bytes.inputStream(), true, PluginManifest.parse(updated),
                fixture.current.installationId, fixture.publish, pin(bytes))
        }
        assertThrows(IllegalArgumentException::class.java) { fixture.replace(source = null) }
        assertThrows(IllegalArgumentException::class.java) { fixture.replace(publication = null) }
        assertEquals(fixture.current, fixture.store.get(id))
    }

    @Test fun enabledUpdateCannotChangeAnExistingVerifiedPublisherOrManifestPath() {
        val fixture = Fixture(pinned = true)
        val source = pin(archive(updated), 'b')
        for (other in listOf(source.copy(repository = "https://github.com/other/plugins"),
            source.copy(manifestPath = "other/plugin.json"))) {
            assertThrows(IllegalArgumentException::class.java) { fixture.replace(source = other) }
        }
        assertEquals(fixture.current, fixture.store.get(id))
        val next = fixture.replace(source = source)
        assertEquals(source, next.sourcePin)
        assertThrows(IllegalStateException::class.java) { fixture.replace() }
        assertEquals(next, fixture.store.get(id))
    }

    @Test fun activeClaimBlocksPublication() {
        val fixture = Fixture()
        fixture.store.claimRun(id).use {
            assertThrows(IllegalStateException::class.java) { fixture.replace() }
        }
        assertEquals(fixture.current, fixture.store.get(id))
        assertEquals(listOf(fixture.current.installationId), File(fixture.root, "objects").list()?.toList())
    }

    @Test fun enabledModeDoesNotReenableAfterAForegroundStateChangeOrRetargetScheduledJobs() {
        val fixture = Fixture()
        assertThrows(IllegalStateException::class.java) {
            fixture.replace(publication = { publish ->
                fixture.store.claimRun(id).use {
                    fixture.store.setEnabled(id, false)
                    publish()
                }
            })
        }
        assertEquals(fixture.current.copy(enabled = false), fixture.store.get(id))
        assertFalse(fixture.marker.exists())

        fun interval(raw: String) = raw.replace("\"ui\":", "\"triggers\":{\"intervalMinutes\":15},\"ui\":")
        val automatic = Fixture(raw = interval(original))
        assertThrows(IllegalStateException::class.java) { automatic.replace(raw = interval(original).replace("Before", "After")) }
        assertEquals(automatic.current, automatic.store.get(id))
    }

    @Test fun packageChangeBitTakesMetadataRouteAheadOfIdenticalLiveUpdateAndFencesOldJobs() {
        for ((beforeRaw, afterRaw) in listOf(scheduled to packageChanges, packageChanges to scheduled)) {
            val fixture = Fixture(raw = beforeRaw, pinned = true)
            val before = fixture.current
            val after = PluginManifest.parse(afterRaw)
            assertNotNull(before.manifest.liveUpdate)
            assertEquals(before.manifest.liveUpdate, after.liveUpdate)
            assertEquals(EnabledCatalogReplacement.LIVE, enabledCatalogReplacement(before.manifest, before.manifest))
            assertEquals(EnabledCatalogReplacement.PACKAGE_CHANGES, enabledCatalogReplacement(before.manifest, after))
            assertThrows(IllegalStateException::class.java) { fixture.replace(raw = afterRaw) }

            val next = fixture.replace(raw = afterRaw, packageChangesOnly = true)
            assertEquals(after, next.manifest)
            assertNotEquals(before.installationId, next.installationId)
            assertEquals(before.stateDirectory, next.stateDirectory)
            assertEquals(saved, fixture.inputs.readText())
            assertTrue(next.requestedOn)
            assertTrue(next.approvedBy(before.approvalId))
            assertFalse(fixture.store.allowsRefresh(next, before.installationId))
            assertTrue(fixture.store.allowsRefresh(next, next.installationId))
        }
    }

    @Test fun packageChangeReplacementRejectsChangedPayloadTriggersUnknownFieldsAndLiveUpdate() {
        val fixture = Fixture(raw = scheduled, pinned = true)
        val pointer = fixture.pointer.readBytes()
        assertThrows(IllegalArgumentException::class.java) {
            fixture.replace(raw = packageChanges, bytes = archive(packageChanges, "exit 1\n"), packageChangesOnly = true)
        }
        val incompatible = listOf(
            packageChanges.replace("\"intervalMinutes\":15", "\"intervalMinutes\":30"),
            packageChanges.replace("\"boot\":true", "\"boot\":false"),
            packageChanges.replace("\"boot\":true", "\"boot\":true,\"unknown\":true"),
            packageChanges.replace("a".repeat(64), "c".repeat(64)),
            packageChanges.replace("Before", "After"),
        )
        for (raw in incompatible) {
            assertThrows(IllegalArgumentException::class.java) { fixture.replace(raw = raw, packageChangesOnly = true) }
        }
        assertArrayEquals(pointer, fixture.pointer.readBytes())
        assertEquals(fixture.current, fixture.store.get(id))
    }

    @Test fun packageChangeReplacementCannotPublishOverAStoppedController() {
        val fixture = Fixture(raw = scheduled, pinned = true)
        fixture.store.suppressRefresh(fixture.current)
        val pointer = fixture.pointer.readBytes()
        assertThrows(IllegalStateException::class.java) {
            fixture.replace(raw = packageChanges, packageChangesOnly = true)
        }
        assertArrayEquals(pointer, fixture.pointer.readBytes())
        assertEquals(fixture.current.copy(refreshSuppressed = true), fixture.store.get(id))
    }

    @Test fun queuedCatchUpCanClaimNewGenerationWhilePeriodicSchedulingIsBlocked() {
        val fixture = Fixture(raw = scheduled, pinned = true)
        val next = fixture.replace(raw = packageChanges, packageChangesOnly = true)
        val queued = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scheduler = Executors.newSingleThreadExecutor()
        try {
            scheduleMetadataRefresh(fixture.store, fixture.current, { fail("Stale catch-up") }, { fail("Stale interval") })
            val result = scheduler.submit {
                scheduleMetadataRefresh(fixture.store, next, catchUp = { current ->
                    schedulePackageRefreshes(listOf(current),
                        oneShot = { queued.countDown() },
                        periodic = { check(release.await(5, SECONDS)) },
                        failed = { throw it })
                }, interval = { fail("Opted-in generation must schedule catch-up") })
            }
            assertTrue(queued.await(5, SECONDS))
            fixture.store.claimRun(id).use {
                assertTrue(fixture.store.allowsRefresh(requireNotNull(fixture.store.get(id)), next.installationId))
            }
            release.countDown()
            result.get(5, SECONDS)
        } finally {
            release.countDown()
            scheduler.shutdownNow()
        }
    }

    @Test fun interruptionExposesEitherCompletePointerAndKeepsTheEnabledMarker() {
        val fixture = Fixture()
        for (afterPublication in listOf(false, true)) {
            assertThrows(IllegalStateException::class.java) {
                fixture.replace(publication = { publish ->
                    fixture.store.claimRun(id).use {
                        if (afterPublication) publish()
                        error("Simulated lost publication response")
                    }
                })
            }
            val readback = requireNotNull(PluginStore(fixture.root).get(id))
            assertEquals(afterPublication, readback.installationId != fixture.current.installationId)
            assertEquals(if (afterPublication) "After" else "Before", readback.manifest.name)
            assertTrue(readback.enabled)
            assertTrue(readback.approvedBy(fixture.current.approvalId))
            assertEquals(fixture.current.stateDirectory, readback.stateDirectory)
            assertEquals(saved, fixture.inputs.readText())
            assertEquals(listOf(readback.installationId), File(fixture.root, "objects").list()?.toList())
        }
    }
}
