package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.TimeUnit

class BatteryRestorationInspectionTest {
    private val projectRoot = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .first { File(it, "gradlew").isFile }
    @get:Rule val folder = TemporaryFolder(File(projectRoot, ".tmp").apply { mkdirs() })

    private val generation = UUID.randomUUID().toString()
    private val stateId = UUID.randomUUID().toString()
    private val nonce = UUID.randomUUID().toString()
    private val boot = UUID.randomUUID().toString()
    private val launch = UUID.randomUUID().toString()
    private val firmware = "Redmi/amethyst_in/amethyst:16/BP2A.250605.031.A3/OS3.0.303.0.WOPINXM:user/release-keys"
    private val batteryPath = "sys/devices/platform/soc/soc:qcom,pmic_glink/soc:qcom,pmic_glink:qcom,battery_charger/power_supply/battery"

    private fun plugin(runtime: String = "shell"): InstalledPlugin {
        val hook = if (runtime == "shell") "hook.sh" else "native-charge"
        return InstalledPlugin(
            PluginManifest(
                id = "battery-charge-limit", name = "Battery", version = "0.1", description = "",
                backend = "root", runtime = runtime, hooks = PluginHooks(hook, hook, hook),
                triggers = PluginTriggers(false, null, false),
                session = PluginSessionSpec("stdin-lease-v1", hook),
            ),
            File(generation), File(stateId), enabled = true,
        )
    }

    @Test fun fallbackIsScopedToShippedLegacySessionContractsAndCanonicalIds() {
        val legacy = plugin()
        val manifest = legacy.manifest
        assertTrue(BatteryRestorationInspection.supports(legacy))
        assertTrue(BatteryRestorationInspection.supports(plugin("binary")))
        for (other in listOf(
            manifest.copy(id = "other"),
            manifest.copy(backend = "app"),
            manifest.copy(runtime = "binary"),
            manifest.copy(runtime = "other"),
            manifest.copy(session = null),
            manifest.copy(session = PluginSessionSpec("other", "hook.sh")),
            manifest.copy(hooks = manifest.hooks.copy(inspect = "hook.sh")),
        )) {
            assertFalse(BatteryRestorationInspection.supports(legacy.copy(manifest = other)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            BatteryRestorationInspection.script(legacy, "1-2-3-4-5")
        }
        for (invalid in listOf(legacy.copy(directory = File("not-a-uuid")), legacy.copy(stateDirectory = File("not-a-uuid")))) {
            assertThrows(IllegalArgumentException::class.java) { BatteryRestorationInspection.script(invalid, nonce) }
        }
    }

    @Test fun nativeInspectorSupportsVerificationWithoutUsingTheLegacyFallback() {
        val native = plugin("binary").manifest.let { it.copy(hooks = it.hooks.copy(inspect = "native-charge")) }
        assertFalse(BatteryRestorationInspection.supports(native))
        assertTrue(supportsBatteryRestorationVerification(native))
        assertTrue(supportsBatteryRestorationVerification(plugin().manifest))
        assertTrue(supportsBatteryRestorationVerification(plugin("binary").manifest))
        for (other in listOf(
            native.copy(id = "other"), native.copy(backend = "app"), native.copy(runtime = "shell"),
            native.copy(session = null), native.copy(session = PluginSessionSpec("other", "native-charge")),
            native.copy(hooks = native.hooks.copy(inspect = "other-inspector")),
        )) assertFalse(supportsBatteryRestorationVerification(other))
    }

    @Test fun newBootRequiresExactRetiredLaunchAndCurrentZeroWithoutClaimingRestoration() {
        val binary = plugin("binary")
        val native = binary.copy(manifest = binary.manifest.copy(hooks = binary.manifest.hooks.copy(inspect = "native-charge")))
        assertFalse(BatteryRestorationInspection.supportsNewBoot(binary))
        assertTrue(BatteryRestorationInspection.supportsNewBoot(native))
        assertThrows(IllegalArgumentException::class.java) { BatteryRestorationInspection.script(binary, nonce, newBoot = true) }
        val f = Fixture()
        val owner = File(f.state, "input-suspend-owner")
        val active = File(f.state, "input-suspend-state")
        fun checkResult(status: String, liveFirmware: String = firmware, prelude: String = "") {
            val before = f.snapshot()
            val output = f.inspect(native, liveFirmware, prelude, newBoot = true)
            assertEquals(0, output.code)
            assertEquals("INSPECTED $nonce $status\n", output.text)
            if (status == "NEW_BOOT_BASELINE") assertEquals(SessionInspection.UNREADABLE, SessionInspection.read(output, nonce))
            assertEquals(before, f.snapshot())
        }
        owner.writeText(launch)
        checkResult("UNREADABLE") // Still the same boot.
        val oldBoot = UUID.randomUUID().toString()
        val previous = f.proof.replace(boot, oldBoot)
        f.receipt.writeText(previous)
        checkResult("NEW_BOOT_BASELINE")
        checkResult("UNREADABLE", liveFirmware = "different firmware")
        checkResult("UNREADABLE", prelude = "exec 8< '${f.lock.path}'; flock -x -n 8 || exit 90")
        val liveBoot = File(f.root, "boot_id")
        liveBoot.writeText("$boot\ninvalid\n")
        checkResult("UNREADABLE")
        liveBoot.writeText("$boot\n")
        f.receipt.writeText(previous.replace(oldBoot, "x".repeat(36)))
        checkResult("UNREADABLE")
        val malformedLaunch = "y".repeat(36)
        f.receipt.writeText(previous.replace(launch, malformedLaunch))
        owner.writeText(malformedLaunch)
        checkResult("UNREADABLE")
        owner.writeText(launch)
        f.receipt.writeText(previous)
        for (file in listOf(owner, f.receipt, f.state)) {
            val mode = Files.getPosixFilePermissions(file.toPath())
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rwxrwx---"))
            checkResult("UNREADABLE")
            Files.setPosixFilePermissions(file.toPath(), mode)
        }
        val linked = File(f.root, "other-owner")
        Files.move(owner.toPath(), linked.toPath())
        Files.createSymbolicLink(owner.toPath(), linked.toPath())
        // Even a stat implementation reporting the trusted target metadata must
        // not convert an indirect owner reference into a valid launch record.
        checkResult("UNREADABLE", prelude = "stat() { command stat -L \"\$@\"; }")
        Files.delete(owner.toPath())
        Files.move(linked.toPath(), owner.toPath())
        f.node.writeText("0\n\u0000")
        checkResult("UNREADABLE")
        f.node.writeText("1\n")
        checkResult("EXTERNALLY_CHANGED")
        f.node.writeText("0\n")
        active.writeText("pending")
        checkResult("UNREADABLE")
        active.delete()
        for (bad in listOf(previous.replace(nonce, UUID.randomUUID().toString()),
            previous.replace(launch, UUID.randomUUID().toString()), previous.replace("\n0\n-\n", "\n0\n1\n"),
            previous.replace(firmware, "wrong firmware"), previous.dropLast(1))) {
            f.receipt.writeText(bad)
            checkResult("UNREADABLE")
        }
        f.receipt.writeText(previous)
        owner.writeText(UUID.randomUUID().toString())
        checkResult("UNREADABLE")
        owner.delete()
        checkResult("UNREADABLE")
    }

    @Test fun acceptsStockClassNodeAndCanonicalDevicesTargetReadOnly() {
        for ((runtime, resolved) in listOf("shell" to false, "binary" to true)) {
            val f = Fixture(resolved)
            Files.setPosixFilePermissions(f.lock.toPath(), PosixFilePermissions.fromString("r--------"))
            Files.setPosixFilePermissions(f.receipt.toPath(), PosixFilePermissions.fromString("r--------"))
            val before = f.snapshot()
            f.expect("RESTORED", plugin(runtime))
            assertEquals(before, f.snapshot())
        }
    }

    @Test fun missingOrMalformedProofAndOtherSessionsAreUnreadable() {
        val f = Fixture()
        f.receipt.delete()
        f.expect("UNREADABLE")
        assertFalse(f.receipt.exists())
        for ((line, replacement) in listOf(
            0 to "2", 1 to "other firmware", 2 to UUID.randomUUID().toString(), 3 to "/other/battery",
            4 to "/other/input_suspend", 5 to UUID.randomUUID().toString(), 6 to "1", 7 to "1", 8 to "123",
        )) {
            f.receipt.writeText(f.fields.toMutableList().apply { this[line] = replacement }.joinToString("\n", postfix = "\n"))
            f.expect("UNREADABLE")
        }
        for (malformed in listOf(f.proof.trimEnd(), f.proof + "\n", f.proof + "\u0000", f.proof.replace("0\n-\n", "0\u0000\n-\n"))) {
            f.receipt.writeText(malformed)
            f.expect("UNREADABLE")
        }
    }

    @Test fun liveMismatchRequiresAReadableMatchingControllerAndReceipt() {
        val f = Fixture(resolved = true)
        f.node.writeText("1\n")
        f.expect("EXTERNALLY_CHANGED")
        for (invalid in listOf("", "2\n", "0\n\n", "0\u0000\n", " 0\n")) {
            f.node.writeText(invalid)
            f.expect("UNREADABLE")
        }
        f.node.writeText("0\n")
        f.expect("UNREADABLE", liveFirmware = "unknown")
        File(f.battery, "type").writeText("USB\n")
        f.expect("UNREADABLE")
        File(f.battery, "type").writeText("Battery\n")
        f.node.delete()
        val otherNodeDirectory = File(f.root, "sys/devices/other").apply { mkdirs() }
        val otherNode = File(otherNodeDirectory, "input_suspend").apply { writeText("0\n") }
        Files.createSymbolicLink(f.node.toPath(), otherNode.toPath())
        f.expect("UNREADABLE")
        f.node.delete()
        f.classDirectory.delete()
        Files.createSymbolicLink(f.classDirectory.toPath(), otherNodeDirectory.toPath())
        f.expect("UNREADABLE")

        val unsupportedDirectory = File(f.root, "sys/other").apply { mkdirs() }
        val unsupported = File(unsupportedDirectory, "input_suspend").apply { writeText("0\n") }
        f.classDirectory.delete()
        Files.createSymbolicLink(f.classDirectory.toPath(), unsupportedDirectory.toPath())
        f.receipt.writeText(f.proof.replace(f.node.path, unsupported.path))
        f.expect("UNREADABLE")
    }

    @Test fun refusesBusyMissingOrLinkedEvidenceAndInsecureDirectories() {
        val f = Fixture()
        f.expect("UNREADABLE", prelude = "exec 8< '${f.lock.path}'; flock -x -n 8 || exit 90")
        for (name in listOf("input-suspend-state", "threshold-state", "input-suspend-state.new")) {
            val journal = File(f.state, name)
            journal.writeText("active")
            f.expect("UNREADABLE")
            journal.delete()
            Files.createSymbolicLink(journal.toPath(), File(f.root, "missing").toPath())
            f.expect("UNREADABLE")
            journal.delete()
        }
        Files.setPosixFilePermissions(f.state.toPath(), PosixFilePermissions.fromString("rwxrwx---"))
        f.expect("UNREADABLE")
        Files.setPosixFilePermissions(f.state.toPath(), PosixFilePermissions.fromString("rwx------"))
        for (file in listOf(f.lock, f.receipt, f.installation)) {
            val original = File(f.root, file.name)
            Files.move(file.toPath(), original.toPath())
            f.expect("UNREADABLE")
            assertFalse(file.exists())
            Files.createSymbolicLink(file.toPath(), original.toPath())
            f.expect("UNREADABLE")
            Files.delete(file.toPath())
            Files.move(original.toPath(), file.toPath())
        }
        f.expect("RESTORED")
    }

    @Test fun competingNativeThresholdEvidenceBlocksBothLegacyReceipts() {
        val suspend = Fixture()
        val standard = ThresholdFixture("paired").apply { restoreWithShippedHook() }
        for (name in listOf("native-threshold-state", "native-threshold-state.new")) {
            for ((fixture, firmware) in listOf(suspend to this.firmware, standard.fixture to standard.firmware)) {
                val competing = File(fixture.state, name)
                competing.writeText("Keep the competing journal")
                val before = fixture.snapshot()
                fixture.expect("UNREADABLE", liveFirmware = firmware)
                assertEquals(before, fixture.snapshot())
                Files.delete(competing.toPath())
                Files.createSymbolicLink(competing.toPath(), File(fixture.root, "missing").toPath())
                fixture.expect("UNREADABLE", liveFirmware = firmware)
                Files.delete(competing.toPath())
            }
        }
        suspend.expect("RESTORED")
        standard.expect("RESTORED")
    }

    private val ownerRecord get() = JSONObject().put("generation", generation).put("nonce", nonce)
        .put("request", "original-start").toString()
    private val recoveryRecord get() = JSONObject().put("owner", nonce).put("request", "original-start").toString()

    @Test fun verifiedRestorationAcceptsRealReadOnlyProofWithRecoveryIntent() {
        val fixture = Fixture()
        File(fixture.state, "input-suspend-owner").writeText(UUID.randomUUID().toString())
        val before = fixture.snapshot()
        val captured = BatteryRestorationVerification.capture(generation, ownerRecord, recoveryRecord)
        var intent: String? = recoveryRecord
        var savedOwner: String? = ownerRecord
        val revision = 12L
        val current = { check(captured.matches(generation, false, savedOwner, intent, revision, revision)) }
        verifyBatteryRestoration(current, { true }, {
            assertEquals(recoveryRecord, intent)
            assertEquals(ownerRecord, savedOwner)
            SessionInspection.read(fixture.inspect(), captured.nonce)
        }) {
            current()
            intent = null
            savedOwner = null
        }
        assertEquals(null, intent)
        assertEquals(null, savedOwner)
        assertEquals(before, fixture.snapshot())
        assertEquals(listOf("original-start", "@session/$nonce/lost/battery-charge-limit",
            "@session/$nonce/service-stop", "@recovery/$nonce/restore"), captured.ownedRequests("battery-charge-limit"))
    }

    @Test fun verificationNeverSettlesUnreadableActiveExternallyChangedOrUnavailableRoot() {
        var settlements = 0
        for (result in listOf(SessionInspection.ACTIVE, SessionInspection.EXTERNALLY_CHANGED, SessionInspection.UNREADABLE)) {
            val error = if (result == SessionInspection.ACTIVE) SessionStillActive::class.java else PluginUnknown::class.java
            assertThrows(error) { verifyBatteryRestoration({}, { true }, { result }) { settlements++ } }
        }
        assertThrows(IllegalStateException::class.java) {
            verifyBatteryRestoration({}, { false }, { error("Unexpected controller inspection") }) { settlements++ }
        }
        assertEquals(0, settlements)
    }

    @Test fun verificationCannotSettleChangedGenerationOwnerIntentOrRequestRevision() {
        val captured = BatteryRestorationVerification.capture(generation, ownerRecord, recoveryRecord)
        val foreign = JSONObject().put("owner", UUID.randomUUID().toString()).toString()
        assertThrows(IllegalStateException::class.java) {
            BatteryRestorationVerification.capture(generation, ownerRecord, foreign)
        }
        val revision = 12L
        val changes = listOf<() -> Boolean>(
            { captured.matches(UUID.randomUUID().toString(), false, ownerRecord, recoveryRecord, revision, revision) },
            { captured.matches(generation, true, ownerRecord, recoveryRecord, revision, revision) },
            { captured.matches(generation, false, ownerRecord + " ", recoveryRecord, revision, revision) },
            { captured.matches(generation, false, ownerRecord, recoveryRecord + " ", revision, revision) },
            { captured.matches(generation, false, ownerRecord, recoveryRecord, revision + 1, revision) },
        )
        for (changed in changes) {
            var readComplete = false
            var settled = false
            val current = { check(if (readComplete) changed() else
                captured.matches(generation, false, ownerRecord, recoveryRecord, revision, revision)) }
            assertThrows(IllegalStateException::class.java) {
                verifyBatteryRestoration(current, { true }, {
                    readComplete = true
                    SessionInspection.RESTORED
                }) {
                    current()
                    settled = true
                }
            }
            assertFalse(settled)
        }
    }

    @Test fun acceptsReadOnlyProofProducedByEveryLegacyThresholdLayout() {
        for (layout in listOf("paired", "fixed", "end")) {
            val f = ThresholdFixture(layout)
            f.restoreWithShippedHook()
            Files.setPosixFilePermissions(f.fixture.lock.toPath(), PosixFilePermissions.fromString("r--------"))
            Files.setPosixFilePermissions(f.receipt.toPath(), PosixFilePermissions.fromString("r--------"))
            f.expect("RESTORED")
            f.fixture.expect("UNREADABLE", installed = plugin("binary"), liveFirmware = f.firmware)
            f.end.writeText("90\n")
            f.expect("EXTERNALLY_CHANGED")
            f.end.writeText("90\n\n")
            f.expect("UNREADABLE")
        }
    }

    @Test fun legacyThresholdProofRequiresNonceFirmwareLayoutAndUniqueLiveController() {
        val f = ThresholdFixture("paired")
        f.restoreWithShippedHook()
        val proof = f.receipt.readText()
        val fields = proof.lines()
        for ((index, invalid) in listOf(
            0 to "1", 2 to "/other/controller", 3 to "fixed", 4 to "active", 7 to "35",
            9 to "end", 10 to "90", 11 to UUID.randomUUID().toString(), 12 to "-",
        )) {
            f.receipt.writeText(fields.toMutableList().apply { this[index] = invalid }.joinToString("\n"))
            f.expect("UNREADABLE")
        }
        for (invalid in listOf(proof.trimEnd(), proof + "\n", proof + "\u0000")) {
            f.receipt.writeText(invalid)
            f.expect("UNREADABLE")
        }
        f.receipt.writeText(proof)
        f.fixture.expect("UNREADABLE", liveFirmware = "another-firmware")

        Files.setPosixFilePermissions(f.start.toPath(), PosixFilePermissions.fromString("r--------"))
        f.expect("UNREADABLE")
        Files.setPosixFilePermissions(f.start.toPath(), PosixFilePermissions.fromString("rw-------"))
        val other = File(f.fixture.root, "sys/devices/other").apply { mkdirs() }
        File(other, "type").writeText("Battery\n")
        File(other, f.start.name).writeText(f.start.readText())
        File(other, f.end.name).writeText(f.end.readText())
        val otherLink = File(f.link.parentFile, "other")
        Files.createSymbolicLink(otherLink.toPath(), other.toPath())
        f.expect("UNREADABLE")
        Files.delete(f.link.toPath())
        f.expect("UNREADABLE")
        Files.delete(otherLink.toPath())
        Files.createSymbolicLink(f.link.toPath(), f.battery.toPath())
        f.expect("RESTORED")

        f.fixture.receipt.writeText(f.fixture.proof.replace(nonce, UUID.randomUUID().toString()))
        f.expect("RESTORED")
        f.fixture.receipt.writeText(f.fixture.proof)
        f.expect("UNREADABLE")
    }

    private inner class ThresholdFixture(layout: String) {
        val fixture = Fixture()
        val firmware = "Example/portable/device:16/test:user/release-keys"
        val battery = File(fixture.root, "sys/devices/platform/BAT0").apply { mkdirs() }
        val link = File(fixture.root, "sys/class/power_supply/BAT0")
        val start = File(battery, "charge_control_start_threshold")
        val end = File(battery, "charge_control_end_threshold")
        val receipt = File(fixture.state, "threshold-restored")

        init {
            assertTrue(fixture.receipt.delete())
            File(battery, "type").writeText("Battery\n")
            Files.createSymbolicLink(link.toPath(), battery.toPath())
            if (layout != "end") start.writeText("40\n")
            if (layout == "fixed")
                Files.setPosixFilePermissions(start.toPath(), PosixFilePermissions.fromString("r--------"))
            end.writeText("95\n")
        }

        fun restoreWithShippedHook() {
            val pluginRoot = File(pluginFixtures(), "battery-charge-limit")
            val source = File(pluginRoot, "hook.sh").readText()
            assertTrue(source.lineSequence().any { it == "supply_class=/sys/class/power_supply" })
            assertTrue(source.lineSequence().any { it == "devices_root=/sys/devices" })
            val hook = source
                .replace("supply_class=/sys/class/power_supply", "supply_class=\"\$FIXTURE_SUPPLIES\"")
                .replace("devices_root=/sys/devices", "devices_root=\"\$FIXTURE_DEVICES\"")
                .replace("/sys/class/qcom-battery", "\"\$FIXTURE_QCOM\"")
            assertFalse(hook.replace("/proc/sys/", "").contains("/sys/"))
            val process = ProcessBuilder("/bin/bash", "-c",
                """
                id() { printf '0\n'; }
                getprop() { printf '%s\n' "${'$'}FIXTURE_FIRMWARE"; }
                $hook
                """.trimIndent()
            ).redirectErrorStream(true).apply {
                environment().apply {
                    put("INJECTOR_PLUGIN_DIR", pluginRoot.path)
                    put("PLUGIN_STATE_DIR", fixture.state.path)
                    put("INJECTOR_EVENT", "monitor")
                    put("INJECTOR_SESSION_ID", nonce)
                    put("INJECTOR_SESSION_PROTOCOL", "stdin-lease-v1")
                    put("INJECTOR_SESSION_LEASE_SECONDS", "15")
                    put("INJECTOR_INPUT_stop_percent", "80")
                    remove("INJECTOR_INPUT_resume_percent")
                    put("FIXTURE_SUPPLIES", link.parentFile.path)
                    put("FIXTURE_DEVICES", File(fixture.root, "sys/devices").path)
                    put("FIXTURE_QCOM", fixture.classDirectory.path)
                    put("FIXTURE_FIRMWARE", firmware)
                }
            }.start()
            process.outputStream.bufferedWriter().use { it.write("HEARTBEAT $nonce 1\nSTOP $nonce\n") }
            assertTrue("Legacy Battery monitor did not finish", process.waitFor(20, TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(output, 0, process.exitValue())
            assertTrue(output, output.lineSequence().any { it == "ACK $nonce 1" })
            assertTrue(output, output.lineSequence().any { it == "RESTORED $nonce" })
            assertTrue(receipt.isFile)
            assertEquals("95\n", end.readText())
            if (start.exists()) assertEquals("40\n", start.readText())
        }

        fun expect(status: String) {
            val before = fixture.snapshot()
            fixture.expect(status, liveFirmware = firmware)
            assertEquals(before, fixture.snapshot())
        }
    }

    private inner class Fixture(resolved: Boolean = false) {
        val root = folder.newFolder().canonicalFile
        private val home = File(root, "data/local/injector-$stateId")
        val installation = File(home, generation).apply { mkdirs() }
        val state = File(home, "state").apply { mkdir() }
        val lock = File(state, "threshold-lock").apply { writeText("existing lock inode") }
        val receipt = File(state, "input-suspend-restored")
        val classDirectory = File(root, "sys/class/qcom-battery")
        private val controllerDirectory = if (resolved) File(root, "sys/devices/platform/qcom-battery") else classDirectory
        val node = File(controllerDirectory, "input_suspend")
        val battery = File(root, batteryPath)
        private val bootFile = File(root, "boot_id")
        val fields = listOf("1", firmware, boot, battery.path, node.path, nonce, "0", "-", launch)
        val proof = fields.joinToString("\n", postfix = "\n")

        init {
            controllerDirectory.mkdirs()
            File(root, "sys/class").mkdirs()
            if (resolved) Files.createSymbolicLink(classDirectory.toPath(), controllerDirectory.toPath())
            node.writeText("0\n")
            battery.mkdirs()
            File(battery, "type").writeText("Battery\n")
            val supplyClass = File(root, "sys/class/power_supply").apply { mkdirs() }
            val batteryLink = File(supplyClass, "battery")
            Files.createSymbolicLink(batteryLink.toPath(), battery.toPath())
            bootFile.writeText("$boot\n")
            receipt.writeText(proof)
        }

        fun snapshot() = root.walkTopDown().map {
            val path = it.toPath()
            val value = when {
                Files.isSymbolicLink(path) -> Files.readSymbolicLink(path).toString()
                it.isFile -> it.readText()
                else -> ""
            }
            val attributes = Files.readAttributes(path, "unix:mode,ino,lastModifiedTime", NOFOLLOW_LINKS)
            it.relativeTo(root).path to (value to attributes)
        }.toMap()

        fun expect(status: String, installed: InstalledPlugin = plugin(), liveFirmware: String = firmware, prelude: String = "") {
            val output = inspect(installed, liveFirmware, prelude)
            assertEquals(output.text, 0, output.code)
            assertEquals("INSPECTED $nonce $status\n", output.text)
        }

        fun inspect(installed: InstalledPlugin = plugin(), liveFirmware: String = firmware, prelude: String = "",
                    newBoot: Boolean = false): PluginOutput {
            val uid = Files.getAttribute(root.toPath(), "unix:uid")
            val script = BatteryRestorationInspection.script(installed, nonce, newBoot)
                .replace("/data/local/", "${root.path}/data/local/")
                .replace("/sys/class/", "${root.path}/sys/class/")
                .replace("/sys/devices/", "${root.path}/sys/devices/")
                .replace("/proc/sys/kernel/random/boot_id", bootFile.path)
                .replace(" = 0 ] || exit 1", " = $uid ] || exit 1")
                .replace("0:[0-7]", "${uid}:[0-7]")
            val process = ProcessBuilder("/bin/sh", "-c", "getprop() { printf '%s\\n' '$liveFirmware'; }\n$prelude\n$script")
                .redirectInput(File("/dev/null")).redirectErrorStream(true).start()
            val output = process.inputStream.use { it.readBytes() }
            return PluginOutput(process.waitFor(), output)
        }
    }
}
