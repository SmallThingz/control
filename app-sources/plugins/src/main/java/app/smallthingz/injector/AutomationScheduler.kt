package app.smallthingz.injector

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PersistableBundle
import java.util.concurrent.atomic.AtomicBoolean

private const val JOB_ID_BASE = 0x494e0000
private const val WORKFLOW_VERSION = "workflow_version"
private const val CHANNEL_ID = "automation_launches"

internal class AutomationScheduler(private val app: Context) {
    private val jobService = ComponentName(app, AutomationJobService::class.java)
    private val jobs get() = app.getSystemService(JobScheduler::class.java)
    private val notifications get() = app.getSystemService(NotificationManager::class.java)

    fun schedule(record: AutomationRecord) {
        val automation = record.automation
        try {
            val requestedMs = automationIntervalMillis(automation.intervalMinutes)
            if (requestedMs < JobInfo.getMinPeriodMillis()) return
            val job = JobInfo.Builder(JOB_ID_BASE + automation.id, jobService)
                .setPeriodic(requestedMs)
                .setPersisted(true)
                .setExtras(PersistableBundle().apply { putInt(WORKFLOW_VERSION, record.version) })
                .build()
            jobs?.schedule(job)
        } catch (_: RuntimeException) {
            // pendingVersion reports missing or rejected jobs as unscheduled.
        }
    }

    fun pendingVersion(automation: Automation): Int? = try {
        jobs?.getPendingJob(JOB_ID_BASE + automation.id)?.takeIf { job ->
            job.service == jobService && job.isPeriodic && job.isPersisted &&
                job.intervalMillis == automationIntervalMillis(automation.intervalMinutes)
        }?.extras?.getInt(WORKFLOW_VERSION, -1)
    } catch (_: RuntimeException) {
        null
    }

    fun cancel(id: Int) {
        try {
            jobs?.cancel(JOB_ID_BASE + id)
        } catch (_: RuntimeException) {
            // The job must also pass the saved workflow's enabled and version checks.
        }
        try {
            notifications?.cancel(CHANNEL_ID, id)
        } catch (_: RuntimeException) {
            // Notification access can change independently of workflow consent.
        }
    }

    fun postLaunchNotification(id: Int, target: LauncherTarget): String {
        val manager = notifications ?: return "Notifications are unavailable."
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return "Allow injector notifications to receive app launch reminders."
        if (!manager.areNotificationsEnabled()) return "injector notifications are turned off."
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_ID, "Scheduled app launches", NotificationManager.IMPORTANCE_LOW,
        ))
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) {
            return "Turn on the Scheduled app launches notification channel."
        }
        val openApp = PendingIntent.getActivity(
            app, JOB_ID_BASE + id, target.intent(),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_CANCEL_CURRENT,
        )
        val notification = Notification.Builder(app, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Scheduled app launch")
            .setContentText("Tap to open ${target.app.label}.")
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        manager.notify(CHANNEL_ID, id, notification)
        return "Tap-to-open notification posted."
    }
}

class AutomationJobService : JobService() {
    private val running = mutableMapOf<Int, AtomicBoolean>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.jobId - JOB_ID_BASE
        val version = params.extras.getInt(WORKFLOW_VERSION, -1)
        if (id !in 1..MAX_AUTOMATION_ID || version < 0) return false
        val stopped = AtomicBoolean(false)
        running.put(params.jobId, stopped)?.set(true)
        DeviceTweaks.worker.execute {
            try {
                Automations(applicationContext).runScheduled(id, version, stopped::get)
            } finally {
                mainExecutor.execute {
                    if (running[params.jobId] === stopped) {
                        running.remove(params.jobId)
                        jobFinished(params, false)
                    }
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.set(true)
        return false
    }

    override fun onDestroy() {
        running.values.forEach { it.set(true) }
        running.clear()
        super.onDestroy()
    }
}
