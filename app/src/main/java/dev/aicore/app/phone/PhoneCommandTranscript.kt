package dev.aicore.app.phone

import android.os.Handler
import android.os.Looper

internal enum class PhoneCommandPhase {
    QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED, DENIED, UNAVAILABLE, NEEDS_USER, UNKNOWN;

    val terminal get() = this != QUEUED && this != RUNNING
}

internal data class PhoneCommandEntry(
    val id: Long,
    val mode: String,
    val summary: String,
    val phase: PhoneCommandPhase,
    val exitCode: Int? = null,
    val signal: Int? = null,
)

/** Ordered rows and their omission count from the same point in the session. */
internal class PhoneCommandSnapshot(source: Collection<PhoneCommandEntry>, val omittedCount: Long) :
    AbstractList<PhoneCommandEntry>() {
    private val entries = ArrayList(source)
    override val size: Int get() = entries.size
    override fun get(index: Int): PhoneCommandEntry = entries[index]
}

/** The live, local transcript for the admitted phone session. */
internal object PhoneCommandTranscript {
    private val main = Handler(Looper.getMainLooper())
    private val history = PhoneCommandHistory { deliver -> main.post { deliver() } }

    fun startSession(): PhoneCommandRecorder = history.startSession()
    fun snapshot(): PhoneCommandSnapshot = history.snapshot()

    fun observe(listener: (PhoneCommandSnapshot) -> Unit): AutoCloseable {
        check(Looper.myLooper() === Looper.getMainLooper())
        return history.observe(listener)
    }
}

internal class PhoneCommandRecorder(private val history: PhoneCommandHistory) : AutoCloseable {
    fun begin(mode: String?, operation: String, executable: String? = null, argv: List<String> = emptyList()): Long? =
        history.begin(this, mode, operation, executable, argv)

    fun update(id: Long?, phase: PhoneCommandPhase, exitCode: Int? = null, signal: Int? = null) =
        history.update(this, id, phase, exitCode, signal)

    override fun close() = history.endSession(this)
}

/** Producers may run on any thread. enqueueMain must enqueue work on the observer's thread. */
internal class PhoneCommandHistory(
    private val capacity: Int = 100,
    private val enqueueMain: (() -> Unit) -> Unit,
) {
    private class Observer(listener: (PhoneCommandSnapshot) -> Unit) {
        var lastRevision = -1L
        @Volatile var deliver: ((PhoneCommandSnapshot) -> Unit)? = listener
    }

    private val rows = linkedMapOf<Long, PhoneCommandEntry>()
    private val observers = mutableSetOf<Observer>()
    private var owner: PhoneCommandRecorder? = null
    private var nextId = 0L
    private var omittedCount = 0L
    private var revision = 0L
    private var deliveryPosted = false

    init { require(capacity > 0) }

    @Synchronized fun startSession(): PhoneCommandRecorder {
        val recorder = PhoneCommandRecorder(this)
        owner = recorder
        clearRows()
        return recorder
    }

    @Synchronized fun endSession(recorder: PhoneCommandRecorder) {
        if (owner !== recorder) return
        owner = null
        var unfinished = false
        for (entry in rows.entries) {
            if (!entry.value.phase.terminal) {
                entry.setValue(entry.value.copy(phase = PhoneCommandPhase.UNKNOWN))
                unfinished = true
            }
        }
        if (unfinished) changed()
    }

    private fun clearRows() {
        if (rows.isEmpty() && omittedCount == 0L) return
        rows.clear()
        omittedCount = 0L
        changed()
    }

    @Synchronized fun begin(
        recorder: PhoneCommandRecorder,
        mode: String?,
        operation: String,
        executable: String?,
        argv: List<String>,
    ): Long? {
        if (owner !== recorder) return null
        val summary = commandSummary(operation, executable, argv) ?: return null
        val id = ++nextId
        val label = when (mode) {
            "android" -> "android"
            "termux" -> "termux"
            "shizuku" -> "shizuku"
            "root" -> "root"
            else -> "control"
        }
        if (rows.size == capacity) {
            rows.remove(rows.keys.first())
            omittedCount++
        }
        rows[id] = PhoneCommandEntry(id, label, summary, PhoneCommandPhase.QUEUED)
        changed()
        return id
    }

    @Synchronized fun update(recorder: PhoneCommandRecorder, id: Long?, phase: PhoneCommandPhase, exitCode: Int?, signal: Int?) {
        if (owner !== recorder || id == null) return
        val row = rows[id] ?: return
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
        changed()
    }

    @Synchronized fun snapshot(): PhoneCommandSnapshot = PhoneCommandSnapshot(rows.values, omittedCount)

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

private fun commandSummary(operation: String, executable: String?, argv: List<String>): String? = when (operation) {
    "shell_exec", "process_start" -> executableSummary(executable, argv)
    "file_cd", "cd" -> "Change directory"
    "file_read", "read" -> "Read file"
    "file_write", "write" -> "Write file"
    "file_patch", "patch" -> "Patch file"
    "mcp_call" -> "Call MCP tool"
    else -> null
}

// Display only words from a fixed vocabulary. Paths, unknown binaries, positional data,
// shell source and the remainder after an unrecognized argument never enter a row.
private val subcommands = mapOf(
    "git" to setOf("status", "diff", "log", "show", "add", "commit", "checkout", "switch", "branch", "fetch", "pull", "push"),
    "cargo" to setOf("test", "check", "build", "clippy", "fmt"),
    "adb" to setOf("devices", "get-state", "shell"),
    "pm" to setOf("list", "path"),
)
private val safeProgramArguments = mapOf(
    "git" to setOf("--short", "--branch", "--stat", "--name-only", "--oneline"),
    "cargo" to setOf("--release", "--workspace", "--locked", "--offline", "--all-targets"),
    "ls" to setOf("-a", "-l", "-h", "-la", "-al", "-lh", "-lah", "-alh"),
    "sh" to setOf("-c", "-lc", "-l"),
    "bash" to setOf("-c", "-lc", "-l"),
    "dash" to setOf("-c", "-lc", "-l"),
    "zsh" to setOf("-c", "-lc", "-l"),
    "python" to setOf("-c", "-m", "-V"),
    "python3" to setOf("-c", "-m", "-V"),
    "node" to setOf("-e", "--eval", "-v"),
    "uname" to setOf("-a", "-m", "-r"),
    "id" to setOf("-u", "-g"),
    "date" to setOf("-u"),
    "df" to setOf("-h"),
    "du" to setOf("-h", "-s", "-sh"),
)
private val basicPrograms = setOf("pwd", "whoami", "cat", "cp", "mv", "rm", "mkdir", "touch", "stat",
    "find", "rg", "grep", "head", "tail", "echo", "printf", "env", "sed", "awk", "curl", "chmod",
    "ps", "am", "cmd", "dumpsys", "settings", "getprop", "termux-info", "java", "gradle", "true", "false", "sleep")
private val interpreters = setOf("sh", "bash", "dash", "zsh", "python", "python3", "node")
private val payloadOptions = setOf("-c", "-lc", "-m", "-e", "--eval")

private fun executableSummary(executable: String?, argv: List<String>): String {
    val name = executable?.takeIf { it.length in 1..4096 }?.substringAfterLast('/') ?: return "Run command"
    val arguments = safeProgramArguments[name]
    val verbs = subcommands[name]
    if (arguments == null && verbs == null && name !in basicPrograms) return "Run command"
    val label = StringBuilder(name)
    var shown = 0
    val first = argv.firstOrNull()
    if (first != null && first.length <= 16 && verbs?.contains(first) == true) {
        label.append(' ').append(first)
        shown++
        if (name == "pm" && first == "list" && argv.getOrNull(1) == "packages") {
            label.append(" packages")
            shown++
        }
    }
    while (shown < minOf(3, argv.size)) {
        val word = argv[shown]
        if (word.length > 16 || arguments?.contains(word) != true) break
        label.append(' ').append(word)
        shown++
        if (name in interpreters && word in payloadOptions) break
    }
    if (shown < argv.size) label.append(" …")
    return label.toString()
}
