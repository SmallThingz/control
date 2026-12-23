package app.smallthingz.injector

import android.content.Context
import app.smallthingz.mcp.provider.McpProviderService
import org.json.JSONObject

/** Distinguishes SDK command admission from unrelated Android/plugin permission failures. */
internal class ControlCommandRevoked(cause: SecurityException? = null) :
    SecurityException("Original integration authorization is no longer live", cause)

/** Pure receipt lifecycle. The supplied check/release always address the captured SDK reference. */
internal class ControlRuntimeJobReceipts(
    private val lock: Any,
    private val read: (String) -> JSONObject?,
    private val write: (String, JSONObject, JSONObject) -> Boolean,
    private val check: (String, String) -> Unit,
    private val release: (String, String) -> Unit,
) {
    private fun reference(record: JSONObject): String {
        if (record.optBoolean("sdk_job_finished") || !record.has("sdk_job_reference"))
            throw ControlCommandRevoked()
        return record.getString("sdk_job_reference").also { require(it.isNotEmpty()) }
    }

    fun requireEffect(key: String) {
        val ref = synchronized(lock) { read(key)?.let(::reference) } ?: return
        try { check(key, ref) } catch (revoked: SecurityException) { throw ControlCommandRevoked(revoked) }
    }

    /** Before runtime reservation/enqueue. A plain app-owned key has no integration receipt. */
    fun claimRuntime(key: String) = synchronized(lock) {
        val record = read(key) ?: return@synchronized
        check(key, reference(record))
        if (!record.optBoolean("sdk_runtime_owned")) {
            val updated = JSONObject(record.toString()).put("sdk_runtime_owned", true)
            kotlin.check(write(key, record, updated)) { "Could not save runtime job ownership" }
        }
    }

    /** Bookkeeping is unconditional: revocation never prevents recording or retiring an outcome. */
    fun finish(key: String, appOnly: Boolean = false): Boolean = synchronized(lock) {
        val record = read(key) ?: return@synchronized true
        if (appOnly && record.optBoolean("sdk_runtime_owned")) return@synchronized true
        if (!record.has("sdk_job_reference")) return@synchronized true
        val finished = JSONObject(record.toString()).put("sdk_job_finished", true)
        if (!write(key, record, finished)) return@synchronized false
        // On either failure the exact reference remains durable for idempotent cleanup.
        release(key, finished.getString("sdk_job_reference"))
        val cleaned = JSONObject(finished.toString()).apply { remove("sdk_job_reference") }
        write(key, finished, cleaned)
    }

    fun runtimeOwned(key: String): Boolean = synchronized(lock) { read(key)?.optBoolean("sdk_runtime_owned") == true }

    fun reconcile(key: String, runtimeStatus: String?): Boolean {
        if (!runtimeOwned(key) || runtimeStatus in setOf("running", "waiting")) return true
        return finish(key)
    }
}

/** One journal lock shared with provider writes; never resolves current grants or calls runtime. */
internal object ControlRuntimeJobs {
    val journalLock = Any()
    val receiptWrites = ControlThemeReceiptWrite()
    private val cleanup = idleUiExecutor { task -> Thread(task, "injector-job-cleanup") }

    private fun store(context: Context): ControlRuntimeJobReceipts {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("integration_receipts", Context.MODE_PRIVATE)
        return ControlRuntimeJobReceipts(journalLock,
            read = { key -> receiptWrites.read(key) { prefs.getString(key, null) }?.let(::JSONObject) },
            write = { key, original, updated ->
                receiptWrites.save(key, original.toString(), updated.toString()) {
                    prefs.edit().putString(key, it).commit()
                }
            },
            check = { key, ref -> McpProviderService.requireJobAccess(app, ControlProvider::class.java, key, ref) },
            release = { key, ref -> McpProviderService.releaseJobAccess(app, ControlProvider::class.java, key, ref) })
    }

    fun requireEffect(context: Context, key: String) = store(context).requireEffect(key)
    fun claim(context: Context, key: String) = store(context).claimRuntime(key)
    fun runtimeOwned(context: Context, key: String) = store(context).runtimeOwned(key)
    fun settled(context: Context, key: String, status: String?): Boolean =
        try { store(context).reconcile(key, status) } catch (failure: Exception) { report(failure); false }

    fun finishApp(context: Context, key: String): Boolean = try { store(context).finish(key, appOnly = true) }
        catch (failure: Exception) { report(failure); false }

    fun completed(context: Context, key: String, status: String) {
        if (status in setOf("running", "waiting")) return
        val app = context.applicationContext
        try { cleanup.execute {
            try { store(app).reconcile(key, status) } catch (failure: Exception) { report(failure) }
        } } catch (failure: RuntimeException) { report(failure) }
    }

    /** Runtime supplies post-open states, so interrupted running work is already unknown. */
    fun reconcile(context: Context, states: Map<String, String>) {
        val app = context.applicationContext
        val keys = try { synchronized(journalLock) {
            app.getSharedPreferences("integration_receipts", Context.MODE_PRIVATE).all.keys.toList()
        } } catch (failure: Exception) { report(failure); return }
        keys.forEach { key ->
            try { store(app).reconcile(key, states[key]) } catch (failure: Exception) { report(failure) }
        }
    }

    private fun report(failure: Exception) {
        android.util.Log.w("InjectorControl", "Job reference cleanup remains pending", failure)
    }
}

/** Publishing durable ACK evidence is bookkeeping; an unperformed local edit is a new effect. */
internal fun publishControlCommandInputs(acknowledged: Boolean, requireAccess: () -> Unit, publish: () -> Unit) {
    if (!acknowledged) requireAccess()
    publish()
}
