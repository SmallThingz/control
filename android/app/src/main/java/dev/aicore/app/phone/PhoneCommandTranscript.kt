package dev.aicore.app.phone

import android.os.Handler
import android.os.Looper
import dev.aicore.app.R

internal enum class PhoneCommandPhase {
    QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED, DENIED, UNAVAILABLE, NEEDS_USER, UNKNOWN;

    val terminal get() = this != QUEUED && this != RUNNING
}

// action is a stable stored-summary prefix; the UI uses actionLabelRes in the current locale.
internal enum class PhoneCommandKind(val action: String? = null, val actionLabelRes: Int = 0) {
    COMMAND,
    CHANGE_DIRECTORY("Change directory", R.string.rc_command_action_change_directory),
    PROJECT_INSTRUCTIONS("Read project instructions", R.string.rc_command_action_project_instructions),
    READ_FILE("Read file", R.string.rc_command_action_read_file),
    WRITE_FILE("Write file", R.string.rc_command_action_write_file),
    PATCH_FILE("Patch file", R.string.rc_command_action_patch_file),
    MCP_TOOL("Call MCP tool", R.string.rc_command_action_mcp_tool);

    companion object {
        fun forOperation(operation: String): PhoneCommandKind? = when (operation) {
            "shell_exec", "process_start" -> COMMAND
            "file_cd", "cd" -> CHANGE_DIRECTORY
            "file_context", "context" -> PROJECT_INSTRUCTIONS
            "file_read", "read" -> READ_FILE
            "file_write", "write" -> WRITE_FILE
            "file_patch", "patch" -> PATCH_FILE
            "mcp_call" -> MCP_TOOL
            else -> null
        }
    }
}

internal enum class PhoneCommandNotice(val labelRes: Int) {
    INPUT_TOO_LARGE(R.string.rc_transcript_input_too_large),
    CREDENTIALS_UNAVAILABLE(R.string.rc_transcript_credentials_unavailable),
    COMMAND_UNAVAILABLE(R.string.rc_transcript_command_unavailable),
}

internal data class CommandLogPreview(val text: String, val notice: PhoneCommandNotice? = null)

internal data class PhoneCommandEntry(
    val id: Long,
    val mode: String,
    val summary: String,
    val phase: PhoneCommandPhase,
    val exitCode: Int? = null,
    val signal: Int? = null,
    val workingDirectory: String? = null,
    val agentLabel: String? = null,
    val executionUid: Int? = null,
    val hasWorkingDirectory: Boolean = false,
    val retainedBytes: Int = 0,
    val output: String? = null,
    val outputOmitted: Boolean = false,
    val kind: PhoneCommandKind = PhoneCommandKind.COMMAND,
    val summaryNotice: PhoneCommandNotice? = null,
)

/** Bounded rows and session-wide counters captured under the same history lock. */
internal class PhoneCommandSnapshot(
    source: Collection<PhoneCommandEntry>,
    val omittedCount: Long,
    val retainedBytes: Int = 0,
    val pendingCount: Long = source.count { !it.phase.terminal }.toLong(),
    val completedCount: Long = source.count { it.phase.terminal }.toLong(),
) : AbstractList<PhoneCommandEntry>() {
    private val entries = ArrayList(source)
    override val size: Int get() = entries.size
    override fun get(index: Int): PhoneCommandEntry = entries[index]
}

/** The live, local transcript for the admitted phone session. */
internal object PhoneCommandTranscript {
    private val main = Handler(Looper.getMainLooper())
    private val history = PhoneCommandHistory { deliver -> main.post { deliver() } }

    fun startSession(knownSecrets: Collection<String>? = null): PhoneCommandRecorder = history.startSession(knownSecrets)
    fun snapshot(): PhoneCommandSnapshot = history.snapshot()

    fun observe(listener: (PhoneCommandSnapshot) -> Unit): AutoCloseable {
        check(Looper.myLooper() === Looper.getMainLooper())
        return history.observe(listener)
    }
}

internal class PhoneCommandRecorder(
    private val history: PhoneCommandHistory,
    internal val text: CommandLogText,
) : AutoCloseable {
    fun begin(
        mode: String?, operation: String, executable: String? = null, argv: List<String> = emptyList(),
        workingDirectory: String? = null, agentLabel: String? = null, executionUid: Int? = null,
        operationTarget: String? = null,
    ): Long? = history.begin(this, mode, operation, executable, argv, workingDirectory, agentLabel, executionUid, operationTarget)

    fun executionContext(id: Long?, uid: Int) = history.executionContext(this, id, uid)

    fun update(id: Long?, phase: PhoneCommandPhase, exitCode: Int? = null, signal: Int? = null) =
        history.update(this, id, phase, exitCode, signal)

    fun contains(id: Long?) = history.contains(this, id)

    fun output(id: Long?, value: String?, omitted: Boolean = false) = history.output(this, id, value, omitted)

    override fun close() = history.endSession(this)
}

/** Producers may run on any thread. enqueueMain must enqueue work on the observer's thread. */
internal class PhoneCommandHistory(
    // This bounds the presentation history only. Runners and result delivery have their own lifecycles.
    private val capacity: Int = 100,
    private val byteCapacity: Int = 1024 * 1024,
    private val enqueueMain: (() -> Unit) -> Unit,
) {
    private class Observer(listener: (PhoneCommandSnapshot) -> Unit) {
        var lastRevision = -1L
        @Volatile var deliver: ((PhoneCommandSnapshot) -> Unit)? = listener
    }

    private val rows = linkedMapOf<Long, PhoneCommandEntry>()
    // Evicted active commands retain only an ID until their terminal receipt, never command/output data.
    private val pendingIds = mutableSetOf<Long>()
    private var completedCount = 0L
    private val observers = mutableSetOf<Observer>()
    private var owner: PhoneCommandRecorder? = null
    private var nextId = 0L
    private var retainedBytes = 0
    private var omittedCount = 0L
    private var revision = 0L
    private var deliveryPosted = false

    init { require(capacity > 0 && byteCapacity >= 256) }

    @Synchronized fun startSession(knownSecrets: Collection<String>? = null): PhoneCommandRecorder {
        owner?.text?.close()
        val recorder = PhoneCommandRecorder(this, CommandLogText(knownSecrets))
        owner = recorder
        clearRows()
        return recorder
    }

    @Synchronized fun endSession(recorder: PhoneCommandRecorder) {
        if (owner !== recorder) return
        owner = null
        recorder.text.close()
        val unfinished = pendingIds.isNotEmpty()
        completedCount += pendingIds.size.toLong()
        pendingIds.clear()
        for (entry in rows.entries) {
            if (!entry.value.phase.terminal) entry.setValue(entry.value.copy(phase = PhoneCommandPhase.UNKNOWN))
        }
        if (unfinished) changed()
    }

    private fun clearRows() {
        if (rows.isEmpty() && omittedCount == 0L && pendingIds.isEmpty() && completedCount == 0L) return
        rows.clear()
        pendingIds.clear()
        completedCount = 0L
        retainedBytes = 0
        omittedCount = 0L
        changed()
    }

    @Synchronized fun begin(
        recorder: PhoneCommandRecorder,
        mode: String?,
        operation: String,
        executable: String?,
        argv: List<String>,
        workingDirectory: String?, agentLabel: String?, executionUid: Int?, operationTarget: String?,
    ): Long? {
        if (owner !== recorder) return null
        val kind = PhoneCommandKind.forOperation(operation) ?: return null
        val command = recorder.text.commandPreview(kind, executable, argv, operationTarget)
        val id = ++nextId
        val label = when (mode) {
            "android" -> "android"
            "termux" -> "termux"
            "shizuku" -> "shizuku"
            "root" -> "root"
            else -> "control"
        }
        val agent = recorder.text.agent(agentLabel)
        val hasFolder = kind == PhoneCommandKind.COMMAND
        val remaining = minOf(byteCapacity, maxCommandTextBytes) - label.length - (agent?.length ?: 0)
        val folder = if (hasFolder) recorder.text.field(workingDirectory)?.fitUtf8(minOf(16 * 1024, remaining / 2)) else null
        val folderSize = folder?.utf8Size() ?: 0
        val summary = command.text.fitUtf8(remaining - folderSize)
        val size = label.length + (agent?.length ?: 0) + folderSize + summary.utf8Size()
        while (rows.size >= capacity || size > byteCapacity - retainedBytes) {
            val victim = rows.values.firstOrNull { it.phase.terminal } ?: rows.values.first()
            retainedBytes -= rows.remove(victim.id)!!.retainedBytes
            omittedCount++
        }
        rows[id] = PhoneCommandEntry(id, label, summary, PhoneCommandPhase.QUEUED,
            workingDirectory = folder, agentLabel = agent, executionUid = executionUid?.takeIf { it >= 0 },
            hasWorkingDirectory = hasFolder, retainedBytes = size, kind = kind, summaryNotice = command.notice)
        retainedBytes += size
        pendingIds.add(id)
        changed()
        return id
    }

    @Synchronized fun contains(recorder: PhoneCommandRecorder, id: Long?): Boolean =
        owner === recorder && id != null && (id in rows || id in pendingIds)

    @Synchronized fun output(recorder: PhoneCommandRecorder, id: Long?, value: String?, omitted: Boolean) {
        if (owner !== recorder || id == null) return
        val row = rows[id] ?: return
        if (value == null) {
            if (omitted && !row.outputOmitted) {
                rows[id] = row.copy(outputOmitted = true)
                changed()
            }
            return
        }
        val redacted = recorder.text.field(value)
        val oldSize = row.output?.utf8Size() ?: 0
        val limit = minOf(maxOutputBytes, byteCapacity - retainedBytes + oldSize)
        // Prefer preserving command metadata and active rows when the transcript budget is nearly full.
        val output = redacted?.takeLastUtf8(limit)?.takeUnless(String::isEmpty)
        val outputOmitted = omitted || redacted == null || output != redacted && redacted.isNotEmpty()
        val size = (output?.utf8Size() ?: 0) - oldSize
        val updated = row.copy(output = output, outputOmitted = outputOmitted, retainedBytes = row.retainedBytes + size)
        if (updated == row) return
        rows[id] = updated
        retainedBytes += size
        changed()
    }

    @Synchronized fun executionContext(recorder: PhoneCommandRecorder, id: Long?, uid: Int) {
        if (owner !== recorder || id == null || uid < 0) return
        val row = rows[id] ?: return
        if (row.executionUid != uid) {
            rows[id] = row.copy(executionUid = uid)
            changed()
        }
    }

    @Synchronized fun update(recorder: PhoneCommandRecorder, id: Long?, phase: PhoneCommandPhase, exitCode: Int?, signal: Int?) {
        if (owner !== recorder || id == null) return
        val row = rows[id]
        if (row == null) {
            if (phase.terminal && pendingIds.remove(id)) {
                completedCount++
                changed()
            }
            return
        }
        if (row.phase == PhoneCommandPhase.RUNNING && phase == PhoneCommandPhase.QUEUED) return
        if (row.phase.terminal && row.phase != phase && !(row.phase == PhoneCommandPhase.UNKNOWN && phase.terminal)) return
        val reportedExit = exitCode?.takeIf { phase.terminal && it in 0..255 }
        val reportedSignal = signal?.takeIf { phase.terminal && it in 1..64 }
        val updated = row.copy(
            phase = phase,
            exitCode = if (phase == row.phase) row.exitCode ?: reportedExit else reportedExit,
            signal = if (phase == row.phase) row.signal ?: reportedSignal else reportedSignal,
        )
        if (updated == row) return
        rows[id] = updated
        if (phase.terminal && pendingIds.remove(id)) completedCount++
        changed()
    }

    @Synchronized fun snapshot(): PhoneCommandSnapshot =
        PhoneCommandSnapshot(rows.values, omittedCount, retainedBytes, pendingIds.size.toLong(), completedCount)

    /** Register on the UI thread. The first snapshot is synchronous, later changes coalesce. */
    fun observe(listener: (PhoneCommandSnapshot) -> Unit): AutoCloseable {
        val observer = Observer(listener)
        val initial = synchronized(this) {
            observer.lastRevision = revision
            observers.add(observer)
            snapshot()
        }
        val subscription = AutoCloseable {
            synchronized(this) {
                observer.deliver = null
                observers.remove(observer)
            }
        }
        try {
            listener(initial)
        } catch (failure: Throwable) {
            subscription.close()
            throw failure
        }
        return subscription
    }

    // Called under the history lock. Do not retain per-event snapshots or enqueue one task per poll.
    private fun changed() {
        revision++
        if (deliveryPosted || observers.isEmpty()) return
        deliveryPosted = true
        enqueueMain(::deliver)
    }

    private fun deliver() {
        val (entries, recipients) = synchronized(this) {
            deliveryPosted = false
            val pending = observers.filter { it.lastRevision != revision }
            if (pending.isEmpty()) return
            pending.forEach { it.lastRevision = revision }
            snapshot() to pending
        }
        for (observer in recipients) observer.deliver?.invoke(entries)
    }
}

private const val maxOutputBytes = 8 * 1024
private const val maxCommandTextBytes = 80 * 1024
private const val maxSourceChars = 64 * 1024
private const val redactedValue = "[redacted]"
private const val oversizedValue = "[truncated: input exceeds transcript limit]"
private const val truncation = "… [truncated]"

private fun utf8Width(cp: Int) = when {
    cp <= 0x7f -> 1
    cp <= 0x7ff -> 2
    cp <= 0xffff -> 3
    else -> 4
}

private fun String.utf8Size(): Int {
    var size = 0
    var at = 0
    while (at < length) {
        val cp = codePointAt(at)
        size += utf8Width(cp)
        at += Character.charCount(cp)
    }
    return size
}

private fun String.takeLastUtf8(limit: Int): String {
    var start = length
    var size = 0
    while (start > 0) {
        val cp = codePointBefore(start)
        size += utf8Width(cp)
        if (size > limit) break
        start -= Character.charCount(cp)
    }
    return substring(start)
}

private fun String.fitUtf8(limit: Int): String {
    val prefixLimit = limit - truncation.utf8Size()
    var at = 0
    var size = 0
    var prefix = 0
    while (at < length) {
        val cp = codePointAt(at)
        size += utf8Width(cp)
        if (size > limit) return substring(0, prefix) + truncation
        at += Character.charCount(cp)
        if (size <= prefixLimit) prefix = at
    }
    return this
}

private val safeWord = Regex("[A-Za-z0-9_@%+=:,./-]+")
private fun quoteArgument(raw: String): String = when {
    raw.isEmpty() -> "''"
    safeWord.matches(raw) -> raw
    else -> "'" + raw.replace("'", "'\\''") + "'"
}

private fun displayText(raw: String): String = buildString(raw.length) {
    var at = 0
    while (at < raw.length) {
        val cp = raw.codePointAt(at)
        if (cp != '\n'.code && (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT.toInt() ||
                cp in 0xd800..0xdfff || cp == 0x2028 || cp == 0x2029)) {
            append("\\u").append(cp.toString(16).padStart(4, '0'))
        } else appendCodePoint(cp)
        at += Character.charCount(cp)
    }
}

private val agentName = Regex("[A-Za-z0-9._/@ -]{1,64}")
private val privateId = Regex("(?i)(?:[0-9a-f]{32,64}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})")
private val privateKey = Regex("-----BEGIN ([A-Z0-9 -]{0,48}PRIVATE KEY(?: BLOCK)?)-----")
private val urlUserInfo = Regex("""(?i)\b([a-z][a-z0-9+.-]{0,31}://)[^\s/?#@]+@""")
private val credentialMarker = Regex(
    """(?<![\w.-])(["']?)((?:--?)?[A-Za-z_][A-Za-z0-9_.-]{0,95})(["']?)([ \t]*[=:][ \t]*|[ \t]+)""",
)
private val credentialNames = setOf("password", "passwd", "passphrase", "secret", "token", "apikey", "api_key",
    "accesskey", "access_key", "privatekey", "private_key", "credential", "credentials", "clientsecret",
    "accesstoken", "refreshtoken", "authorization", "proxy_authorization", "cookie", "set_cookie",
    "receipt_proof", "cancel_proof", "ref_proof", "request_key", "run_key", "receipt_id", "run_id",
    "session_id", "owner_id", "bearer", "auth", "authorization_key", "oauth2_bearer", "x_api_key", "auth_token", "proxy_user")
private val sensitiveSuffixes = listOf("_password", "_passwd", "_passphrase", "_secret", "_token", "_api_key",
    "_private_key", "_access_key", "_credentials", "_authorization", "_cookie")
private val headerNames = setOf("authorization", "proxy_authorization", "cookie", "set_cookie")
private fun keyName(raw: String) = raw.trimStart('-').lowercase(java.util.Locale.ROOT).replace('-', '_').replace('.', '_')
private fun credentialName(name: String) = name in credentialNames || sensitiveSuffixes.any(name::endsWith)

private fun redactPrivateKeys(text: String): String {
    var match = privateKey.find(text) ?: return text
    return buildString {
        var from = 0
        while (true) {
            append(text, from, match.range.first).append(redactedValue)
            val endMarker = "-----END " + match.groupValues[1] + "-----"
            val end = text.indexOf(endMarker, match.range.last + 1)
            if (end < 0) return@buildString
            from = end + endMarker.length
            match = privateKey.find(text, from) ?: break
        }
        append(text, from, text.length)
    }
}

private fun headerEnd(text: String, start: Int, quote: Char?): Int {
    var at = start
    while (at < text.length) {
        if (text[at] == quote || quote == null && text[at] == '\n') break
        if (text[at] == '\\' && quote == '"') at++
        at++
    }
    return minOf(at, text.length)
}

/** Quoted and escaped fragments of an explicit credential belong to the same argument. */
private fun credentialEnd(text: String, start: Int): Int {
    var quote = '\u0000'
    var at = start
    while (at < text.length) {
        val ch = text[at]
        if (ch == '\\' && quote != '\'') {
            at = minOf(text.length, at + 2)
            continue
        }
        if (quote != '\u0000') {
            if (ch == quote) quote = '\u0000'
        } else when {
            ch == '\'' || ch == '"' -> quote = ch
            ch == '\u0060' || ch == '$' && text.getOrNull(at + 1) == '(' -> return text.length
            ch.isWhitespace() || ch in ";&|" -> break
        }
        at++
    }
    return at
}

// These short options identify credentials only for the named program.
private val passwordProgram = Regex("""(?<![\w./-])(?:[\w./-]*/)?(curl|sshpass|mysql|mysqldump)(?=[ \t])""")
private val passwordPrograms = setOf("curl", "sshpass", "mysql", "mysqldump")

private fun redactPasswordSwitches(text: String): String {
    var copied = 0
    val result = StringBuilder()
    var scan = 0
    while (true) {
        val match = passwordProgram.find(text, scan) ?: break
        var program = match.groupValues[1]
        scan = match.range.last + 1
        while (scan < text.length) {
            while (text.getOrNull(scan) == ' ' || text.getOrNull(scan) == '\t') scan++
            val char = text.getOrNull(scan) ?: break
            if (char.isWhitespace() || char in ";&|") break
            val tokenStart = scan
            val tokenEnd = credentialEnd(text, tokenStart)
            scan = tokenEnd
            val flag = if (char == '-') text.getOrNull(tokenStart + 1) else null
            val sensitive = if (program == "curl") flag == 'u' || flag == 'U' else flag == 'p'
            if (!sensitive) {
                val nextProgram = text.substring(tokenStart, tokenEnd).substringAfterLast('/')
                if (nextProgram in passwordPrograms) program = nextProgram
                continue
            }
            var start = tokenStart + 2
            // mysql -p alone prompts. Only its attached form supplies a password.
            if (start == tokenEnd && program in setOf("mysql", "mysqldump")) continue
            while (text.getOrNull(start) == ' ' || text.getOrNull(start) == '\t') start++
            val end = credentialEnd(text, start)
            if (start >= end) continue
            result.append(text, copied, start).append(redactedValue)
            copied = end
            scan = end
        }
    }
    if (copied == 0) return text
    return result.append(text, copied, text.length).toString()
}

private fun redactMarkers(text: String): String {
    var scan = 0
    var copied = 0
    val result = StringBuilder()
    while (true) {
        val match = credentialMarker.find(text, scan) ?: break
        scan = match.range.last + 1
        val token = match.groupValues[2]
        val name = keyName(token)
        val separator = match.groupValues[4].trim()
        val header = separator == ":" && name in headerNames
        val userOption = token == "-u" || token == "-U" || token == "--user"
        val authScheme = (name == "bearer" || name == "basic") && separator.isEmpty()
        if (!header && !authScheme && !userOption && (!credentialName(name) || separator.isEmpty() && !token.startsWith("--"))) continue
        val end = if (header && match.groupValues[3].isEmpty()) {
            headerEnd(text, scan, match.groupValues[1].firstOrNull())
        } else credentialEnd(text, scan)
        if (end <= scan) continue
        result.append(text, copied, scan).append(redactedValue)
        copied = end
        scan = end
    }
    if (copied == 0) return text
    return result.append(text, copied, text.length).toString()
}

/** Scoped to a single session. Only redacted text reaches the history or its observers. */
internal class CommandLogText(knownSecrets: Collection<String>?) {
    private var secrets = knownSecrets?.filter(String::isNotEmpty)?.distinct()

    fun close() { secrets = null }

    private fun hideKnown(raw: String): String {
        val literals = secrets ?: return redactedValue
        var mask: IntArray? = null
        for (secret in literals) {
            var from = raw.indexOf(secret)
            if (from < 0) continue
            val ranges = mask ?: IntArray(raw.length + 1).also { mask = it }
            while (from >= 0) {
                ranges[from]++
                ranges[from + secret.length]--
                from = raw.indexOf(secret, from + 1)
            }
        }
        val ranges = mask ?: return raw
        return buildString {
            var depth = 0
            for (index in raw.indices) {
                val before = depth
                depth += ranges[index]
                if (depth == 0) append(raw[index])
                else if (before == 0) append(redactedValue)
            }
        }
    }

    fun field(raw: String?): String? {
        if (raw == null || secrets == null) return null
        if (raw.length > maxSourceChars) return oversizedValue
        val urlSafe = urlUserInfo.replace(hideKnown(redactPrivateKeys(raw))) { it.groupValues[1] + redactedValue + "@" }
        return displayText(redactMarkers(redactPasswordSwitches(urlSafe)))
    }

    fun agent(raw: String?): String? = raw?.takeIf {
        it.isNotBlank() && it == it.trim() && agentName.matches(it) && !privateId.matches(it) && field(it) == it
    }

    fun command(kind: PhoneCommandKind, executable: String?, argv: List<String>, target: String?): String =
        commandPreview(kind, executable, argv, target).text

    fun commandPreview(kind: PhoneCommandKind, executable: String?, argv: List<String>, target: String?): CommandLogPreview {
        val action = kind.action
        if (action != null) return CommandLogPreview(field(target)?.let { action + " " + quoteArgument(it) } ?: action)
        if (secrets == null) return CommandLogPreview(
            "[command hidden: credential storage unavailable]", PhoneCommandNotice.CREDENTIALS_UNAVAILABLE,
        )
        if (executable == null) return CommandLogPreview("[command unavailable]", PhoneCommandNotice.COMMAND_UNAVAILABLE)
        if (argv.size > 256 || executable.length.toLong() + argv.sumOf { it.length.toLong() } > maxSourceChars) {
            return CommandLogPreview(oversizedValue, PhoneCommandNotice.INPUT_TOO_LARGE)
        }
        return CommandLogPreview(buildString {
            append(quoteArgument(requireNotNull(field(executable))))
            var maskNext = false
            val program = executable.substringAfterLast('/')
            for (arg in argv) {
                val sensitive = maskNext
                maskNext = !sensitive && (
                    arg.equals("Bearer", ignoreCase = true) || arg.equals("Basic", ignoreCase = true) ||
                    arg.startsWith("--") && '=' !in arg && credentialName(keyName(arg)) ||
                    program == "curl" && arg in setOf("-u", "-U", "--user", "--proxy-user") ||
                    program == "sshpass" && arg == "-p"
                )
                val value = when {
                    sensitive -> redactedValue
                    arg.length > 2 && (program == "curl" && (arg.startsWith("-u") || arg.startsWith("-U")) ||
                        program in setOf("sshpass", "mysql", "mysqldump") && arg.startsWith("-p")) ->
                        arg.take(2) + redactedValue
                    else -> requireNotNull(field(arg))
                }
                append(' ').append(quoteArgument(value))
            }
        })
    }
}
