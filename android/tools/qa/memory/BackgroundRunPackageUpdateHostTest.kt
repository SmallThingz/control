package dev.aicore.app.phone

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowProcess
import org.robolectric.util.ReflectionHelpers

/** Exercises the installed-package records, persisted grant, and the service commands they select. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class BackgroundRunPackageUpdateHostTest {
    private lateinit var app: Application
    private val store get() = BackgroundRunStore(app)
    private val installed get() = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
    private val targets = setOf("termux", "shizuku")
    private val controller = UUID.fromString("7880728e-7d7c-4930-a9d7-c55682563672")

    @Before fun installedApplication() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(true)
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        installed.lastUpdateTime = 10_000L
        installed.applicationInfo!!.flags = installed.applicationInfo!!.flags and ApplicationInfo.FLAG_STOPPED.inv()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
        ShadowProcess.setPid(12345)
        route(TunnelProvider.LOCAL)
        assertTrue(BridgeAvailabilityService.canNotify(app))
    }

    private fun route(provider: TunnelProvider, mode: CloudflareConnectionMode = CloudflareConnectionMode.NAMED) {
        assertTrue(deviceStorage(app).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE).edit()
            .putString("provider", provider.name).putString("cloudflareMode", mode.name).commit())
    }

    private fun saveRun(): BackgroundRunGrant {
        val grant = requireNotNull(store.newGrant(UUID.randomUUID(), controller.toString(), targets, ANDROID_SHELL_UID))
        assertTrue(store.save(grant))
        assertTrue(BackgroundRunStore(app).contains(grant.id))
        return grant
    }

    private fun replacePackage(grant: BackgroundRunGrant) {
        installed.lastUpdateTime = grant.packageUpdatedAt + 1_000
        ShadowProcess.setPid(grant.process + 1)
    }

    private fun exit(grant: BackgroundRunGrant, reason: Int, uid: Int = Process.myUid()) {
        val entry = ApplicationExitInfoBuilder.newBuilder().setPid(grant.process).setPackageUid(uid)
            .setProcessName(app.applicationInfo.processName).setTimestamp(grant.recordedAt + 1)
            .setReason(reason).build()
        shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(entry)
    }

    private fun broadcastReplacement() {
        app.sendBroadcast(Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(app.packageName))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun runExitProbe(visible: () -> Boolean = { true }) {
        val jobs = ArrayDeque<Runnable>()
        BridgeAvailabilityService.resume(app, Executor(jobs::addLast), visible)
        val work = FutureTask(jobs.single(), Unit)
        Thread(work, "host-package-exit-query").start()
        work.get(10, TimeUnit.SECONDS)
    }

    private fun probe(visible: () -> Boolean = { true }) {
        runExitProbe(visible)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun nextStart(action: String?, runId: UUID? = null): Intent {
        val intent = requireNotNull(shadowOf(app).nextStartedService) { "Missing service command for $action" }
        assertEquals(ComponentName(app, BridgeAvailabilityService::class.java), intent.component)
        assertEquals(action, intent.action)
        assertEquals(runId?.toString(), intent.getStringExtra("restore_run"))
        return intent
    }

    private fun noStart() = assertNull("Unexpected service command", shadowOf(app).nextStartedService)

    /** Keep later credential/JNI work queued; exercise the real main-thread service admission and grant write. */
    private fun withService(block: (BridgeAvailabilityService) -> Unit) {
        val lifecycle = Robolectric.buildService(BridgeAvailabilityService::class.java).create()
        val service = lifecycle.get()
        val worker = ReflectionHelpers.getField<ThreadPoolExecutor>(service, "worker")
        val hold = CountDownLatch(1)
        worker.execute {
            try { hold.await() } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        try {
            block(service)
        } finally {
            try { lifecycle.destroy() } finally {
                worker.shutdownNow()
                hold.countDown()
                assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }

    private fun assertAdopted(old: BackgroundRunGrant) {
        assertTrue(BridgeAvailabilityService.isRunning(app, controller.toString()))
        assertEquals(PhoneTargetSelection(targets, ANDROID_SHELL_UID), BridgeAvailabilityService.approvedTargetSelection())
        val current = requireNotNull(store.recover(BackgroundRecoveryOrigin.STICKY))
        assertEquals(old.id, current.id)
        assertEquals(old.controller, current.controller)
        assertEquals(old.targets, current.targets)
        assertEquals(old.shizukuUid, current.shizukuUid)
        assertEquals(old.provider, current.provider)
        assertEquals(old.quick, current.quick)
        assertEquals(old.boot, current.boot)
        assertEquals(installed.lastUpdateTime, current.packageUpdatedAt)
        assertEquals(Process.myPid(), current.process)
    }

    @Test fun deliveredPackageReplacementRestoresPersistedControllerAndTargetScope() {
        val grant = saveRun()
        broadcastReplacement()
        noStart()
        replacePackage(grant)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, grant.boot + 1)
        broadcastReplacement()
        noStart()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, grant.boot)
        broadcastReplacement()
        val command = nextStart(Intent.ACTION_MY_PACKAGE_REPLACED)
        noStart()
        withService { service ->
            assertEquals(Service.START_STICKY, service.onStartCommand(command, 0, 1))
            assertAdopted(grant)
        }
    }

    @Test fun explicitStopPreventsReceiverAndForegroundFallbackAfterUpdate() {
        val grant = saveRun()
        assertTrue(BridgeAvailabilityService.stopMatchingGrant(app, grant.id))
        assertFalse(store.hasUnrevokedGrant())
        replacePackage(grant)
        exit(grant, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        broadcastReplacement()
        probe()
        noStart()
    }

    @Test fun quickGrantCannotMoveToNamedOrAnotherProviderOnUpdate() {
        route(TunnelProvider.CLOUDFLARE, CloudflareConnectionMode.QUICK)
        val grant = saveRun()
        assertTrue(grant.quick)
        replacePackage(grant)
        exit(grant, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        for (provider in listOf(TunnelProvider.CLOUDFLARE, TunnelProvider.LOCAL)) {
            route(provider)
            broadcastReplacement()
            probe()
            noStart()
        }
        route(TunnelProvider.CLOUDFLARE, CloudflareConnectionMode.QUICK)
        broadcastReplacement()
        nextStart(Intent.ACTION_MY_PACKAGE_REPLACED)
        noStart()
    }

    @Test fun quickRateLimitRevokesOnlyItsBoundGrant() {
        route(TunnelProvider.CLOUDFLARE, CloudflareConnectionMode.QUICK)
        val original = saveRun()
        replacePackage(original)
        val recovery = requireNotNull(store.recover(BackgroundRecoveryOrigin.PACKAGE_REPLACED))
        broadcastReplacement()
        withService { service ->
            assertEquals(Service.START_STICKY, service.onStartCommand(nextStart(Intent.ACTION_MY_PACKAGE_REPLACED), 0, 1))
        }
        // Ordinary service detach preserves the grant for recovery.
        assertTrue(store.quickRunCurrent(original.id))
        val recoveredRun = QuickBackgroundRun(recovery.id)
        assertTrue(recoveredRun.revokeForRateLimit(store))
        assertFalse(store.quickRunCurrent(original.id))
        assertFalse(store.hasUnrevokedGrant())
        assertFalse(store.save(recovery, restoring = true))

        val fresh = saveRun()
        assertEquals(original.controller, fresh.controller)
        assertTrue(recoveredRun.revokeForRateLimit(store))
        assertFalse(store.save(recovery, restoring = true))
        assertTrue(store.quickRunCurrent(fresh.id))

        // This explicit Start's grant has been prepared, but activation has yet to save it.
        val pending = fresh.copy(id = UUID.randomUUID())
        val pendingRun = QuickBackgroundRun(pending.id)
        assertTrue(pendingRun.revokeForRateLimit(store))
        assertFalse(store.save(pending, stagedQuickRun = pendingRun))
        assertTrue(store.quickRunCurrent(fresh.id))

        val storage = ControlStorage(app)
        val record = "control-background-run"
        val invalidGrant = byteArrayOf(0)
        val veto = deviceStorage(app).getSharedPreferences("control.background.revocation", Context.MODE_PRIVATE)
        val unknown = fresh.copy(id = UUID.randomUUID())
        storage.write(record, invalidGrant)
        assertTrue(store.stopQuick(unknown.id))
        assertTrue(store.stopQuick(unknown.id))
        assertEquals(unknown.id.toString(), veto.getString("run", null))
        assertArrayEquals(invalidGrant, storage.read(record, BackgroundRunGrant.maxLength))

        assertFalse(store.stopQuick(fresh.id))
        assertEquals(unknown.id.toString(), veto.getString("run", null))
        assertArrayEquals(invalidGrant, storage.read(record, BackgroundRunGrant.maxLength))
        storage.write(record, fresh.encode())
        assertFalse(store.quickRunCurrent(fresh.id))
        storage.write(record, unknown.encode())
        assertFalse(store.quickRunCurrent(unknown.id))
    }

    @Test fun ordinaryOpenRequiresMatchingUpdateExitSameBootAndVisibleCaller() {
        val grant = saveRun()
        probe()
        noStart()
        replacePackage(grant)
        probe()
        noStart()
        exit(grant, ApplicationExitInfo.REASON_PACKAGE_UPDATED, Process.myUid() + 1)
        probe()
        noStart()
        exit(grant, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, grant.boot + 1)
        probe()
        noStart()
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, grant.boot)
        probe { false }
        noStart()
        probe()
        val command = nextStart(UPDATE, grant.id)
        noStart()
        withService { service ->
            assertEquals(Service.START_STICKY, service.onStartCommand(command, 0, 1))
            assertAdopted(grant)
        }
    }

    @Test fun unrelatedRecordedExitCannotProveMissedReplacement() {
        val grant = saveRun()
        replacePackage(grant)
        exit(grant, ApplicationExitInfo.REASON_OTHER)
        probe()
        noStart()
        assertTrue(store.hasUnrevokedGrant())
    }

    @Test fun foregroundRecoveryCannotOverrideForceStop() {
        val grant = saveRun()
        replacePackage(grant)
        exit(grant, ApplicationExitInfo.REASON_USER_REQUESTED)
        probe()
        noStart()
        assertFalse(store.hasUnrevokedGrant())
        broadcastReplacement()
        noStart()
    }

    @Test fun stoppedPackageFlagVetoesEvenAProvenUpdate() {
        val grant = saveRun()
        replacePackage(grant)
        exit(grant, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        installed.applicationInfo!!.flags = installed.applicationInfo!!.flags or ApplicationInfo.FLAG_STOPPED
        probe()
        noStart()
        assertFalse(store.hasUnrevokedGrant())
        broadcastReplacement()
        noStart()
    }

    @Test fun stopBetweenExitProofAndMainDispatchCancelsQueuedRecovery() {
        val grant = saveRun()
        replacePackage(grant)
        exit(grant, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        runExitProbe()
        noStart() // The main-thread dispatch is still pending.
        assertTrue(BridgeAvailabilityService.stopMatchingGrant(app, grant.id))
        shadowOf(Looper.getMainLooper()).idle()
        noStart()
    }

    @Test fun queuedOldRecoveryCommandCannotAdoptAReplacementGrant() {
        val original = saveRun()
        replacePackage(original)
        exit(original, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        probe()
        val delayed = nextStart(UPDATE, original.id)
        assertTrue(BridgeAvailabilityService.stopMatchingGrant(app, original.id))
        val replacement = saveRun()
        replacePackage(replacement)
        exit(replacement, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        withService { service ->
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(delayed, 0, 1))
            assertNull(BridgeAvailabilityService.approvedTargetSelection())
            assertTrue(store.contains(replacement.id))
        }
    }

    @Test fun alreadyPromotedSameProfileStandbyAdoptsActualRecoveryCommand() {
        val grant = saveRun()
        assertTrue(BridgeAvailabilityService.preferences(app).edit()
            .putString(BridgeAvailabilityService.PROFILE, controller.toString()).commit())
        replacePackage(grant)
        exit(grant, ApplicationExitInfo.REASON_PACKAGE_UPDATED)
        probe()
        val standby = nextStart(null)
        val recovery = nextStart(UPDATE, grant.id)
        noStart()
        withService { service ->
            assertEquals(Service.START_STICKY, service.onStartCommand(standby, 0, 1))
            assertTrue(BridgeAvailabilityService.isRunning(app, controller.toString()))
            assertNull(BridgeAvailabilityService.approvedTargetSelection())
            assertEquals(Service.START_STICKY, service.onStartCommand(recovery, 0, 2))
            assertAdopted(grant)
        }
    }

    private companion object {
        const val UPDATE = "app.smallthingz.control.action.RECOVER_UPDATED_RUN"
    }
}
