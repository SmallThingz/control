package app.smallthingz.injector

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal data class SelectableApplication(
    val packageName: String, val label: String, val uid: Int, val system: Boolean,
    val evidence: SensorEvidence, val sharedPackages: Set<String>,
)
internal data class ApplicationCatalog(val apps: List<SelectableApplication>, val notice: String?)
internal data class ApplicationCatalogState(
    val catalog: ApplicationCatalog? = null, val loading: Boolean = true, val error: String? = null,
)

/** A failed first load has no catalog, but polling it must preserve the failure until refresh. */
internal fun readApplicationCatalogSnapshot(
    state: StateFlow<ApplicationCatalogState>,
    started: Boolean,
    refresh: Boolean,
    start: () -> Unit,
): ApplicationCatalogState {
    if (refresh || !started) start()
    return state.value
}

/** Caller serializes admission and assignment of the returned job. */
internal fun startApplicationCatalogLoad(
    current: Job?,
    state: MutableStateFlow<ApplicationCatalogState>,
    scope: CoroutineScope,
    load: suspend (suspend (ApplicationCatalog) -> Unit) -> ApplicationCatalog,
): Job {
    // A published failure is retryable even before its worker finishes returning.
    if (current != null && current.isActive && state.value.error == null) return current

    state.value = state.value.copy(loading = true, error = null)
    return scope.launch {
        try {
            val result = load { state.value = ApplicationCatalogState(it) }
            state.value = ApplicationCatalogState(result, loading = false)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            state.value = state.value.copy(loading = false, error = "Apps could not be read.")
        }
    }
}

/** Inventory work belongs to the application: closing/reopening a page neither cancels nor duplicates it. */
internal object InstalledApplicationCatalog {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private class Inventory {
        val state = MutableStateFlow(ApplicationCatalogState())
        var job: Job? = null
        val lock = Mutex()
    }
    private val inventories = mapOf("internet" to Inventory(), "sensors" to Inventory())

    @Synchronized
    fun observe(context: Context, filter: String): StateFlow<ApplicationCatalogState> {
        val inventory = inventories.getValue(filter)
        val app = context.applicationContext
        inventory.job = startApplicationCatalogLoad(inventory.job, inventory.state, scope) { publish ->
            loadInternal(app, filter, { CapabilityAccess.existingRootReady(app) }, publish)
        }
        return inventory.state
    }

    @Synchronized
    fun snapshot(context: Context, filter: String, refresh: Boolean): ApplicationCatalogState {
        val inventory = inventories.getValue(filter)
        return readApplicationCatalogSnapshot(inventory.state, inventory.job != null, refresh) {
            observe(context, filter)
        }
    }

    // Compatibility for generic manifest application inputs; uses the same durable inventory.
    suspend fun load(context: Context, filter: String, rootAuthorized: Boolean,
                     progress: suspend (Int, Int) -> Unit = { _, _ -> }): ApplicationCatalog =
        loadInternal(context, filter, { rootAuthorized }, {}, progress)

    private suspend fun loadInternal(context: Context, filter: String, rootAuthorized: () -> Boolean,
        publish: suspend (ApplicationCatalog) -> Unit, progress: suspend (Int, Int) -> Unit = { _, _ -> }
    ): ApplicationCatalog = inventories.getValue(filter).lock.withLock {
        val started = android.os.SystemClock.elapsedRealtime()
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS or PackageManager.GET_CONFIGURATIONS)
        val shared = packages.filter { it.applicationInfo != null }.groupBy { it.applicationInfo!!.uid }
            .mapValues { (_, members) -> members.mapTo(sortedSetOf()) { it.packageName } }
        val cache = ApplicationInventoryCache(File(context.filesDir, "app-inventory/$filter-v2.json"))
        val legacy = if (filter == "sensors") runCatching {
            JSONObject(File(context.cacheDir, "sensor-evidence-v1.json").readText())
        }.getOrNull() else null
        val apps = linkedMapOf<String, SelectableApplication>()
        val keys = mutableMapOf<String, String>()
        val pending = mutableListOf<Triple<android.content.pm.PackageInfo, String, List<String>>>()
        val locale = context.resources.configuration.locales.toLanguageTags()
        var incomplete = 0
        var scans = 0
        var observedAvailable = true
        fun result() = ApplicationCatalog(apps.values.sortedWith(compareBy<SelectableApplication> { it.system }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }.thenBy { it.packageName }),
            if (!observedAvailable) "Live sensor usage unavailable." else null)
        fun include(pkg: android.content.pm.PackageInfo, entry: ApplicationInventoryCache.Entry) {
            val info = pkg.applicationInfo ?: return
            val evidence = if (entry.observed) SensorEvidence.OBSERVED else entry.evidence
            if (filter == "sensors" && evidence !in setOf(SensorEvidence.OBSERVED, SensorEvidence.DECLARED, SensorEvidence.CODE)) return
            apps[pkg.packageName] = SelectableApplication(pkg.packageName, entry.label, info.uid,
                info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                evidence ?: SensorEvidence.NONE, shared.getValue(info.uid))
        }
        // Cheap metadata/cache pass first. No APK reads or root process can delay the first usable grid.
        for (pkg in packages) {
            currentCoroutineContext().ensureActive()
            val info = pkg.applicationInfo ?: continue
            val permissions = pkg.requestedPermissions.orEmpty().toSet()
            if (filter == "internet" && "android.permission.INTERNET" !in permissions) continue
            val paths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
            val apkKey = pkg.longVersionCode.toString() + ":" + pkg.lastUpdateTime + ":" +
                paths.joinToString("|") { val file = File(it); it + ":" + file.length() + ":" + file.lastModified() }
            val key = "scanner2:" + info.uid + ":" + apkKey
            keys[pkg.packageName] = key
            // Locale changes invalidate only labels, not APK evidence.
            val labelKey = pkg.packageName + "#label"
            val label = cache.get(labelKey, key + locale)?.label ?: runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg.packageName)
            cache.put(labelKey, ApplicationInventoryCache.Entry(key + locale, label, null))
            val declared = filter == "sensors" && SensorAppEvidence.declared(permissions,
                pkg.reqFeatures.orEmpty().mapNotNull { it.name }.toSet())
            val old = cache.get(pkg.packageName, key)
            val migrated = legacy?.optJSONObject(pkg.packageName)?.takeIf { it.optString("key") == apkKey }
                ?.optString("evidence")?.let { runCatching { SensorEvidence.valueOf(it) }.getOrNull() }
            val entry = ApplicationInventoryCache.Entry(key, label,
                if (filter == "internet") SensorEvidence.NONE else if (declared) SensorEvidence.DECLARED else old?.evidence ?: migrated,
                old?.observed == true)
            cache.put(pkg.packageName, entry)
            include(pkg, entry)
            if (filter == "sensors" && entry.evidence == null && !entry.observed) pending += Triple(pkg, key, paths)
            if (entry.evidence == SensorEvidence.UNKNOWN) incomplete++
        }
        cache.retain(packages.flatMap { listOf(it.packageName, it.packageName + "#label") }.toSet())
        publish(result())
        android.util.Log.i("AppInventory", "$filter initial apps=${apps.size} pending=${pending.size} ms=${android.os.SystemClock.elapsedRealtime() - started}")
        runCatching { cache.save() }
        if (filter == "sensors") {
            val observed = if (rootAuthorized()) observed() else null
            observedAvailable = observed != null
            // Retain actual observation for this APK revision, even after its listener stops.
            for (pkg in packages) {
                val info = pkg.applicationInfo ?: continue
                if (info.uid !in observed.orEmpty()) continue
                val entry = keys[pkg.packageName]?.let { cache.get(pkg.packageName, it) }
                if (entry != null) {
                    val updated = cache.resolve(pkg.packageName, entry.key, entry.label, false, true) { error("observed APK scan") }
                    include(pkg, updated)
                }
            }
            runCatching { cache.save() }
            publish(result())
            for ((index, item) in pending.withIndex()) {
                currentCoroutineContext().ensureActive()
                val (pkg, key, paths) = item
                val old = cache.get(pkg.packageName, key)!!
                val entry = cache.resolve(pkg.packageName, key, old.label, false, pkg.applicationInfo!!.uid in observed.orEmpty()) {
                    scans++
                    SensorAppEvidence.apk(paths)
                }
                include(pkg, entry)
                if (entry.evidence == SensorEvidence.UNKNOWN) incomplete++
                // Each expensive result survives navigation and process death.
                runCatching { cache.save() }
                progress(index + 1, pending.size)
                if (index % 4 == 0 || index == pending.lastIndex) publish(result())
            }
        }
        android.util.Log.i("AppInventory", "$filter complete apps=${apps.size} scans=$scans incomplete=$incomplete ms=${android.os.SystemClock.elapsedRealtime() - started}")
        result()
    }

    private fun observed(): Set<Int>? = runCatching {
        val process = ProcessBuilder("su", "-c", "exec /system/bin/dumpsys -t 3 sensorservice")
            .redirectError(File("/dev/null")).start()
        try {
            val bytes = process.inputStream.use { it.readBytesBounded(1024 * 1024) }
            check(process.waitFor() == 0)
            SensorAppEvidence.observedUids(bytes.toString(Charsets.UTF_8))
        } finally { process.destroy() }
    }.getOrNull()

    private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) return out.toByteArray()
            check(out.size() + count <= limit) { "Sensor inventory too large" }
            out.write(buffer, 0, count)
        }
    }
}
