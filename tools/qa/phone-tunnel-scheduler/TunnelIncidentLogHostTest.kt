package dev.aicore.app.phone

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowProcess
import org.robolectric.shadows.ShadowSystemClock

/**
 * Run seed then reopen in separate SDK 36 host JVMs with the same fresh, synthetic
 * control.incident.sandbox. Each JVM runs only its supplied phase and uses offline resources.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@LooperMode(LooperMode.Mode.PAUSED)
class TunnelIncidentLogHostTest {
    @Test fun seed() {
        val context = syntheticContext(pid = FIRST_PID)
        val directory = directory(context)
        assertTrue(rows(directory).isEmpty())
        assertEquals(0, writer().poolSize)

        val boot = record(context, BridgeLifecycleReason.BOOT)
        val restored = record(context, BridgeLifecycleReason.BOOT, restored = true)
        val canary = "synthetic-private-input-do-not-record"
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        val launch = SystemClock.elapsedRealtime()
        TunnelIncidentLog.child(TunnelIncidentLog.ChildStage.LAUNCH_FAILED, TunnelProvider.CHATGPT, 7,
            TunnelIncidentLog.ChildReason.LISTENER_STARTED,
            failure = TunnelIncidentLog.LaunchFailure.classify(IOException(canary)))
        val end = record(context, BridgeLifecycleReason.SESSION_END)
        await { rows(directory).size == 4 }
        assertEquals(listOf(boot, restored, launch, end), rows(directory).map(Row::elapsed))
        assertEquals(listOf("service-lifecycle", "service-restored", "launch", "service-lifecycle"),
            rows(directory).map(Row::stage))
        assertEquals(listOf("boot", "boot", "listener_started", "session_end"), rows(directory).map(Row::reason))
        assertTrue(rows(directory).all { it.uid == UID && it.pid == FIRST_PID })
        assertTrue("Private exception text never reaches logcat", ShadowLog.getLogsForTag("PhoneTunnel").none {
            it.msg.orEmpty().contains(canary) || it.throwable?.message.orEmpty().contains(canary)
        })

        repeat(25) {
            val last = (1..16).map { record(context, BridgeLifecycleReason.RECREATE_IN_PROCESS) }.last()
            await { rows(directory).lastOrNull()?.elapsed == last }
        }
        val retained = rows(directory)
        assertTrue(retained.isNotEmpty() && retained.size < 404)
        assertTrue(retained.all { it.reason == "recreate_in_process" && it.uid == UID && it.pid == FIRST_PID })
        assertTrue(retained.zipWithNext().all { (first, second) -> second.elapsed == first.elapsed + 1 })
        assertBounded(directory)

        val checkpoint = record(context, BridgeLifecycleReason.SETTINGS_IMPORT)
        await { rows(directory).lastOrNull()?.elapsed == checkpoint }
        assertEquals("settings_import", rows(directory).last().reason)
        assertBounded(directory)
    }

    @Test fun reopen() {
        val context = syntheticContext(pid = SECOND_PID)
        val directory = directory(context)
        val retained = rows(directory)
        assertTrue(retained.isNotEmpty())
        assertEquals("settings_import", retained.last().reason)
        assertTrue(retained.all { it.uid == UID && it.pid == FIRST_PID })

        // Android elapsed time survives an app process restart. Model that in the fresh JVM.
        ShadowSystemClock.advanceBy(Duration.ofMillis(retained.last().elapsed + 1))
        val refresh = record(context, BridgeLifecycleReason.LOCAL_CONFIG_REFRESH)
        await { rows(directory).lastOrNull()?.elapsed == refresh }
        val appended = rows(directory)
        assertEquals("local_config_refresh", appended.last().reason)
        assertEquals(UID, appended.last().uid)
        assertEquals(SECOND_PID, appended.last().pid)
        assertEquals(appended.dropLast(1), retained.takeLast(appended.size - 1))
        assertBounded(directory)

        val writer = writer()
        await { writer.activeCount == 0 && writer.queue.isEmpty() }
        val completed = writer.completedTaskCount
        val current = directory.resolve("tunnel-current.log")
        val saved = directory.resolve("fixture-saved")
        Files.move(current.toPath(), saved.toPath())
        assertTrue(current.mkdir())
        try {
            ShadowLog.clear()
            record(context, BridgeLifecycleReason.EXPLICIT_STOP)
            await { writer.completedTaskCount > completed }
            val diagnostic = ShadowLog.getLogsForTag("PhoneTunnel")
            assertEquals(1, diagnostic.count { it.msg == "stage=service-lifecycle reason=explicit_stop" })
            assertTrue("Write fault must not replace the blocking directory", current.isDirectory)
        } finally {
            Files.delete(current.toPath())
            Files.move(saved.toPath(), current.toPath())
        }

        val afterFault = record(context, BridgeLifecycleReason.SERVICE_DESTROY)
        await { rows(directory).lastOrNull()?.elapsed == afterFault }
        assertTrue(rows(directory).none { it.reason == "explicit_stop" })
        assertBounded(directory)

        assertTrue("A quiescent recorder does not retain its worker thread",
            writer.allowsCoreThreadTimeOut())
        await(seconds = 20) { writer.poolSize == 0 && writer.queue.isEmpty() }
        assertEquals(afterFault, rows(directory).last().elapsed)
        val afterIdle = record(context, BridgeLifecycleReason.FIRST_CREATE)
        await { rows(directory).lastOrNull()?.elapsed == afterIdle }
        assertEquals(SECOND_PID, rows(directory).last().pid)
        assertBounded(directory)
    }

    @Test fun probeAndEnvironment() {
        val app = syntheticContext(pid = FIRST_PID)
        val probe = syntheticContext(pid = FIRST_PID, storage = "probe-no-backup")
        val blocked = syntheticContext(pid = FIRST_PID, storage = "blocked-no-backup")
        val appDirectory = app.noBackupFilesDir.resolve("control-diagnostics")
        val probeDirectory = probe.noBackupFilesDir.resolve("control-diagnostics")
        val blocker = blocked.noBackupFilesDir.resolve("control-diagnostics")
        assertTrue(blocker.createNewFile())
        val key = "RC_TUNNEL_DIAGNOSTICS_DIR"
        val environment = mutableMapOf(key to "stale-value", "UNRELATED_FIXTURE_KEY" to "unchanged")

        TunnelIncidentLog.configureLauncherEnvironment(probe, environment)
        assertEquals(probeDirectory, File(requireNotNull(environment[key])))
        assertEquals("unchanged", environment["UNRELATED_FIXTURE_KEY"])
        TunnelIncidentLog.configureLauncherEnvironment(blocked, environment)
        assertFalse(environment.containsKey(key))
        assertEquals(mapOf("UNRELATED_FIXTURE_KEY" to "unchanged"), environment)
        assertTrue(blocker.isFile)

        TunnelIncidentLog.diagnosticProbe(probe)
        val first = record(app, BridgeLifecycleReason.BOOT)
        TunnelIncidentLog.diagnosticProbe(probe)
        val last = record(app, BridgeLifecycleReason.SESSION_END)
        await { rows(appDirectory).lastOrNull()?.elapsed == last }
        assertEquals(listOf(first, last), rows(appDirectory).map(Row::elapsed))
        assertEquals(listOf("boot", "session_end"), rows(appDirectory).map(Row::reason))

        val probeFile = probeDirectory.resolve("tunnel-current.log")
        val probeRows = probeFile.readLines()
        assertEquals(2, probeRows.size)
        val shape = Regex("time_ms=[0-9]+ elapsed_ms=[0-9]+ uid=$UID pid=$FIRST_PID source=java stage=diagnostic_probe")
        assertTrue("Probe must retain only the fixed event and caller metadata", probeRows.all(shape::matches))
        assertEquals(2, ShadowLog.getLogsForTag("PhoneTunnel").count { it.msg == "stage=diagnostic_probe" })
        assertTrue("The diagnostic helper must use the supplied private context",
            probeFile.canonicalFile.parentFile != appDirectory.canonicalFile)
    }

    private fun syntheticContext(pid: Int, storage: String = "device-no-backup"): Context {
        val sandbox = Path.of(requireNotNull(System.getProperty("control.incident.sandbox"))).toRealPath()
        val privateRoot = sandbox.resolve(storage)
        Files.createDirectories(privateRoot)
        assertTrue(privateRoot.toRealPath().startsWith(sandbox))
        ShadowProcess.setUid(UID)
        ShadowProcess.setPid(pid)
        assertEquals(UID, Process.myUid())
        assertEquals(pid, Process.myPid())
        return object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getApplicationContext(): Context = this
            override fun createDeviceProtectedStorageContext(): Context = this
            override fun isDeviceProtectedStorage(): Boolean = true
            override fun getNoBackupFilesDir(): File = privateRoot.toFile()
        }
    }

    private fun directory(context: Context): File {
        val expected = context.noBackupFilesDir.resolve("control-diagnostics").canonicalFile
        return requireNotNull(TunnelIncidentLog.directory(context)).canonicalFile.also {
            assertEquals(expected, it)
        }
    }

    private fun record(context: Context, reason: BridgeLifecycleReason, restored: Boolean = false): Long {
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        val elapsed = SystemClock.elapsedRealtime()
        TunnelIncidentLog.service(context, reason, restored)
        return elapsed
    }

    private fun writer(): ThreadPoolExecutor {
        val field = TunnelIncidentLog::class.java.declaredFields.single {
            ThreadPoolExecutor::class.java.isAssignableFrom(it.type)
        }
        field.isAccessible = true
        return field.get(TunnelIncidentLog) as ThreadPoolExecutor
    }

    // Only modeled fields are parsed. Failures never echo a retained row.
    private fun rows(directory: File): List<Row> =
        listOf("tunnel-previous.log", "tunnel-current.log").flatMap { name ->
            val file = directory.resolve(name)
            val text = try {
                Files.readString(file.toPath())
            } catch (_: java.nio.file.NoSuchFileException) {
                return@flatMap emptyList()
            }
            // The polling caller may see the writer in the middle of a row.
            text.lineSequence().takeWhile { it.isNotEmpty() }
                .take(text.count { it == '\n' }).map { line ->
                    val row = rowShape.matchEntire(line) ?: error("Unexpected recorder field or nonnumeric metadata")
                    val stage = row.groupValues[5]
                    val reason = row.groupValues[7]
                    val fields = row.groupValues[6]
                    val relaunch = stage == "launch" && reason == "listener_started" &&
                        fields == " provider=CHATGPT child_generation=7" && row.groupValues[8] == " exception=IOException"
                    val service = stage != "launch" && reason != "listener_started" &&
                        fields.isEmpty() && row.groupValues[8].isEmpty()
                    assertTrue("Unexpected recorder event shape", relaunch || service)
                    Row(row.groupValues[2].toLong(), row.groupValues[3].toInt(), row.groupValues[4].toInt(),
                        stage, reason)
                }.toList()
        }

    private fun assertBounded(directory: File) {
        assertEquals(PosixFilePermissions.fromString("rwx------"),
            Files.getPosixFilePermissions(directory.toPath()))
        val names = directory.list()?.toSet().orEmpty()
        assertTrue("Only bounded current/previous files may remain",
            names == setOf("tunnel-current.log", "tunnel-previous.log"))
        for (name in names) {
            val file = directory.resolve(name)
            assertEquals(PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(file.toPath()))
            assertTrue("Each retained file is at most 16 KiB", file.length() in 1..16_384)
            assertTrue("Each retained file ends on a record boundary", file.readText().endsWith('\n'))
        }
    }

    private fun await(seconds: Long = 5, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("Recorder did not finish the expected write or become idle", condition())
    }

    private data class Row(val elapsed: Long, val uid: Int, val pid: Int, val stage: String, val reason: String)

    companion object {
        private const val UID = 12345
        private const val FIRST_PID = 4321
        private const val SECOND_PID = 4322
        private val rowShape = Regex(
            "time_ms=([0-9]+) elapsed_ms=([0-9]+) uid=([0-9]+) pid=([0-9]+) source=java " +
                "stage=(service-lifecycle|service-restored|launch)" +
                "( provider=CHATGPT child_generation=7)? reason=" +
                "(boot|session_end|listener_started|recreate_in_process|settings_import|" +
                "local_config_refresh|service_destroy|first_create)( exception=IOException)?"
        )

        @JvmStatic fun main(args: Array<String>) {
            require(args.size == 1 && args[0] in setOf("seed", "reopen", "probeAndEnvironment"))
            val result = JUnitCore().run(Request.method(TunnelIncidentLogHostTest::class.java, args[0]))
            result.failures.forEach { System.err.println(it.trace) }
            println("recorder phase=${args[0]} run=${result.runCount} failures=${result.failureCount}" +
                " ignored=${result.ignoreCount} assumptions=${result.assumptionFailureCount}")
            exitProcess(if (result.wasSuccessful() && result.runCount == 1 &&
                result.ignoreCount == 0 && result.assumptionFailureCount == 0) 0 else 1)
        }
    }
}
