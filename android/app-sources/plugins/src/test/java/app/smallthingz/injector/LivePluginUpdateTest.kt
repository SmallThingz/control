package app.smallthingz.injector

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LivePluginUpdateTest {
    private val project = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .first { File(it, "gradlew").isFile }
    @get:Rule val temp = TemporaryFolder(File(project, ".tmp").apply { mkdirs() })

    private val id = "fixture"
    private val legacy = """{"id":"fixture","name":"Fixture","version":"1","description":"fixture","backend":"root",
        "runtime":"shell","hooks":{"enable":"hook","disable":"hook"}}"""

    private fun zip(raw: String): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { stream ->
            for ((name, content) in mapOf("plugin.json" to raw, "hook" to "exit 0")) {
                stream.putNextEntry(ZipEntry(name))
                stream.write(content.toByteArray())
                stream.closeEntry()
            }
        }
    }.toByteArray()

    private fun pin(bytes: ByteArray, version: Char) = GithubReleasePin("https://github.com/example/plugins",
        version.toString().repeat(40), "release-$version", "fixture.zip", catalogDigest(bytes), "fixture/plugin.json")

    private inner class Fixture(scheduled: Boolean = false) {
        val root = temp.newFolder()
        val store = PluginStore(root)
        val old: InstalledPlugin
        val next: InstalledPlugin
        val update: LivePluginUpdate
        val saved: File

        init {
            val original = zip(legacy)
            val first = pin(original, 'a')
            store.installChecked(original.inputStream(), false, PluginManifest.parse(legacy), null, null, first)
            store.setEnabled(id, true)
            old = requireNotNull(store.get(id))
            saved = File(old.stateDirectory, "override").apply { writeText("old applied state") }
            val descriptor = JSONObject(legacy).put("version", "2").apply {
                getJSONObject("hooks").put("configure", "hook")
                if (scheduled) {
                    getJSONObject("hooks").put("run", "hook")
                    put("triggers", JSONObject().put("boot", true).put("intervalMinutes", 15))
                }
                put("liveUpdate", JSONObject().put("fromSha256", first.sha256).put("inspect", "hook"))
            }.toString()
            val candidate = zip(descriptor)
            val second = pin(candidate, 'b')
            next = store.installChecked(candidate.inputStream(), true, PluginManifest.parse(descriptor),
                old.installationId, null, second, liveHandoff = { staged, retain -> retain(); staged })
            update = LivePluginUpdate(UUID.randomUUID().toString(), id, old.installationId, next.installationId,
                old.stateDirectory.name, old.approvalId, first, second)
        }

        fun settle(reply: String, exit: Int = 0, schedule: (InstalledPlugin) -> Unit = {}): InstalledPlugin =
            resolveLiveUpdate(PluginStore(root), update, schedule) { candidate ->
                assertEquals(next, candidate)
                PluginOutput(exit, reply.toByteArray())
            }

        fun checkPrevious() {
            assertEquals(old, store.get(id))
            assertEquals("old applied state", saved.readText())
        }
    }

    @Test fun stoppedRefreshCannotStartANewConfigureButCanInspectAnEarlierDispatch() {
        val f = Fixture(scheduled = true)
        requireLiveConfigureIntent(f.old)
        f.store.suppressRefresh(f.old)
        val reopened = requireNotNull(PluginStore(f.root).get(id))
        assertTrue(reopened.enabled)
        assertFalse(reopened.requestedOn)
        assertThrows(IllegalStateException::class.java) { requireLiveConfigureIntent(reopened) }
        val inspected = resolveLiveUpdate(f.store, f.update, { fail("Previous state must not schedule refresh") }) {
            PluginOutput(0, "PREVIOUS ${f.update.token}\n".toByteArray())
        }
        assertEquals(reopened, inspected)
        assertEquals(reopened, f.store.get(id))
    }

    @Test fun verifiedRejectionKeepsPreviousPointerApprovalAndAppliedState() {
        val f = Fixture()
        assertEquals(f.old, f.settle("PREVIOUS ${f.update.token}\n"))
        f.checkPrevious()
    }

    @Test fun interruptedDispatchRequiresExactInspectionBeforePublishingLocally() {
        val f = Fixture()
        for ((reply, code) in listOf("PREVIOUS another\n" to 0, "APPLIED ${f.update.token}\n" to 1, "partial" to 0)) {
            assertThrows(IllegalStateException::class.java) { f.settle(reply, code) }
            f.checkPrevious()
        }
        assertEquals(f.next, f.settle("APPLIED ${f.update.token}\n"))
        // Crash after pointer publication but before receipt commit.
        assertEquals(f.next, f.settle("APPLIED ${f.update.token}\n"))
        assertEquals(f.next, f.store.get(id))
        assertEquals(f.old.approvalId, f.next.approvalId)
        assertEquals(f.old.stateDirectory, f.next.stateDirectory)
        assertEquals("old applied state", f.saved.readText())
    }

    @Test fun pointerWriteFailureRetainsBothObjectsForReadOnlyReconciliation() {
        val f = Fixture(scheduled = true)
        val proof = "APPLIED ${f.update.token}\n"
        val fault = IOException("Could not publish the installation pointer")
        val failure = assertThrows(IOException::class.java) {
            resolveLiveUpdate(f.store, f.update, ensureInterval = { fail("Scheduled before publication") },
                publish = { update -> assertEquals(f.update, update); throw fault }) { candidate ->
                assertEquals(f.next, candidate)
                PluginOutput(0, proof.toByteArray())
            }
        }
        assertSame(fault, failure)
        f.checkPrevious()
        assertTrue(f.old.directory.isDirectory)
        assertTrue(f.next.directory.isDirectory)

        // Reopen the store and finish the handoff using the production pointer writer.
        assertEquals(f.next, f.settle(proof))
        assertEquals(f.next, PluginStore(f.root).get(id))
        assertEquals("old applied state", f.saved.readText())
    }

    @Test fun lateConfigureCannotEnterAfterPermitRemovalAndActiveWriterExcludesInspection() {
        val f = Fixture()
        val staged = temp.newFolder("stage")
        File(staged, "plugin.json").writeText("{}")
        File(staged, "hook").writeText("echo entered")
        val permit = temp.newFile("permit")
        fun run(inspect: Boolean): PluginOutput {
            val script = PluginProcess.liveUpdateScript(f.next, f.update.token, inspect, permit)
                .replace("/data/local/injector-${f.update.state}/${f.update.after}", staged.absolutePath)
                .replace("/system/bin/sh", "/bin/sh").replace("$(id -u)", "0")
            return PluginProcess.finish(ProcessBuilder("/bin/sh", "-c", script))
        }
        assertEquals("entered\n", run(false).text)
        val holder = ProcessBuilder("/bin/sh", "-c", "exec 8<plugin.json; flock -x 8; echo locked; read done")
            .directory(staged).start()
        try {
            assertEquals("locked", holder.inputStream.bufferedReader().readLine())
            check(permit.delete())
            assertNotEquals(0, run(true).code)
        } finally {
            holder.outputStream.close()
            holder.waitFor()
        }
        assertNotEquals(0, run(false).code)
        assertEquals("entered\n", run(true).text)
    }

    @Test fun intervalRegistrationFollowsVerifiedPublicationAndCanRecoverLocally() {
        val f = Fixture(scheduled = true)
        var attempts = 0
        val schedule: (InstalledPlugin) -> Unit = { published ->
            assertEquals(f.next, f.store.get(id))
            assertEquals(f.next.installationId, published.installationId)
            if (++attempts == 1) error("Scheduler unavailable")
        }
        f.settle("PREVIOUS ${f.update.token}\n", schedule = schedule)
        assertEquals(0, attempts)
        assertThrows(IllegalStateException::class.java) { f.settle("APPLIED ${f.update.token}\n", schedule = schedule) }
        val recovered = resolveLiveUpdate(PluginStore(f.root), f.update, schedule) {
            throw AssertionError("Already-published pointer requested another controller action")
        }
        assertEquals(f.next, recovered)
        assertEquals(2, attempts)
    }

    @Test fun staleGenerationOrPinCannotEvenInspectAfterSuccessorPublication() {
        val f = Fixture()
        assertEquals(f.next, f.settle("APPLIED ${f.update.token}\n"))
        fun rejected(update: LivePluginUpdate) {
            assertThrows(IllegalStateException::class.java) {
                resolveLiveUpdate(f.store, update, {}) { throw AssertionError("Unexpected inspection of a different generation") }
            }
        }
        rejected(f.update.copy(after = UUID.randomUUID().toString()))
        rejected(f.update.copy(newPin = f.update.newPin.copy(tag = "changed")))
        assertEquals(f.next, f.store.get(id))
    }

    @Test fun reviewedSameVersionRepairReplacesOnlyCodeAndLeavesStoppedControllerEvidenceIntact() {
        val f = Fixture(scheduled = true)
        val old = f.settle("APPLIED ${f.update.token}\n")
        val oldPin = requireNotNull(old.sourcePin)
        val raw = JSONObject(File(old.directory, "plugin.json").readText()).apply {
            getJSONObject("liveUpdate").put("fromSha256", oldPin.sha256)
        }.toString()
        val bytes = zip(raw)
        val pin = pin(bytes, 'c')
        val failed = RepairDisable("452", old.installationId, 103)
        val journal = File(old.stateDirectory, "pending").apply { writeText("interrupted disable") }
        val next = f.store.installChecked(bytes.inputStream(), true, PluginManifest.parse(raw), old.installationId,
            null, pin, liveHandoff = { candidate, retain ->
                f.store.claimRun(id).use {
                    val token = UUID.randomUUID().toString()
                    val update = LivePluginUpdate(token, id, old.installationId, candidate.installationId,
                        old.stateDirectory.name, old.approvalId, oldPin, pin)
                    fun proof(line: String, code: Int = 0) = PluginOutput(code, line.toByteArray())
                    val accepted = proof("REPAIRABLE $token\n")
                    fun rejected(reply: PluginOutput, request: LivePluginUpdate = update) {
                        assertThrows(IllegalStateException::class.java) {
                            f.store.publishRepairPackage(request, reply, failed) { fail("Unexpected proof acceptance") }
                        }
                        assertEquals(old.installationId, f.store.get(id)?.installationId)
                    }
                    rejected(accepted) // Refresh is still requested.
                    f.store.suppressRefresh(old)
                    rejected(proof("PREVIOUS $token\n"))
                    rejected(proof("APPLIED $token\n"))
                    rejected(proof("REPAIRABLE other\n"))
                    rejected(proof("REPAIRABLE $token\n", 137))
                    rejected(proof("REPAIRABLE $token\nextra"))
                    rejected(accepted, update.copy(oldPin = pin))
                    assertThrows(IOException::class.java) {
                        f.store.publishRepairPackage(update, accepted, failed) { throw IOException("Cannot record inspection") }
                    }
                    assertEquals(old.installationId, f.store.get(id)?.installationId)
                    f.store.publishRepairPackage(update, accepted, failed) {
                        assertEquals(old.installationId, f.store.get(id)?.installationId)
                    }.also { retain() }
                }
            })
        val active = requireNotNull(PluginStore(f.root).get(id))
        assertEquals(next, active)
        assertEquals(old.manifest.version, active.manifest.version)
        assertNotEquals(old.installationId, active.installationId)
        assertEquals(pin, active.sourcePin)
        assertEquals(old.approvalId, active.approvalId)
        assertTrue(active.enabled)
        assertFalse(active.requestedOn)
        assertTrue(old.directory.isDirectory)
        assertEquals("interrupted disable", journal.readText())
        assertTrue(f.store.bootCandidates().isEmpty())
        assertEquals(failed, PluginStore(f.root).repairOrigin(active, 103))
        assertNull(f.store.repairOrigin(active, 104))
        assertNull(f.store.repairOrigin(old, 103))

        // Review a second repair package while the exact original failed Disable is still unresolved.
        val laterRaw = JSONObject(raw).apply { getJSONObject("liveUpdate").put("fromSha256", pin.sha256) }.toString()
        val laterBytes = zip(laterRaw)
        val laterPin = this.pin(laterBytes, 'd')
        val later = f.store.installChecked(laterBytes.inputStream(), true, PluginManifest.parse(laterRaw),
            active.installationId, null, laterPin, liveHandoff = { staged, retain ->
                f.store.claimRun(id).use {
                    val update = LivePluginUpdate(UUID.randomUUID().toString(), id, active.installationId,
                        staged.installationId, active.stateDirectory.name, active.approvalId, pin, laterPin)
                    val proof = PluginOutput(0, "REPAIRABLE ${update.token}\n".toByteArray())
                    assertThrows(IllegalStateException::class.java) {
                        f.store.publishRepairPackage(update, proof, failed.copy(key = "unrelated")) { fail() }
                    }
                    f.store.publishRepairPackage(update, proof, failed) {}.also { retain() }
                }
            })
        assertEquals(failed, PluginStore(f.root).repairOrigin(later, 103))
        assertFalse(later.requestedOn)
        assertEquals("interrupted disable", journal.readText())
    }

    @Test fun secondScheduledHandoffCanBeReviewedAndPublishesOnTheSameStateAndGrant() {
        val f = Fixture(scheduled = true)
        val predecessor = f.settle("APPLIED ${f.update.token}\n")
        val oldPin = requireNotNull(predecessor.sourcePin)
        val raw = JSONObject(File(predecessor.directory, "plugin.json").readText()).apply {
            put("version", "3")
            getJSONObject("liveUpdate").put("fromSha256", oldPin.sha256)
        }.toString()
        val reviewed = PluginManifest.parse(raw)
        val state = PluginDetailState(installed = predecessor, replacement = reviewed)
        assertTrue(state.canReviewReplacement)
        assertFalse(state.copy(replacement = reviewed.copy(liveUpdate = null)).canReviewReplacement)
        assertThrows(IllegalStateException::class.java) { checkEnabledPresentationTarget(predecessor) }

        val bytes = zip(raw)
        val source = pin(bytes, 'c')
        val scheduled = mutableListOf<String>()
        val third = f.store.installChecked(bytes.inputStream(), true, reviewed, predecessor.installationId, null, source,
            liveHandoff = { staged, retain ->
                f.store.claimRun(id).use {
                    requireLiveUpdate(predecessor, staged)
                    val update = LivePluginUpdate(UUID.randomUUID().toString(), id, predecessor.installationId,
                        staged.installationId, predecessor.stateDirectory.name, predecessor.approvalId, oldPin, source)
                    retain()
                    resolveLiveUpdate(f.store, update, { installed ->
                        assertEquals(installed, f.store.get(id))
                        scheduled.add(installed.installationId)
                    }) { PluginOutput(0, "APPLIED ${update.token}\n".toByteArray()) }
                }
            })
        assertEquals(third, PluginStore(f.root).get(id))
        assertEquals(listOf(third.installationId), scheduled)
        assertEquals(source, third.sourcePin)
        assertTrue(third.enabled)
        assertEquals(f.old.approvalId, third.approvalId)
        assertEquals(f.old.stateDirectory, third.stateDirectory)
        assertEquals("old applied state", f.saved.readText())
    }

    @Test fun scheduledPredecessorRejectsScheduleAndHookChangesDespiteExplicitReview() {
        val f = Fixture(scheduled = true)
        val predecessor = f.settle("APPLIED ${f.update.token}\n")
        val oldPin = requireNotNull(predecessor.sourcePin)
        val old = predecessor.manifest
        val update = requireNotNull(old.liveUpdate).copy(fromSha256 = oldPin.sha256)
        val sameContract = old.copy(version = "3", liveUpdate = update)
        val candidate = predecessor.copy(manifest = sameContract, directory = temp.newFolder(),
            sourcePin = oldPin.copy(commit = "c".repeat(40), sha256 = "f".repeat(64)))
        requireLiveUpdate(predecessor, candidate)
        for (changed in listOf(
            sameContract.copy(triggers = old.triggers.copy(intervalMinutes = 30)),
            sameContract.copy(triggers = old.triggers.copy(boot = false)),
            sameContract.copy(triggers = PluginTriggers(false, null, false)),
            sameContract.copy(hooks = old.hooks.copy(run = "refresh")),
            sameContract.copy(hooks = old.hooks.copy(configure = "configure")),
            sameContract.copy(liveUpdate = update.copy(inspect = "inspect")),
        )) {
            assertTrue(PluginDetailState(installed = predecessor, replacement = changed).canReviewReplacement)
            assertThrows(IllegalStateException::class.java) { requireLiveUpdate(predecessor, candidate.copy(manifest = changed)) }
        }
        assertEquals(predecessor, f.store.get(id))
    }

    @Test fun reviewAllowsExistingJobTypesOnlyWithAnExplicitRefreshHook() {
        val f = Fixture()
        val scheduled = f.next.manifest.copy(hooks = f.next.manifest.hooks.copy(run = "hook"),
            triggers = PluginTriggers(true, 15, false))
        requireLiveUpdate(f.old, f.next.copy(manifest = scheduled))
        for (manifest in listOf(scheduled.copy(triggers = PluginTriggers(true, 15, true)), f.next.manifest.copy(triggers = PluginTriggers(true, 15, false)),
            f.next.manifest.copy(hooks = f.next.manifest.hooks.copy(run = "hook")),
            f.next.manifest.copy(backend = "app"))) {
            assertThrows(IllegalStateException::class.java) { requireLiveUpdate(f.old, f.next.copy(manifest = manifest)) }
        }
        f.checkPrevious()
    }
}
