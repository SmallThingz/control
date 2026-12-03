package app.smallthingz.injector

import app.smallthingz.injector.SetupGrantPlan.Access
import app.smallthingz.injector.SetupGrantPlan.CommandResult
import app.smallthingz.injector.SetupGrantPlan.Grant
import app.smallthingz.injector.SetupGrantPlan.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupGrantPlanTest {
    private val ownPackage = "org.example.injector_fork"

    @Test
    fun fixedPlanOnlyTargetsCapturedPackageAndUsesExplicitUserForScopedCommands() {
        val expected = mapOf(
            Grant.NOTIFICATIONS to listOf("/system/bin/pm", "grant", "--user", "12", ownPackage, "android.permission.POST_NOTIFICATIONS"),
            Grant.WRITE_SETTINGS to listOf("/system/bin/appops", "set", "--user", "12", ownPackage, "WRITE_SETTINGS", "allow"),
            Grant.OVERLAY to listOf("/system/bin/appops", "set", "--user", "12", ownPackage, "SYSTEM_ALERT_WINDOW", "allow"),
            Grant.USAGE_STATS to listOf("/system/bin/appops", "set", "--user", "12", ownPackage, "GET_USAGE_STATS", "allow"),
            Grant.BATTERY to listOf("/system/bin/cmd", "deviceidle", "whitelist", "+$ownPackage"),
        )
        assertEquals(Grant.entries.toSet(), expected.keys)
        for ((grant, command) in expected) assertEquals(command, SetupGrantPlan.command(grant, ownPackage, 12))
        assertThrows(IllegalArgumentException::class.java) { SetupGrantPlan.command(Grant.WRITE_SETTINGS, ownPackage, -1) }
    }

    @Test
    fun rejectsInvalidTargetsBeforeAnyProbeOrMutation() {
        for (invalid in listOf("", "single", ".fork.app", "fork..app", "fork.app.", "fork-app.name",
            "fork.app other.package", "fork.app;id", "fork.app\nother.package", "--user", "fork.app/other", "fork.app'")) {
            for (grant in Grant.entries) {
                assertThrows(invalid, IllegalArgumentException::class.java) {
                    SetupGrantPlan.command(grant, invalid, 0)
                }
            }
            var executed = false
            assertThrows(invalid, IllegalArgumentException::class.java) {
                SetupGrantPlan.run(36, invalid, 0, Grant.entries.toSet(), { false }) {
                    executed = true
                    CommandResult(0, "")
                }
            }
            assertFalse(executed)
        }
    }

    @Test
    fun originalAndForkIdentifiersNeverAddASecondTarget() {
        for (target in listOf("app.smallthingz.injector", ownPackage, "dev.Example.fork2.debug")) {
            for (grant in Grant.entries) {
                val command = SetupGrantPlan.command(grant, target, 10)
                assertEquals(1, command.count { it == target || it == "+$target" })
                assertFalse(command.any { it == "other.package" })
                if (target != "app.smallthingz.injector") {
                    assertFalse(command.any { "app.smallthingz.injector" in it })
                }
            }
        }
    }

    @Test
    fun notificationCommandRequiresAndroid13() {
        assertFalse(Grant.NOTIFICATIONS in SetupGrantPlan.plan(32))
        assertEquals(Grant.entries.toList(), SetupGrantPlan.plan(33))
    }

    @Test
    fun notificationParserUsesOnlyRequestedUserAndPreservesDenialFlags() {
        val dump = """
            User 0: installed=true
              runtime permissions:
                android.permission.POST_NOTIFICATIONS: granted=true, flags=[]
            User 12: installed=true
              runtime permissions:
                android.permission.POST_NOTIFICATIONS: granted=false, flags=[ USER_SET|USER_FIXED ]
        """.trimIndent()
        assertEquals(Access.GRANTED, SetupGrantPlan.notificationAccess(dump, 0))
        assertEquals(Access.DENIED, SetupGrantPlan.notificationAccess(dump, 12))
        assertEquals(Access.UNKNOWN, SetupGrantPlan.notificationAccess(dump, 13))
        for (flag in listOf("USER_SET", "USER_FIXED", "POLICY_FIXED", "SYSTEM_FIXED", "APPLY_RESTRICTION", "OEM_UNKNOWN")) {
            assertEquals(flag, Access.DENIED, SetupGrantPlan.notificationAccess(notificationDump(flag), 0))
        }
    }

    @Test
    fun notificationParserAllowsOnlyUnrequestedUnrestrictedPermission() {
        assertEquals(Access.MISSING, SetupGrantPlan.notificationAccess(notificationDump(""), 0))
        assertEquals(Access.MISSING, SetupGrantPlan.notificationAccess(
            notificationDump("USER_SENSITIVE_WHEN_GRANTED|USER_SENSITIVE_WHEN_DENIED"), 0,
        ))
        assertEquals(Access.UNKNOWN, SetupGrantPlan.notificationAccess("permission denied", 0))
        assertEquals(Access.UNKNOWN, SetupGrantPlan.notificationAccess(notificationDump("") + "\n" + notificationDump(""), 0))
        assertEquals(Access.UNKNOWN, SetupGrantPlan.notificationAccess(notificationDump("").replace("granted=false", "granted=?"), 0))
    }

    @Test
    fun appOpsParserKeepsExplicitPackageAndUidDenials() {
        for (op in listOf("WRITE_SETTINGS", "SYSTEM_ALERT_WINDOW", "GET_USAGE_STATS")) {
            assertEquals(Access.MISSING, SetupGrantPlan.appOpAccess("No operations.\n", op))
            assertEquals(Access.MISSING, SetupGrantPlan.appOpAccess("$op: default; rejectTime=+2s", op))
            assertEquals(Access.GRANTED, SetupGrantPlan.appOpAccess("$op: allow; time=+1s", op))
            for (mode in listOf("ignore", "deny", "errored", "ask")) {
                assertEquals(Access.DENIED, SetupGrantPlan.appOpAccess("Uid mode: $op: $mode\n$op: allow", op))
            }
            assertEquals(Access.UNKNOWN, SetupGrantPlan.appOpAccess("$op: oem_mode", op))
            assertEquals(Access.UNKNOWN, SetupGrantPlan.appOpAccess("error reading operation", op))
        }
    }

    @Test
    fun deniedOrUnreadablePreflightNeverDispatchesGrant() {
        for (probe in listOf(
            CommandResult(0, notificationDump("USER_SET")),
            CommandResult(0, "unrecognized output"),
            CommandResult(1, "denied"),
        )) {
            val commands = mutableListOf<List<String>>()
            val outcomes = SetupGrantPlan.run(36, ownPackage, 0, setOf(Grant.NOTIFICATIONS), { false }) { command ->
                commands += command
                probe
            }
            assertEquals(listOf(listOf("/system/bin/dumpsys", "package", ownPackage)), commands)
            assertTrue(outcomes[Grant.NOTIFICATIONS] in setOf(Outcome.DENIED, Outcome.UNKNOWN))
        }
    }

    @Test
    fun verifiedMissingAccessExecutesEachSelectedOperationOnce() {
        val commands = mutableListOf<List<String>>()
        val selected = setOf(Grant.NOTIFICATIONS, Grant.OVERLAY, Grant.BATTERY)
        val outcomes = SetupGrantPlan.run(36, ownPackage, 0, selected, { false }) { command ->
            commands += command
            when {
                command.first() == "/system/bin/dumpsys" -> CommandResult(0, notificationDump(""))
                "get" in command -> CommandResult(0, "No operations.")
                else -> CommandResult(0, "")
            }
        }
        assertEquals(selected.associateWith { Outcome.APPLIED }, outcomes)
        assertEquals(5, commands.size)
        for (grant in selected) assertEquals(1, commands.count { it == SetupGrantPlan.command(grant, ownPackage, 0) })
        for (command in commands) {
            assertEquals(1, command.count { it == ownPackage || it == "+$ownPackage" })
            assertFalse(command.any { "app.smallthingz.injector" in it })
        }
    }

    @Test
    fun uncertainMutationStopsBatchWithoutRepeatingOrDispatchingLaterCommands() {
        val commands = mutableListOf<List<String>>()
        val outcomes = SetupGrantPlan.run(36, ownPackage, 0, setOf(Grant.WRITE_SETTINGS, Grant.BATTERY), { false }) { command ->
            commands += command
            if ("get" in command) CommandResult(0, "No operations.") else CommandResult(null, "")
        }
        assertEquals(Outcome.UNKNOWN, outcomes[Grant.WRITE_SETTINGS])
        assertEquals(Outcome.NOT_ATTEMPTED, outcomes[Grant.BATTERY])
        assertEquals(2, commands.size)
    }

    @Test
    fun cancellationBetweenProbeAndMutationPreventsGrant() {
        var cancelled = false
        val commands = mutableListOf<List<String>>()
        val outcomes = SetupGrantPlan.run(36, ownPackage, 0, setOf(Grant.OVERLAY), { cancelled }) { command ->
            commands += command
            cancelled = true
            CommandResult(0, "No operations.")
        }
        assertEquals(Outcome.NOT_ATTEMPTED, outcomes[Grant.OVERLAY])
        assertEquals(1, commands.size)
        assertTrue("get" in commands.single())
    }

    @Test
    fun successfulExitIsCommandOutcomeAndStillRequiresCapabilityVerification() {
        val outcomes = SetupGrantPlan.run(36, ownPackage, 0, setOf(Grant.BATTERY), { false }) {
            CommandResult(0, "Unknown package: $ownPackage")
        }
        assertEquals(Outcome.APPLIED, outcomes[Grant.BATTERY])
    }

    @Test
    fun resultProtocolRequiresExactlyTheSelectedFixedOperations() {
        val values = mapOf(Grant.OVERLAY to Outcome.APPLIED, Grant.BATTERY to Outcome.UNKNOWN)
        assertEquals(values, SetupGrantPlan.decode(SetupGrantPlan.encode(values), values.keys))
        for (encoded in listOf(
            arrayOf("OVERLAY=APPLIED"),
            arrayOf("OVERLAY=APPLIED", "OVERLAY=FAILED"),
            arrayOf("ROOT=APPLIED", "BATTERY=APPLIED"),
            arrayOf("OVERLAY=GRANTED", "BATTERY=APPLIED"),
            arrayOf("OVERLAY=APPLIED=EXTRA", "BATTERY=APPLIED"),
        )) assertThrows(IllegalArgumentException::class.java) { SetupGrantPlan.decode(encoded, values.keys) }
    }

    @Test
    fun completionParserRejectsUnexpectedMarkersAndInvalidExitCodes() {
        assertEquals(0, SetupGrantPlan.completionCode("marker 0", "marker"))
        assertEquals(255, SetupGrantPlan.completionCode("marker 255", "marker"))
        for (line in listOf("other 0", "marker0", "marker -1", "marker 256", "marker 0 extra", "marker unknown")) {
            assertNull(SetupGrantPlan.completionCode(line, "marker"))
        }
    }

    private fun notificationDump(flags: String) = """
        User 0: installed=true
          runtime permissions:
            android.permission.POST_NOTIFICATIONS: granted=false, flags=[ $flags ]
    """.trimIndent()
}
