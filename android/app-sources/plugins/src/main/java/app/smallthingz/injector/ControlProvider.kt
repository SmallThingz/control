package app.smallthingz.injector

import android.content.Context
import android.os.SystemClock
import app.smallthingz.mcp.provider.McpCall
import app.smallthingz.mcp.provider.McpProviderService
import app.smallthingz.mcp.provider.McpTool
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

class ControlProvider : McpProviderService() {
    override fun registeredTools(): Collection<McpTool> =
        PluginHost.standaloneControlTools(this)
}

/** Application-owned handlers; deferred callbacks never retain a Service. */
internal class ControlOperations(private val context: Context) {
    private val applicationContext get() = context
    private val cacheDir get() = context.cacheDir
    private val store by lazy { PluginStore(applicationContext) }
    private val runtime by lazy { PluginRuntime(applicationContext) }
    private val journal by lazy { context.getSharedPreferences("integration_receipts", Context.MODE_PRIVATE) }
    private var stoppedJobsCleaned = false

    fun dispatch(call: McpCall, tool: PluginTool, args: JSONObject): JSONObject? {
        call.requireAccess()
        var caller = ControlAccess.admitted(call)
        if (tool.appTool && !tool.mutates) {
            if (ControlAccess.dispatchManagement(context, caller) { true } != true) return null
            val result = ControlAppReads(applicationContext).read(tool, args)
            return ControlAccess.dispatchManagement(context, caller) { result }
        }
        val id = args.optString("plugin_id")
        if (tool == PluginTool.LIST) {
            return controlPage(store.list().sortedBy { it.manifest.id }, args) { it.publicStatus() }
                .apply { put("plugins", getJSONArray("items")); remove("items") }
        }
        if (tool == PluginTool.STATUS) {
            return PluginRuntime.readSessionStatus(id) { liveOwner ->
                val plugin = store.get(id)
                if (plugin == null) JSONObject().put("status", "not_found")
                else plugin.publicStatus(includeSource = true).apply {
                    put("operation_status", readPluginStatusDiagnostic(applicationContext, plugin, liveOwner).toJson())
                }
            }
        }
        if (tool == PluginTool.GET_INPUTS) {
            val plugin = store.get(id)
                ?: return JSONObject().put("plugin_id", id).put("status", "not_found")
            return plugin.publicInputs(args.optString("projection", "all"))
        }
        val requestId = args.getString("request_id")
        val key = sha256("${caller.key}\u0000$requestId")
        if (tool == PluginTool.RECEIPT) return getReceipt(key, requestId)

        val source = args.optString("package_url")
        val content = args.optString("zip_base64")
        val inputValues = if (tool == PluginTool.SET_INPUTS) args.getJSONObject("values") else null
        val verifyGeneration = if (tool == PluginTool.VERIFY_RESTORATION) args.getString("installation_id") else null
        val replacement = if (tool == PluginTool.REPLACE) ControlReplacement.parse(args) else null
        val local = if (tool == PluginTool.LOCAL_MIUI) LocalMiuiHandoff.parse(
            args, readStaged = { sha256 -> readLocalMiuiStage(caller, sha256) }
        ) else null
        val recovery = if (tool == PluginTool.ENABLE)
            args.optJSONObject("recovery")?.let(MiuiRefreshRecovery::parse) else null
        val payload = when {
            tool.appTool -> controlFingerprint(args)
            local != null -> local.fingerprint()
            recovery != null -> recovery.fingerprint()
            replacement != null -> replacementFingerprint(args)
            inputValues != null -> pluginInputFingerprintPayload(inputValues)
            verifyGeneration != null -> verifyGeneration
            else -> "$source\u0000$content"
        }
        val fingerprint = sha256("${tool.wireName}\u0000$id\u0000$payload")
        // Persist an unknown outcome before dispatch. A lost reply must never rerun the operation.
        val reservation = ControlAccess.dispatchManagement(context, caller) {
            synchronized(journalLock) {
                val existing = entry(key)
                if (existing != null) {
                    return@synchronized if (existing.getString("fingerprint") == fingerprint) {
                        existing
                    } else receipt(requestId, "conflict")
                }
                // Only new effects wait for startup cleanup. Inspection and existing receipts
                // remain readable when cleanup storage is unavailable; neither resumes work.
                if (!stoppedJobsCleaned) {
                    cleanStoppedJobs()
                    stoppedJobsCleaned = true
                }
                val record = JSONObject().put("fingerprint", fingerprint).put("local_miui", local != null)
                    .put("runtime", tool.runtimeEvent != null || tool == PluginTool.SET_INPUTS || verifyGeneration != null || tool in setOf(PluginTool.RESET_INPUTS, PluginTool.RESTORE_CHANGES))
                    .put("reply", receipt(requestId, "unknown", id.takeIf { it.isNotEmpty() }))
                val job = ControlJobAuthorization.capture(context, call, key)
                record.put("sdk_job_reference", job.reference)
                caller = caller.copy(authorization = job)
                // Persist before dispatch, even if the synchronous operation outlasts the RPC.
                try {
                    check(journal.edit().putString(key, record.toString()).commit())
                } catch (failure: Exception) {
                    // No effect was queued. Keep the unknown reservation; release only this capture.
                    try { job.release() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
                    throw failure
                }
                JSONObject()
            }
        } ?: return null
        if (reservation.has("reply")) return currentReceipt(key, reservation)
        if (reservation.length() != 0) return reservation

        var handedOff = false
        try {
            if (tool.appTool) {
                fun save(result: JSONObject): JSONObject {
                    result.put("request_id", requestId)
                    val saved = if (tool == PluginTool.SET_THEME) completeTheme(key, result) else complete(key, result)
                    // pending_user still owns the permission ticket until consumed or expired.
                    if (result.optString("status") != "pending_user") finishDeferred(key)
                    return saved
                }
                return try {
                    val result = ControlAppMutations(applicationContext).mutate(tool, args, caller, key,
                        { worker.execute { finishDeferred(key) } }) { completed ->
                        // Android callbacks may arrive on main. Save outcomes and retire references
                        // on the receipt worker even after the RPC has expired or been revoked.
                        worker.execute {
                            try { save(completed) }
                            catch (error: Exception) {
                                android.util.Log.e("InjectorControl", "Mutation receipt could not be saved", error)
                            } finally { finishDeferred(key) }
                        }
                    }
                    handedOff = result == null || result.optString("status") == "pending_user"
                    if (result == null) getReceipt(key, requestId) else save(result)
                } catch (_: PluginInstallCancelled) {
                    save(receipt(requestId, "cancelled"))
                } catch (error: Exception) {
                    // A write may already have committed. Preserve the reservation; do not retry it.
                    if (!handedOff) finishDeferred(key)
                    getReceipt(key, requestId).withReceiptMessage(error.message ?: "Outcome unconfirmed")
                }
            }

            if (replacement != null || local != null) {
                val control = replacementControl(caller)
                val result = replaceControlPackage(requestId, id, control, unknown = {
                    if (local != null) receipt(requestId, "unknown", id) else getReceipt(key, requestId)
                }) {
                    if (local != null) runtime.replaceLocalMiui(local, key, control)
                    else PluginCatalog(applicationContext).replaceFromControl(checkNotNull(replacement), control)
                }
                if (local != null && result.optString("status") == "unknown") return getReceipt(key, requestId)
                val saved = complete(key, result)
                return if (saved.optString("status") == "cancelled") null else saved
            }

            if (verifyGeneration != null) {
                val result = ControlAccess.dispatchManagement(context, caller) {
                    runtime.verifyRestoration(id, verifyGeneration, key).publicReceipt(requestId)
                }
                if (result == null) complete(key, receipt(requestId, "cancelled", id))
                return result
            }

            if (inputValues != null) {
                val result = ControlAccess.dispatchManagement(context, caller) {
                    complete(key, savePluginInputs(id, requestId, key, inputValues))
                }
                if (result == null) complete(key, receipt(requestId, "cancelled", id))
                return result
            }

            if (recovery != null) {
                val result = ControlAccess.dispatchManagement(context, caller) {
                    runtime.recoverMiuiRefresh(recovery, key) { builder ->
                        ControlAccess.dispatchManagement(context, caller) { PluginProcess.start(builder) }
                            ?: throw PluginInstallCancelled()
                    }.publicReceipt(requestId)
                }
                if (result == null) complete(key, receipt(requestId, "cancelled", id))
                return result
            }

            val event = tool.runtimeEvent
            if (event != null) {
                // Waiting for main while holding the management lock can block consent or revocation.
                val needsActivity = event != "disable" && runCatching { store.get(id)?.manifest?.usesSessionWindow() == true }
                    .getOrDefault(false)
                val activity = if (needsActivity) PluginHost.visibleSessionActivity(context) else null
                val result = ControlAccess.dispatchManagement(context, caller) {
                    val installed = try {
                        requireNotNull(store.get(id)).also { runtime.approveInstallation(id, it.installationId) }
                    } catch (_: Exception) {
                        return@dispatchManagement complete(key, receipt(requestId, "failed", id))
                    }
                    try {
                        val result = if (activity != null && installed.manifest.usesSessionWindow())
                            runtime.executeForeground(activity, id, event, key, installed.installationId)
                        else runtime.execute(id, event, key, installed.installationId)
                        result.publicReceipt(requestId)
                    } catch (_: Exception) {
                        getReceipt(key, requestId)
                    }
                }
                if (result == null) complete(key, receipt(requestId, "cancelled", id))
                return result
            }
            val archive = if (tool == PluginTool.INSTALL) {
                try {
                    stagePackage(source, content)
                } catch (_: Exception) {
                    return complete(key, receipt(requestId, "failed"))
                }
            } else null
            try {
                if (archive != null) {
                    val result = installControlPackage(store, archive, requestId,
                        authorize = { publish -> ControlAccess.dispatchManagement(context, caller, publish) },
                        unknown = { getReceipt(key, requestId) })
                    val saved = complete(key, result)
                    return if (result.optString("status") == "cancelled") null else saved
                }
                val result = ControlAccess.dispatchManagement(context, caller) {
                    val result = try {
                        runtime.remove(id)
                        receipt(requestId, "succeeded", id)
                    } catch (_: ControllerRemovalBlocked) {
                        receipt(requestId, "failed", id)
                    } catch (_: Exception) {
                        getReceipt(key, requestId)
                    }
                    complete(key, result)
                }
                if (result == null) complete(key, receipt(requestId, "cancelled", id.takeIf { it.isNotEmpty() }))
                return result
            } finally {
                archive?.delete()
            }
        } finally {
            if (!handedOff) finishDeferred(key)
        }
    }

    private fun PluginManifest.usesSessionWindow() = runtime == "native" || session != null

    private fun savePluginInputs(id: String, requestId: String, key: String, values: JSONObject): JSONObject {
        val plugin = store.get(id) ?: return receipt(requestId, "not_found", id)
        return try {
            runtime.configureInputs(id, plugin.installationId,
                values.keys().asSequence().associateWith { values.get(it) }, key).publicReceipt(requestId)
        } catch (invalid: PluginInputValidationException) {
            receipt(requestId, "failed", id).put("input_id", invalid.inputId)
        } catch (_: Exception) {
            getReceipt(key, requestId)
        }
    }

    private fun PluginReceipt.publicReceipt(requestId: String): JSONObject {
        val publicStatus = when (status) {
            "success" -> "succeeded"
            "fail" -> "failed"
            else -> status
        }
        return receipt(requestId, publicStatus, id).put("event", event).withReceiptMessage(message)
    }

    private fun receipt(requestId: String, status: String, id: String? = null) = JSONObject()
        .put("request_id", requestId).put("status", status).also { if (id != null) it.put("plugin_id", id) }

    private fun entry(key: String) = themeReceiptWrite.read(key) { journal.getString(key, null) }?.let { JSONObject(it) }

    private fun completeTheme(key: String, result: JSONObject): JSONObject = synchronized(journalLock) {
        val original = checkNotNull(entry(key))
        val updated = JSONObject(original.toString()).put("reply", result)
        if (themeReceiptWrite.save(key, original.toString(), updated.toString()) {
            journal.edit().putString(key, it).commit()
        }) result else {
            android.util.Log.e("InjectorControl", "Theme receipt persistence was not confirmed")
            original.getJSONObject("reply")
        }
    }

    private fun readLocalMiuiStage(caller: ControlAccess.Caller, sha256: String): ByteArray =
        requireNotNull(ControlAccess.dispatchManagement(context, caller) {
            LocalMiuiStagedZip.read(cacheDir, sha256)
        }) { "Plugin management approval required" }

    private fun replacementControl(caller: ControlAccess.Caller) = CatalogReplacementControl { action ->
        ControlAccess.dispatchManagement(context, caller) { action(); true } == true
    }

    private fun currentReceipt(key: String, record: JSONObject): JSONObject {
        val saved = record.getJSONObject("reply")
        // Inspection is app-authorized, not a new authorization to repair an old effect.
        return if (record.getBoolean("runtime")) {
            runtime.status(key)?.publicReceipt(saved.getString("request_id")) ?: saved
        } else saved
    }

    private fun getReceipt(key: String, requestId: String): JSONObject {
        val record = synchronized(journalLock) { entry(key) } ?: return receipt(requestId, "not_found")
        return currentReceipt(key, record)
    }

    /** Runtime-owned commands retire only after their own durable terminal outcome. */
    private fun finishDeferred(key: String): Boolean =
        if (ControlRuntimeJobs.runtimeOwned(context, key))
            ControlRuntimeJobs.settled(context, key, runtime.status(key)?.status)
        else ControlRuntimeJobs.finishApp(context, key)

    /** Called once on the SDK worker before new admission, never concurrently with live jobs. */
    private fun cleanStoppedJobs() = synchronized(journalLock) {
        journal.all.keys.forEach { key ->
            val record = entry(key) ?: return@forEach
            if (record.has("sdk_job_reference") && !record.optBoolean("sdk_runtime_owned")) check(finishDeferred(key)) {
                "Previous job authorization cleanup is unavailable"
            }
        }
    }

    private fun complete(key: String, result: JSONObject, fingerprint: String? = null): JSONObject = synchronized(journalLock) {
        val original = checkNotNull(entry(key))
        val prior = original.getJSONObject("reply")
        if (fingerprint != null && (!original.optBoolean("local_miui") || original.getString("fingerprint") != fingerprint))
            return@synchronized receipt(result.getString("request_id"), "conflict")
        if (original.optBoolean("local_miui") && prior.getString("status") != "unknown") return@synchronized prior
        val updated = JSONObject(original.toString()).put("reply", result)
        if (journal.edit().putString(key, updated.toString()).commit()) return@synchronized result
        journal.edit().putString(key, original.toString()).apply()
        original.getJSONObject("reply")
    }

    private fun stagePackage(source: String, content: String): File {
        val archive = File.createTempFile("integration", ".zip", cacheDir)
        try {
            archive.outputStream().use { output ->
                if (source.isEmpty()) {
                    output.write(Base64.getDecoder().decode(content))
                } else {
                    downloadPackage(URI(source), output)
                }
            }
            return archive
        } catch (error: Exception) {
            archive.delete()
            throw error
        }
    }

    private fun downloadPackage(source: URI, output: OutputStream) {
        val deadline = SystemClock.elapsedRealtime() + 30_000
        var uri = source
        repeat(6) {
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrEmpty() &&
                uri.userInfo == null && uri.fragment == null)
            val remaining = deadline - SystemClock.elapsedRealtime()
            check(remaining > 0)
            val timeout = minOf(10_000L, remaining).toInt()
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = timeout
                connection.readTimeout = timeout
                when (connection.responseCode) {
                    200 -> {
                        val bounded = object : FilterInputStream(connection.inputStream) {
                            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                                check(SystemClock.elapsedRealtime() < deadline)
                                return super.read(bytes, offset, length)
                            }
                        }
                        bounded.use { PluginStore.boundedCopy(it, output, PluginStore.ARCHIVE_LIMIT) }
                        return
                    }
                    301, 302, 303, 307, 308 -> uri = uri.resolve(requireNotNull(connection.getHeaderField("Location")))
                    else -> error("Package download failed")
                }
            } finally {
                connection.disconnect()
            }
        }
        error("Too many package redirects")
    }

    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private companion object {
        val worker = idleUiExecutor { task -> Thread(task, "injector-receipts") }
        val journalLock = ControlRuntimeJobs.journalLock
        val themeReceiptWrite = ControlRuntimeJobs.receiptWrites
    }
}

internal fun InstalledPlugin.publicStatus(includeSource: Boolean = false) = JSONObject()
    .put("plugin_id", manifest.id).put("installation_id", installationId)
    .put("name", manifest.name).put("version", manifest.version)
    .put("backend", manifest.backend).put("runtime", manifest.runtime).put("enabled", enabled)
    .put("has_run_hook", manifest.hooks.run != null).apply {
        if (includeSource) {
            sourcePin?.let { put("source_pin", it.toJson()) }
            localProvenance?.let {
                put("local_provenance", JSONObject().put("sha256", it.sha256)
                    .put("source_commit", it.sourceCommit).put("predecessor_sha256", it.predecessorSha256)
                    .put("predecessor_generation", it.predecessorGeneration))
            }
        }
    }

/** Only a proven pre-publication rejection is terminal; uncertain outcomes retain their journal entry. */
internal fun installControlPackage(store: PluginStore, archive: File, requestId: String,
    authorize: (() -> InstalledPlugin) -> InstalledPlugin?, unknown: () -> JSONObject,
): JSONObject {
    fun reply(status: String) = JSONObject().put("request_id", requestId).put("status", status)
    val input = try { archive.inputStream() } catch (_: Exception) { return reply("failed") }
    return try {
        val installed = input.use { store.installFromControl(it, authorize = authorize) }
        reply("succeeded").put("plugin_id", installed.manifest.id)
    } catch (_: PluginInstallCancelled) {
        reply("cancelled")
    } catch (_: PluginInstallRejected) {
        reply("failed")
    } catch (_: Exception) {
        unknown()
    }
}
