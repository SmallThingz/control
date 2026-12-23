package app.smallthingz.injector

/** Fixed operations for the installed app. Controllers supply the target from their own Context. */
internal object SetupGrantPlan {
    private val packageIdentifier = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    enum class Grant(val permission: String) {
        NOTIFICATIONS("android.permission.POST_NOTIFICATIONS"),
        WRITE_SETTINGS("android.permission.WRITE_SETTINGS"),
        OVERLAY("android.permission.SYSTEM_ALERT_WINDOW"),
        USAGE_STATS("android.permission.PACKAGE_USAGE_STATS"),
        BATTERY("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
    }

    enum class Outcome { APPLIED, ALREADY_GRANTED, DENIED, UNAVAILABLE, FAILED, UNKNOWN, NOT_ATTEMPTED }
    enum class Access { MISSING, GRANTED, DENIED, UNKNOWN }
    data class CommandResult(val exitCode: Int?, val output: String)

    fun plan(sdk: Int): List<Grant> = Grant.entries.filter { it != Grant.NOTIFICATIONS || sdk >= 33 }

    fun command(grant: Grant, packageName: String, user: Int): List<String> {
        validateTarget(packageName, user)
        return when (grant) {
            Grant.NOTIFICATIONS -> listOf("/system/bin/pm", "grant", "--user", "$user", packageName, grant.permission)
            Grant.BATTERY -> listOf("/system/bin/cmd", "deviceidle", "whitelist", "+$packageName")
            else -> listOf("/system/bin/appops", "set", "--user", "$user", packageName, operation(grant), "allow")
        }
    }

    private fun validateTarget(packageName: String, user: Int) {
        require(packageIdentifier.matches(packageName)) { "Invalid application package identifier" }
        require(user >= 0) { "Invalid Android user" }
    }

    private fun operation(grant: Grant): String = when (grant) {
        Grant.WRITE_SETTINGS -> "WRITE_SETTINGS"
        Grant.OVERLAY -> "SYSTEM_ALERT_WINDOW"
        Grant.USAGE_STATS -> "GET_USAGE_STATS"
        else -> error("Grant has no app operation")
    }

    fun notificationAccess(dump: String, user: Int): Access {
        val userHeader = Regex("^\\s*User (\\d+):.*$")
        val permission = Regex("^\\s*android\\.permission\\.POST_NOTIFICATIONS: granted=(true|false), flags=\\[([A-Z_| ]*)]\\s*$")
        var selectedUser = false
        var userSections = 0
        val rows = mutableListOf<MatchResult>()
        for (line in dump.lineSequence()) {
            val header = userHeader.matchEntire(line)
            if (header != null) {
                selectedUser = header.groupValues[1].toIntOrNull() == user
                if (selectedUser) userSections++
            } else if (selectedUser) {
                permission.matchEntire(line)?.let(rows::add)
            }
        }
        if (userSections != 1 || rows.size != 1) return Access.UNKNOWN
        val row = rows.single()
        if (row.groupValues[1] == "true") return Access.GRANTED
        val flags = row.groupValues[2].split('|').map(String::trim).filter(String::isNotEmpty)
        val informational = setOf("USER_SENSITIVE_WHEN_GRANTED", "USER_SENSITIVE_WHEN_DENIED")
        return if (flags.all { it in informational }) Access.MISSING else Access.DENIED
    }

    fun appOpAccess(output: String, op: String): Access {
        require(op in setOf("WRITE_SETTINGS", "SYSTEM_ALERT_WINDOW", "GET_USAGE_STATS"))
        val modes = Regex("(?:^|\\s)$op: ([a-z]+)(?:;|\\s|$)")
            .findAll(output).map { it.groupValues[1] }.toList()
        if (modes.any { it in setOf("ignore", "deny", "errored", "ask") }) return Access.DENIED
        if (modes.any { it !in setOf("default", "allow") }) return Access.UNKNOWN
        if ("allow" in modes) return Access.GRANTED
        if ("default" in modes || output.trim() == "No operations.") return Access.MISSING
        return Access.UNKNOWN
    }

    fun run(
        sdk: Int,
        packageName: String,
        user: Int,
        selected: Set<Grant>,
        cancelled: () -> Boolean,
        execute: (List<String>) -> CommandResult,
    ): Map<Grant, Outcome> {
        validateTarget(packageName, user)
        val outcomes = linkedMapOf<Grant, Outcome>()
        var uncertain = false
        for (grant in plan(sdk).filter { it in selected }) {
            if (cancelled() || uncertain) {
                outcomes[grant] = Outcome.NOT_ATTEMPTED
                continue
            }
            val probe = when (grant) {
                Grant.NOTIFICATIONS -> execute(listOf("/system/bin/dumpsys", "package", packageName))
                Grant.BATTERY -> null
                else -> execute(listOf("/system/bin/appops", "get", "--user", "$user", packageName, operation(grant)))
            }
            val access = when {
                probe == null -> Access.MISSING
                probe.exitCode != 0 -> Access.UNKNOWN
                grant == Grant.NOTIFICATIONS -> notificationAccess(probe.output, user)
                else -> appOpAccess(probe.output, operation(grant))
            }
            if (access != Access.MISSING) {
                outcomes[grant] = when (access) {
                    Access.GRANTED -> Outcome.ALREADY_GRANTED
                    Access.DENIED -> Outcome.DENIED
                    else -> Outcome.UNKNOWN
                }
                uncertain = probe?.exitCode == null
                continue
            }
            if (cancelled()) {
                outcomes[grant] = Outcome.NOT_ATTEMPTED
                continue
            }
            val result = execute(command(grant, packageName, user))
            outcomes[grant] = when (result.exitCode) {
                0 -> Outcome.APPLIED
                null -> Outcome.UNKNOWN
                else -> Outcome.FAILED
            }
            uncertain = result.exitCode == null
        }
        return outcomes
    }

    fun encode(outcomes: Map<Grant, Outcome>): Array<String> =
        outcomes.map { (grant, outcome) -> "${grant.name}=${outcome.name}" }.toTypedArray()

    fun decode(lines: Array<String>, expected: Set<Grant>): Map<Grant, Outcome> {
        val values = linkedMapOf<Grant, Outcome>()
        for (line in lines) {
            val parts = line.split('=')
            require(parts.size == 2) { "Invalid grant result" }
            val grant = Grant.valueOf(parts[0])
            require(grant in expected && grant !in values) { "Unexpected grant result" }
            values[grant] = Outcome.valueOf(parts[1])
        }
        require(values.keys == expected) { "Incomplete grant result" }
        return values
    }

    fun completionCode(line: String, marker: String): Int? {
        if (!line.startsWith("$marker ")) return null
        return line.removePrefix("$marker ").toIntOrNull()?.takeIf { it in 0..255 }
    }
}
