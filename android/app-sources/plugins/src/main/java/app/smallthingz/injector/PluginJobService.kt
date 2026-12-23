package app.smallthingz.injector

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.provider.Settings
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class PluginJobService : JobService() {
    private val active = mutableMapOf<Int, AtomicBoolean>()
    private val main = Handler(Looper.getMainLooper())

    override fun onStartJob(params: JobParameters): Boolean {
        val stopped = AtomicBoolean()
        active.put(params.jobId, stopped)?.set(true)
        val batch = packageBatch(params.extras)
        fun finishJob(retry: Boolean, success: Boolean = false, releaseBatch: Boolean = true) { main.post {
            if (active[params.jobId] === stopped) {
                active.remove(params.jobId)
                jobFinished(params, retry)
                if (batch != null && releaseBatch) runCatching { packageQueue(this).finished(batch, success) }.onFailure {
                    android.util.Log.w("PluginJobService", "Could not schedule package successor", it)
                }
            }
        } }
        fun finish() = finishJob(false)
        if (batch != null && !packageQueue(this).started(batch)) {
            // Android can deliver a persisted successor before the previous job's main-thread callback.
            finishJob(packageQueue(this).waitingForActive(batch), releaseBatch = false)
            return true
        }
        workers.execute {
            try {
                val extras = params.extras
                val id = requireNotNull(extras.getString("id"))
                val generation = requireNotNull(extras.getString("generation"))
                val runtime = PluginRuntime(this)
                val event = requireNotNull(extras.getString("event"))
                if (extras.containsKey("probe")) {
                    val key = requireNotNull(extras.getString("key"))
                    val ready = !stopped.get() && runtime.needsProbe(key) && CapabilityAccess.pluginRootReady(this)
                    runtime.probeResult(key, generation, extras.getInt("probe"), ready, stopped::get, ::finish)
                    return@execute
                }
                val store = PluginStore(this)
                val plugin = store.get(id)
                if (plugin == null || !store.allowsRefresh(plugin, generation) || stopped.get()) {
                    finish(); return@execute
                }
                val period = (plugin.manifest.triggers.intervalMinutes ?: 15) * 60_000L
                val key = extras.getString("key") ?: "@job/$generation/interval/${System.currentTimeMillis() / period}"
                if (event == "interval" && !isInventoryRetryKey(key, generation) && runtime.resumeDeferredInventory(plugin)) {
                    finish(); return@execute
                }
                runtime.submit(id, event, key, generation, stopped::get) {
                    if (it.status != "running" && (batch == null || it.status != "waiting"))
                        finishJob(false, it.status == "success")
                }
            } catch (e: Exception) {
                android.util.Log.w("PluginJobService", "Could not dispatch plugin job", e)
                finishJob(params.extras.containsKey("probe"))
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        active.remove(params.jobId)?.set(true)
        packageBatch(params.extras)?.let { packageQueue(this).finished(it, false) }
        return params.extras.containsKey("probe")
    }

    companion object {
        private val workers = Executors.newFixedThreadPool(2)
        internal fun backoff(attempt: Int): Long = when (attempt) {
            0 -> 0L
            1 -> 30_000L
            2 -> 120_000L
            3 -> 480_000L
            else -> 900_000L
        }
        private const val BASE = 0x51000000
        private const val WIDTH = 10
        private var packages: PackageRefreshQueue? = null

        private fun packageBatch(extras: PersistableBundle): PackageRefreshBatch? {
            if (!extras.getBoolean("packageRefresh")) return null
            return PackageRefreshBatch(requireNotNull(extras.getString("id")),
                requireNotNull(extras.getString("generation")), requireNotNull(extras.getString("key")),
                extras.getInt("packageSlot"))
        }

        @Synchronized private fun packageQueue(context: Context): PackageRefreshQueue {
            val app = context.applicationContext
            return packages ?: PackageRefreshQueue(schedule = { batch ->
                val store = PluginStore(app)
                val p = store.get(batch.id)
                check(p != null && store.allowsRefresh(p, batch.generation) && p.manifest.triggers.packageChanges) {
                    "Package refresh installation changed"
                }
                val job = builder(app, p, batch.slot, "interval", batch.key, packageSlot = batch.slot)
                    .setMinimumLatency(batch.minimumLatencyMs).setPersisted(true).build()
                check(scheduler(app).schedule(job) == JobScheduler.RESULT_SUCCESS) { "Package scheduling failed" }
            }, restore = { id ->
                val start = base(app, id)
                val pending = (8..9).mapNotNull { slot -> scheduler(app).getPendingJob(start + slot)?.extras?.let(::packageBatch) }
                pending.firstOrNull { it.isInventoryRetry } ?: pending.firstOrNull()
            }).also { packages = it }
        }

        internal fun inventoryDeferred(context: Context, plugin: InstalledPlugin, key: String): Boolean {
            return packageQueue(context).inventoryDeferred(plugin.manifest.id, plugin.installationId, key)
        }

        internal fun packageChanged(context: Context, plugin: InstalledPlugin) {
            packageQueue(context).changed(plugin.manifest.id, plugin.installationId)
        }

        private fun scheduler(context: Context) = requireNotNull(context.getSystemService(JobScheduler::class.java)) { "JobScheduler unavailable" }

        @Synchronized private fun base(context: Context, id: String): Int {
            val prefs = context.getSharedPreferences("plugin-job-ids", Context.MODE_PRIVATE)
            val name = "id/$id"
            if (prefs.contains(name)) return prefs.getInt(name, 0)
            val value = prefs.getInt("next", BASE)
            check(value < 0x52000000)
            check(prefs.edit().putInt(name, value).putInt("next", value + WIDTH).commit())
            return value
        }

        private fun builder(context: Context, p: InstalledPlugin, slot: Int, event: String, key: String?, attempt: Int? = null,
                            packageSlot: Int? = null) =
            JobInfo.Builder(base(context, p.manifest.id) + slot, ComponentName(context, PluginJobService::class.java))
                .setExtras(PersistableBundle().apply {
                    putString("id", p.manifest.id); putString("generation", p.directory.name)
                    putString("event", event); putString("key", key); if (attempt != null) putInt("probe", attempt)
                    if (packageSlot != null) { putBoolean("packageRefresh", true); putInt("packageSlot", packageSlot) }
                })

        internal fun hasLocalMiuiInterval(context: Context, plugin: InstalledPlugin): Boolean {
            val slot = context.getSharedPreferences("plugin-job-ids", Context.MODE_PRIVATE)
                .getInt("id/${plugin.manifest.id}", -1)
            if (slot < 0) return false
            val job = scheduler(context).getPendingJob(slot) ?: return false
            return job.isPeriodic && job.isPersisted && job.extras.getString("event") == "interval" &&
                job.extras.getString("id") == plugin.manifest.id &&
                job.extras.getString("generation") == plugin.installationId
        }

        internal fun ensureInterval(context: Context, p: InstalledPlugin) {
            val job = scheduler(context).getPendingJob(base(context, p.manifest.id))
            if (job?.extras?.getString("generation") != p.installationId) interval(context, p)
        }

        internal fun interval(context: Context, p: InstalledPlugin) {
            val minutes = p.manifest.triggers.intervalMinutes ?: return
            if (PluginStore(context).refreshSuppressed(p)) return
            val job = builder(context, p, 0, "interval", null).setPeriodic(minutes * 60_000L).setPersisted(true).build()
            check(scheduler(context).schedule(job) == JobScheduler.RESULT_SUCCESS) { "Interval scheduling failed" }
        }

        internal fun probe(context: Context, p: InstalledPlugin, r: PluginReceipt, attempt: Int) {
            // Alternate slots so scheduling a successor never replaces the currently running job.
            val slot = when (r.event) { "enable" -> 2; "boot" -> 4; "interval" -> 6; else -> error("Unknown trigger") } + attempt % 2
            val job = builder(context, p, slot, r.event, r.key, attempt)
                .setMinimumLatency(backoff(attempt)).setPersisted(true).build()
            check(scheduler(context).schedule(job) == JobScheduler.RESULT_SUCCESS) { "Root check scheduling failed" }
        }

        internal fun hasProbe(context: Context, key: String): Boolean = scheduler(context)
            .allPendingJobs.any { it.service.className == PluginJobService::class.java.name && it.extras.containsKey("probe") && it.extras.getString("key") == key }

        internal fun bootCount(context: Context) = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)

        internal fun boot(context: Context, p: InstalledPlugin) {
            val key = "@job/${p.directory.name}/boot/${bootCount(context)}"
            val job = builder(context, p, 1, "boot", key).setMinimumLatency(1000).build()
            check(scheduler(context).schedule(job) == JobScheduler.RESULT_SUCCESS)
        }

        fun onBoot(context: Context) {
            for (p in PluginStore(context).bootCandidates()) {
                boot(context, p)
            }
        }

        internal fun cancel(context: Context, id: String) {
            packageQueue(context).cancel(id)
            val start = base(context, id)
            val jobs = scheduler(context)
            repeat(WIDTH) { jobs.cancel(start + it) }
        }
    }
}
