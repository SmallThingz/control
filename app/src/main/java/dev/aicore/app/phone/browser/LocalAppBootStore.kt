package dev.aicore.app.phone.browser

import android.content.Context
import android.util.AtomicFile
import dev.aicore.app.phone.readControlBytes
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

internal data class LocalAppBootApproval(val id: String, val origin: String, val digest: String) {
    companion object {
        fun from(app: BrowserApp): LocalAppBootApproval? {
            val script = app.startScript ?: return null
            if (!app.bootAutostart) return null
            return LocalAppBootApproval(app.id, app.originId, backendApproval(script, app.backendPort))
        }
    }
}

/** Credential-protected, shared by the isolated viewer and the main-process service. */
internal class LocalAppBootStore(directory: File) {
    constructor(context: Context) : this(context.applicationContext.noBackupFilesDir)

    private val record = AtomicFile(File(directory, "browser-app-boot"))
    private val lockFile = File(directory, "browser-app-boot.lock")
    private data class State(
        val approvals: List<LocalAppBootApproval> = emptyList(),
        val boot: Int = -1,
        val reserved: Map<String, String> = emptyMap(),
    )

    fun approvals(): List<LocalAppBootApproval> = locked { it.approvals }

    fun approve(approval: LocalAppBootApproval): Boolean = locked { state ->
        val approvals = state.approvals.filterNot { it.id == approval.id || it.origin == approval.origin }
        if (approvals.size >= MAX_APPROVALS) return@locked false
        write(state.copy(approvals = approvals + approval))
        true
    }

    fun revoke(expected: LocalAppBootApproval): Boolean = locked { state ->
        if (expected !in state.approvals) return@locked false
        write(state.copy(approvals = state.approvals - expected))
        true
    }

    /** Persist before dispatch. A failed handoff or process loss never releases this boot's slot. */
    fun reserve(approval: LocalAppBootApproval, boot: Int): String? = locked { state ->
        if (boot < 0 || boot < state.boot || approval !in state.approvals) return@locked null
        val reserved = if (boot == state.boot) state.reserved else emptyMap()
        if (approval.origin in reserved || reserved.size >= BrowserAppStore.MAX_APPS) return@locked null
        val token = UUID.randomUUID().toString()
        write(state.copy(boot = boot, reserved = reserved + (approval.origin to token)))
        token
    }

    /** Only the owner that knows it never called the launcher may release its exact reservation. */
    fun releaseBeforeDispatch(origin: String, boot: Int, token: String): Boolean = locked { state ->
        if (boot != state.boot || token.isEmpty() || state.reserved[origin] != token) return@locked false
        write(state.copy(reserved = state.reserved - origin))
        true
    }

    private fun <T> locked(block: (State) -> T): T = synchronized(processLock) {
        RandomAccessFile(lockFile, "rw").use { file ->
            file.channel.lock().use { block(read()) }
        }
    }

    private fun read(): State {
        val json = try {
            record.openRead().use { JSONObject(readControlBytes(it, 16_384).decodeToString()) }
        } catch (_: FileNotFoundException) {
            check(Files.notExists(record.baseFile.toPath(), NOFOLLOW_LINKS) &&
                Files.notExists(File(record.baseFile.path + ".bak").toPath(), NOFOLLOW_LINKS))
            return State()
        }
        val entries = json.getJSONArray("approvals")
        val reservations = json.getJSONArray("reserved")
        require(entries.length() <= MAX_APPROVALS && reservations.length() <= BrowserAppStore.MAX_APPS)
        val approvals = List(entries.length()) { i ->
            val entry = entries.getJSONObject(i)
            LocalAppBootApproval(entry.getString("id"), entry.getString("origin"), entry.getString("digest"))
        }
        val boot = json.getInt("boot")
        require(boot >= -1)
        val reserved = (0 until reservations.length()).associate { index ->
            val entry = reservations.getJSONObject(index)
            entry.getString("origin") to entry.getString("token").also { require(it.isNotEmpty()) }
        }
        return State(approvals, boot, reserved)
    }

    private fun write(state: State) {
        val approvals = JSONArray()
        state.approvals.forEach { approval ->
            approvals.put(JSONObject().put("id", approval.id).put("origin", approval.origin).put("digest", approval.digest))
        }
        val reserved = JSONArray()
        state.reserved.forEach { (origin, token) ->
            reserved.put(JSONObject().put("origin", origin).put("token", token))
        }
        val json = JSONObject().put("approvals", approvals).put("boot", state.boot).put("reserved", reserved)
        val output = record.startWrite()
        try {
            output.write(json.toString().toByteArray())
            output.fd.sync()
            record.finishWrite(output)
        } catch (failure: Throwable) {
            record.failWrite(output)
            throw failure
        }
        // AtomicFile can log a failed rename instead of throwing it.
        check(read() == state) { "Local App boot state was not committed" }
    }

    companion object {
        const val MAX_APPROVALS = 8
        const val ACTION_REVOKED = "dev.aicore.app.browser.BOOT_APPROVAL_REVOKED"
        const val EXTRA_ORIGIN = "origin"
        private val processLock = Any()
    }
}
