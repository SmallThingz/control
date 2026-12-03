package app.smallthingz.injector

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.SystemClock
import java.util.Locale
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.json.JSONArray
import org.json.JSONObject

/** Shared by the application list and detail read. Selection is saved intent, never a backend claim. */
internal fun controlApplicationDetailsItem(
    app: SelectableApplication,
    filter: String,
    savedSelection: Set<String>?,
    sessionUnavailable: ApplicationUnavailableReason? = null,
): JSONObject {
    val shared = app.sharedPackages.sorted().take(16).toMutableList()
    while (JSONArray(shared).toString().toByteArray(Charsets.UTF_8).size > 1536) shared.removeAt(shared.lastIndex)
    val reason = coreApplicationUnavailableReason(app, filter) ?: sessionUnavailable
    return JSONObject().put("package_name", app.packageName).put("name", detailText(app.label, 256))
        .put("name_truncated", detailText(app.label, 256) != app.label)
        .put("uid", app.uid).put("system", app.system)
        .put("shared_packages", JSONArray(shared)).put("shared_package_count", app.sharedPackages.size)
        .put("shared_packages_truncated", shared.size != app.sharedPackages.size)
        .put("selected", savedSelection?.let { selected -> app.sharedPackages.any(selected::contains) } ?: JSONObject.NULL)
        .put("selection_source", "saved_inputs")
        .put("unavailable_reason", reason?.message?.let { detailText(it, 1024) } ?: JSONObject.NULL)
}

/** Injectable reads keep tests independent of Android services. Implementations must not retain a UI context. */
internal interface ControlApplicationDetailsSource {
    fun plugin(id: String): InstalledPlugin?
    fun runtime(id: String): PluginRuntimeState?
    fun inputs(plugin: InstalledPlugin): Map<String, Any>
    fun catalog(filter: String): ApplicationCatalogState
    fun declarations(packageName: String, uid: Int): Deferred<SensorApplicationDetailsResult>
}

internal fun controlApplicationDetailsSource(context: Context): ControlApplicationDetailsSource =
    ApplicationDetailsSource(context.applicationContext)

private class ApplicationDetailsSource(private val application: Context) : ControlApplicationDetailsSource {
    private val store by lazy { PluginStore(application) }
    override fun plugin(id: String) = store.get(id)
    override fun runtime(id: String) = store.get(id)?.let { readControlApplicationState(application, it) }
    override fun inputs(plugin: InstalledPlugin) = PluginInputs.loadValues(plugin)
    override fun catalog(filter: String) = InstalledApplicationCatalog.snapshot(application, filter, refresh = false)
    override fun declarations(packageName: String, uid: Int) = SensorApplicationDetailsReader.read(application, packageName, uid)
}

/** Existing journal only: no runtime initialization, migration, recovery, enablement repair or grants. */
internal fun readControlApplicationState(context: Context, plugin: InstalledPlugin): PluginRuntimeState? = try {
    SQLiteDatabase.openDatabase(context.applicationContext.getDatabasePath("plugin-receipts.db").path, null,
        SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
        { _ -> /* A read must not let Android's corruption handler delete the journal. */ }
    ).use { db ->
        db.rawQuery("""SELECT key,id,event,status,revision,generation,
            (SELECT COALESCE(MAX(revision),0) FROM receipts WHERE id=?1 AND event='configure' AND status='success')
            FROM receipts WHERE id=?1 ORDER BY CASE WHEN status IN ('running','waiting') THEN 0 ELSE 1 END,
            revision DESC,rowid DESC LIMIT 1""", arrayOf(plugin.manifest.id)).use { rows ->
            val found = rows.moveToFirst()
            val receipt = if (found) PluginReceipt(rows.getString(0), rows.getString(1), rows.getString(2),
                rows.getString(3), "", rows.getLong(4), rows.getString(5)) else null
            PluginRuntimeState(plugin.manifest.id, plugin.installationId, plugin.enabled, receipt,
                inputRevision = if (found) rows.getLong(6) else 0, refreshSuppressed = plugin.refreshSuppressed)
        }
    }
} catch (_: SQLiteException) {
    null
} catch (_: SecurityException) {
    null
}

/** A guarded saved-input snapshot, not pending UI intent or proof of an effective restriction. */
internal data class ControlApplicationSettingsProjection(
    val installationId: String,
    val settingsRevision: Long?,
    val savedSelection: Set<String>?,
    val sessionUnavailable: ApplicationUnavailableReason?,
    /** ready includes unreadable/racing inputs; unavailable means history could not be read. */
    val status: String = "ready",
)

internal fun readControlApplicationSettings(
    context: Context, plugin: InstalledPlugin, input: PluginInput,
): ControlApplicationSettingsProjection = readControlApplicationSettings(controlApplicationDetailsSource(context), plugin, input)

/**
 * Both list and detail use this read-only settings guard. [betweenSnapshots] optionally includes
 * catalog inspection in the revision window. Callers must discard a conflict and keep a null
 * selection unknown; [controlApplicationDetailsItem] applies shared-UID selection and core gates.
 */
internal fun readControlApplicationSettings(
    source: ControlApplicationDetailsSource,
    plugin: InstalledPlugin,
    input: PluginInput,
    betweenSnapshots: () -> Unit = {},
): ControlApplicationSettingsProjection {
    require(input.type == PluginInputType.APPLICATIONS && plugin.manifest.ui?.inputs?.contains(input) == true)
    val id = plugin.manifest.id
    fun conflict(current: InstalledPlugin?) = ControlApplicationSettingsProjection(plugin.installationId, null, null,
        applicationSessionUnavailableReason(PluginDetailState(installed = current, removed = current == null),
            plugin.installationId), "conflict")
    fun unavailable() = ControlApplicationSettingsProjection(plugin.installationId, null, null,
        ApplicationUnavailableReason("Saved selection could not be verified because the plugin history is unavailable."), "unavailable")
    fun generationCheck(): ControlApplicationSettingsProjection? {
        val current = source.plugin(id)
        return if (current?.installationId != plugin.installationId) conflict(current) else null
    }
    generationCheck()?.let { return it }
    val before = source.runtime(id) ?: return generationCheck() ?: unavailable()
    if (before.installationId != plugin.installationId) return conflict(source.plugin(id))
    val values = runCatching { source.inputs(plugin).also { input.validate(it[input.id]) } }
    betweenSnapshots()
    val after = source.runtime(id)
    generationCheck()?.let { return it }
    if (after == null) return unavailable()
    if (after.installationId != plugin.installationId) return conflict(source.plugin(id))
    val revision = settingsReadRevision(before.inputRevision, after.inputRevision,
        before.receipt.configuring(), after.receipt.configuring())
    val settings = values.getOrNull().takeIf { revision != null }
    val state = PluginDetailState(installed = plugin, inputs = settings, receipt = after.receipt,
        inputError = values.exceptionOrNull()?.message,
        corruptInputs = values.exceptionOrNull() is PluginInputStateException)
    return ControlApplicationSettingsProjection(plugin.installationId, revision.takeIf { settings != null },
        settings?.let { ApplicationSelection.entries(it.getValue(input.id).toString()).toSet() },
        applicationSessionUnavailableReason(state, plugin.installationId))
}

/**
 * Synchronous metadata snapshot, nonblocking declaration polling. Constructing per RPC is safe: only
 * the bounded declaration slot is shared. No Activity, application session or presentation is created.
 * Route get_plugin_application_details(plugin_id, package_name) to read(args).
 */
internal class ControlApplicationDetails(
    private val source: ControlApplicationDetailsSource,
    private val declarationReads: ControlApplicationDeclarationReads,
) {
    constructor(context: Context) : this(controlApplicationDetailsSource(context), sharedDeclarations)

    fun read(args: JSONObject): JSONObject {
        val id = args.getString("plugin_id")
        val packageName = args.getString("package_name")
        require(PluginManifest.validId(id) && ApplicationSelection.validPackage(packageName))
        val base = JSONObject().put("plugin_id", id).put("package_name", packageName)
        val plugin = source.plugin(id) ?: return base.put("status", "not_found")
        base.put("installation_id", plugin.installationId)
        val input = plugin.manifest.ui?.inputs?.singleOrNull { it.type == PluginInputType.APPLICATIONS }
        val filter = input?.applicationFilter
        if (input == null || filter !in setOf("internet", "sensors"))
            return base.put("status", "unavailable").put("unavailable_reason", "Plugin does not have one application grid.")

        val applicationFilter = requireNotNull(filter)
        var catalog = ApplicationCatalogState()
        val settings = readControlApplicationSettings(source, plugin, input) { catalog = source.catalog(applicationFilter) }
        if (settings.status == "conflict") return base.put("status", "conflict")
        if (settings.status == "unavailable") return base.put("status", "unavailable")
            .put("settings_revision", JSONObject.NULL).put("selected", JSONObject.NULL)
            .put("selection_source", "saved_inputs")
            .put("unavailable_reason", settings.sessionUnavailable?.message ?: JSONObject.NULL)
        val unavailable = settings.sessionUnavailable
        val selected = settings.savedSelection
        val app = catalog.catalog?.apps?.firstOrNull { it.packageName == packageName }
        base.put("input_id", input.id).put("filter", applicationFilter)
            .put("settings_revision", settings.settingsRevision ?: JSONObject.NULL)
            .put("selection_source", "saved_inputs")
            .put("catalog_loading", catalog.loading)
            .put("catalog_error", catalog.error?.let { detailText(it, 512) } ?: JSONObject.NULL)
            .put("catalog_notice", catalog.catalog?.notice?.let { detailText(it, 512) } ?: JSONObject.NULL)
        if (app == null) {
            base.put("status", if (catalog.loading) "loading" else if (catalog.error != null) "unavailable" else "not_found")
                .put("selected", JSONObject.NULL)
                .put("exact_saved_package", selected?.contains(packageName) ?: JSONObject.NULL)
                .put("unavailable_reason", unavailable?.message?.let { detailText(it, 1024) } ?: JSONObject.NULL)
                .put("sensor_details", JSONObject.NULL)
        } else {
            val item = controlApplicationDetailsItem(app, applicationFilter, selected, unavailable)
            item.keys().forEach { key -> base.put(key, item.get(key)) }
            base.put("status", "ready")
            if (applicationFilter == "sensors") {
                val key = ControlApplicationDeclarationKey(id, plugin.installationId, packageName, app.uid)
                val read = declarationReads.read(key) { source.declarations(packageName, app.uid) }
                base.put("sensor_details", sensorDetailsJson(app, read))
            } else base.put("sensor_details", JSONObject.NULL)
        }
        // A replacement during settings/catalog/declaration inspection cannot publish the old binding.
        if (source.plugin(id)?.installationId != plugin.installationId)
            return JSONObject().put("status", "conflict").put("plugin_id", id)
                .put("package_name", packageName).put("installation_id", plugin.installationId)
        return base
    }

    companion object {
        private val sharedDeclarations = ControlApplicationDeclarationReads { SystemClock.elapsedRealtime() }
    }
}

private fun PluginReceipt?.configuring() = this?.event == "configure" && status in setOf("running", "waiting")

internal data class ControlApplicationDeclarationKey(
    val pluginId: String, val installationId: String, val packageName: String, val uid: Int,
)

/** One slot, no queue and no retained source/context/continuation. A terminal result is consumed once. */
internal class ControlApplicationDeclarationReads(private val now: () -> Long) {
    private class Pending(val key: ControlApplicationDeclarationKey, val started: Long,
        val result: Deferred<SensorApplicationDetailsResult>) {
        @Volatile var completedAt: Long? = null
    }
    private var pending: Pending? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    @Synchronized
    fun read(key: ControlApplicationDeclarationKey, start: () -> Deferred<SensorApplicationDetailsResult>): SensorApplicationDetailsResult? {
        var current = pending
        if (current != null && current.key != key) {
            if (!current.result.isCompleted) return SensorApplicationDetailsResult.Failure.BUSY
            pending = null
            current = null
        }
        if (current == null) {
            val started = now()
            val result = try { start() } catch (_: Exception) { return SensorApplicationDetailsResult.Failure.UNAVAILABLE }
            val admitted = Pending(key, started, result)
            val clock = now // The handler retains neither the helper/source nor the caller's context.
            result.invokeOnCompletion { admitted.completedAt = clock() }
            pending = admitted
            current = admitted
        }
        val completedAt = current.completedAt
        if (completedAt != null) {
            pending = null
            // Polling late is harmless; only the worker's actual completion misses the deadline.
            if (completedAt - current.started >= 3_000) return SensorApplicationDetailsResult.Failure.TIMEOUT
            return runCatching { current.result.getCompleted() }.getOrDefault(SensorApplicationDetailsResult.Failure.UNAVAILABLE)
        }
        // Preserve admission while Binder remains blocked, even after the response times out.
        return if (now() - current.started >= 3_000) SensorApplicationDetailsResult.Failure.TIMEOUT else null
    }
}

private fun sensorDetailsJson(app: SelectableApplication, result: SensorApplicationDetailsResult?): JSONObject {
    val value = JSONObject().put("evidence", app.evidence.name.lowercase(Locale.ROOT))
        .put("evidence_description", sensorApplicationEvidence(app.evidence))
        .put("blocking_scope", SENSOR_APPLICATION_BLOCKING_SCOPE)
        .put("observed_use_may_be_shared", app.sharedPackages.size > 1 && app.evidence == SensorEvidence.OBSERVED)
    return when (result) {
        null -> value.put("status", "loading").put("retry_after_ms", 100)
        is SensorApplicationDetailsResult.Failure -> value.put("status", result.name.lowercase(Locale.ROOT))
            .put("error", result.message)
        is SensorApplicationDetailsResult.Ready -> {
            val declarations = result.declarations
            val permissions = declarations.permissions.take(256).distinctBy { it.name }.sortedBy { it.name }
                .filter { it.name in sensorApplicationPermissionLabels }.toMutableList()
            val features = declarations.features.take(256).distinctBy { it.name }.sortedBy { it.name }
                .filter { it.name.startsWith("android.hardware.sensor.") && it.name.length <= 200 }.take(16).toMutableList()
            var truncated = declarations.truncated || permissions.size != declarations.permissions.distinctBy { it.name }.size ||
                features.size != declarations.features.distinctBy { it.name }.size
            while (true) {
                val bounded = SensorApplicationDeclarations(permissions, features, truncated)
                value.put("status", "ready").put("truncated", truncated)
                    .put("permissions", JSONArray(permissions.map { permission -> JSONObject().put("name", permission.name)
                        .put("label", sensorApplicationPermissionLabels.getValue(permission.name))
                        .put("granted", permission.granted ?: JSONObject.NULL) }))
                    .put("features", JSONArray(features.map { JSONObject().put("name", it.name).put("required", it.required) }))
                    .put("sections", JSONArray(sensorApplicationDeclarationSections(bounded).map {
                        JSONObject().put("title", it.title).put("text", it.text)
                    }))
                if (value.toString().toByteArray(Charsets.UTF_8).size <= 6144) break
                if (features.isNotEmpty()) features.removeAt(features.lastIndex)
                else if (permissions.isNotEmpty()) permissions.removeAt(permissions.lastIndex)
                else break
                truncated = true
            }
            value
        }
    }
}

/** Bound escaped JSON bytes, keeping Unicode pairs intact even for adversarial labels/errors. */
private fun detailText(value: String, bytes: Int): String {
    var end = minOf(value.length, bytes)
    if (end < value.length && end > 0 && value[end - 1].isHighSurrogate()) end--
    while (JSONObject.quote(value.substring(0, end)).toByteArray(Charsets.UTF_8).size > bytes) {
        end--
        if (end > 0 && value[end - 1].isHighSurrogate()) end--
    }
    return value.substring(0, end)
}
