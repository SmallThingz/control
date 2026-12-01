package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.system.Os
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** One self-targeted diagnostic. All recorder data belongs to this invocation. */
class TunnelDiagnosticProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun callApplicationOnCreate(app: Application) {
        // The normal Application initializes session UI and cancels stale notifications.
        // This instrumentation only needs the initialized target Context and private storage.
        if (app.packageName != TARGET) super.callApplicationOnCreate(app)
    }

    override fun onStart() {
        val result = Bundle()
        var passed = false
        var scratch: File? = null
        try {
            result.putString("check", "target")
            val target = targetContext
            val info = target.applicationInfo
            val uid = Process.myUid()
            val parent = Process.myPid()
            check(target.packageName == TARGET && context.packageName == TARGET && info.uid == uid &&
                Application.getProcessName() == TARGET && info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            result.putInt("uid", uid)
            result.putInt("pid", parent)
            val digest = MessageDigest.getInstance("SHA-256")
            File(info.sourceDir).inputStream().buffered().use { input ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    digest.update(buf, 0, n)
                }
            }
            result.putString("apk_sha256", digest.digest().toHexString())

            result.putString("check", "private_storage")
            val device = target.createDeviceProtectedStorageContext()
            val root = Files.createTempDirectory(device.cacheDir.toPath(), "launcher-probe-").toFile()
            scratch = root
            // Scope the real recorder's no-backup directory to a fresh device-protected sandbox.
            val probe = object : ContextWrapper(device) {
                override fun getNoBackupFilesDir(): File = root
                override fun getApplicationContext(): Context = this
                override fun createDeviceProtectedStorageContext(): Context = this
            }
            val dir = checkNotNull(TunnelIncidentLog.directory(probe))
            check(dir.canonicalFile.parentFile == root.canonicalFile && Os.stat(dir.path).st_uid == uid)
            val javaLog = File(dir, "tunnel-current.log")
            val nativeLog = File(dir, "launcher.log")
            result.putString("check", "java_receipt")
            TunnelIncidentLog.diagnosticProbe(probe)
            val expected = Regex("""time_ms=[0-9]+ elapsed_ms=[0-9]+ uid=$uid pid=$parent source=java stage=diagnostic_probe""")
            val until = SystemClock.elapsedRealtime() + 3_000
            while (true) {
                if (javaLog.isFile && javaLog.length() in 1..16384 &&
                    javaLog.readLines(Charsets.US_ASCII).singleOrNull()?.matches(expected) == true) break
                check(SystemClock.elapsedRealtime() < until)
                SystemClock.sleep(20)
            }
            result.putString("java_receipt", "verified")

            val launcher = File(info.nativeLibraryDir, "librc_tunnel_launcher.so")
            val binary = File(info.nativeLibraryDir, "librc_openai_tunnel.so")
            val missing = File(root, "absent/librc_openai_tunnel.so")
            val version = File(root, "version.txt")
            check(launcher.canExecute() && binary.canExecute() && !missing.exists())
            fun launch(path: File, vararg args: String): Int {
                val builder = ProcessBuilder(listOf(launcher.path, parent.toString(), path.path) + args)
                    .directory(root).redirectInput(File("/dev/null")).redirectError(File("/dev/null"))
                    .redirectOutput(if (path == binary) version else File("/dev/null"))
                builder.environment().clear()
                TunnelIncidentLog.configureLauncherEnvironment(probe, builder.environment())
                check(builder.environment()["RC_TUNNEL_DIAGNOSTICS_DIR"] == dir.path)
                val child = builder.start()
                try {
                    check(child.waitFor(4, TimeUnit.SECONDS))
                    return child.exitValue()
                } finally {
                    if (child.isAlive) {
                        child.destroyForcibly()
                        check(child.waitFor(1, TimeUnit.SECONDS))
                    }
                }
            }
            fun receipts(): List<String> {
                val stat = Os.lstat(nativeLog.path)
                check(stat.st_uid == uid && stat.st_mode and 511 == 384 && stat.st_size in 1..16384)
                return nativeLog.readLines(Charsets.US_ASCII)
            }
            val attempt = Regex("""time_ms=[0-9]+ stage=launcher_exec_attempt role=chatgpt child_pid=([1-9][0-9]*) parent_pid=$parent errno=0""")
            result.putString("check", "version")
            val versionExit = launch(binary, "--version")
            result.putInt("version_exit", versionExit)
            check(versionExit == 0 && version.length() in 1..1024 &&
                version.readLines().single().matches(Regex("""0\.0\.21 .*flavor=runtime""")))
            result.putString("version", "0.0.21")
            val first = receipts().single()
            val goodPid = checkNotNull(attempt.matchEntire(first)).groupValues[1].toInt()
            result.putInt("version_pid", goodPid)

            result.putString("check", "missing")
            val missingExit = launch(missing)
            result.putInt("missing_exit", missingExit)
            check(missingExit == 126)
            val rows = receipts()
            check(rows.size == 3 && rows[0] == first)
            val badPid = checkNotNull(attempt.matchEntire(rows[1])).groupValues[1].toInt()
            check(badPid != goodPid && rows[2].matches(Regex(
                """time_ms=[0-9]+ stage=launcher_exec_failed role=chatgpt child_pid=$badPid parent_pid=$parent errno=2""")))
            result.putInt("missing_pid", badPid)
            result.putInt("errno", 2)
            result.putString("native_receipt", "verified")
            passed = true
        } catch (failure: Exception) {
            result.putString("failure", failure.javaClass.simpleName)
        } finally {
            val clean = scratch?.deleteRecursively() ?: true
            result.putBoolean("cleanup", clean)
            result.putBoolean("passed", passed && clean)
            finish(if (passed && clean) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
        }
    }

    private companion object {
        const val TARGET = "app.smallthingz.control.diagnostic"
    }
}
