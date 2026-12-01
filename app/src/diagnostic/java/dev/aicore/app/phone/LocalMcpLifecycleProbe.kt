package dev.aicore.app.phone

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Process
import android.system.Os
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Exercise two generations of an unpaired Local listener in the diagnostic package's private process. */
class LocalMcpLifecycleProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun callApplicationOnCreate(app: Application) {
        // The normal Application initializes unrelated sessions, tools and notifications.
        if (app.packageName != TARGET) super.callApplicationOnCreate(app)
    }

    override fun onStart() {
        val task = FutureTask(::probe)
        val worker = Thread(task, "local-mcp-probe").apply { isDaemon = true }
        worker.start()
        val result = try {
            task.get(60, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            // JNI start/stop is synchronous. Never call global stop from a competing thread.
            worker.interrupt()
            val completed = runCatching { task.get(3, TimeUnit.SECONDS) }.getOrNull()
            (completed ?: Bundle()).apply {
                putString("failure", "Timeout")
                putBoolean("passed", false)
                if (completed == null) putString("cleanup_status", "unconfirmed")
            }
        } catch (failure: Exception) {
            Bundle().apply {
                putString("failure", (failure.cause ?: failure).javaClass.simpleName)
                putBoolean("passed", false)
            }
        }
        finish(if (result.getBoolean("passed")) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun probe(): Bundle {
        val result = Bundle()
        var scratch: File? = null
        var passed = false
        try {
            result.putString("check", "target")
            val target = targetContext
            val info = target.applicationInfo
            val uid = Process.myUid()
            check(target.packageName == TARGET && context.packageName == TARGET && info.uid == uid &&
                Application.getProcessName() == TARGET && info.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            result.putInt("uid", uid)
            result.putInt("pid", Process.myPid())
            val digest = MessageDigest.getInstance("SHA-256")
            File(info.sourceDir).inputStream().buffered().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val size = input.read(buffer)
                    if (size == -1) break
                    digest.update(buffer, 0, size)
                }
            }
            result.putString("apk_sha256", digest.digest().toHexString())
            result.putString("check", "idle")
            check(!PhoneBridgeNative.isRunning())

            result.putString("check", "private_storage")
            val cache = target.createDeviceProtectedStorageContext().cacheDir
            val root = Files.createTempDirectory(cache.toPath(), "local-mcp-probe-").toFile()
            scratch = root
            val stat = Os.lstat(root.path)
            check(root.canonicalFile.parentFile == cache.canonicalFile && stat.st_uid == uid && stat.st_mode and 511 == 448)

            result.putString("check", "ports")
            val ports = selectPorts()
            val endpoint = URI("http", null, LOOPBACK, ports.mcpPort, "/mcp", null, null).toURL()
            result.putString("host", LOOPBACK)
            result.putInt("mcp_port", ports.mcpPort)
            result.putInt("pair_port", ports.pairPort)
            val random = SecureRandom()
            fun key() = ByteArray(32).also(random::nextBytes).toHexString()
            val first = key()
            val firstPair = key()
            val second = key()
            val secondPair = key()
            check(setOf(first, firstPair, second, secondPair).size == 4)

            fun generation(label: String, bearer: String, pairing: String, verify: () -> Unit) {
                result.putString("check", "${label}_start")
                check(!Thread.currentThread().isInterrupted && !PhoneBridgeNative.isRunning())
                check(PhoneBridgeNative.startLocal(bearer, pairing, root.path, PhoneAppTools::class.java,
                    LOOPBACK, ports.mcpPort, ports.pairPort, null))
                // startLocal returns true only after this call acquired the native slot and bound both sockets.
                try {
                    check(!Thread.currentThread().isInterrupted && PhoneBridgeNative.isRunning())
                    result.putString("check", "${label}_pair")
                    Socket(Proxy.NO_PROXY).use { it.connect(InetSocketAddress(LOOPBACK, ports.pairPort), 1500) }
                    result.putString("check", "${label}_mcp")
                    val report = PhoneMcpCheck.check(bearer, endpoint)
                    check("Phone session stopped." in report)
                    result.putBoolean("${label}_discovery_catalog_mode", true)
                    verify()
                    result.putString("check", "${label}_stop")
                } finally {
                    PhoneBridgeNative.stop()
                    check(!PhoneBridgeNative.isRunning())
                    bindBoth(ports.mcpPort, ports.pairPort)
                    result.putBoolean("${label}_both_ports_released", true)
                }
            }

            generation("first", first, firstPair) {}
            generation("second", second, secondPair) {
                result.putString("check", "old_bearer")
                val code = discoveryStatus(endpoint, first)
                result.putInt("old_bearer_http", code)
                check(code == HttpURLConnection.HTTP_UNAUTHORIZED)
            }
            passed = true
        } catch (failure: Exception) {
            result.putString("failure", failure.javaClass.simpleName)
        } catch (failure: LinkageError) {
            result.putString("failure", failure.javaClass.simpleName)
        } finally {
            val cleaned = scratch?.let { runCatching { it.deleteRecursively() && !it.exists() }.getOrDefault(false) } ?: true
            result.putBoolean("cleanup", cleaned)
            result.putBoolean("passed", passed && cleaned)
        }
        return result
    }

    /** Hold both loopback ports simultaneously. Binding port zero asks the kernel for a free port. */
    private fun bindBoth(mcpPort: Int, pairPort: Int): PhoneRuntimeEndpoints =
        ServerSocket().use { mcp ->
            ServerSocket().use { pair ->
                mcp.reuseAddress = true
                pair.reuseAddress = true
                mcp.bind(InetSocketAddress(LOOPBACK, mcpPort), 1)
                pair.bind(InetSocketAddress(LOOPBACK, pairPort), 1)
                PhoneRuntimeEndpoints(pair.localPort, mcp.localPort)
            }
        }

    private fun selectPorts(): PhoneRuntimeEndpoints {
        val defaults = PhoneRuntimeEndpoints.current
        val reserved = setOf(defaults.mcpPort, defaults.pairPort)
        repeat(8) {
            val ports = bindBoth(0, 0)
            if (ports.mcpPort !in reserved && ports.pairPort !in reserved) return ports
        }
        error("No non-default port pair")
    }

    private fun discoveryStatus(endpoint: URL, bearer: String): Int {
        val method = "server/discover"
        val version = "2026-07-28"
        val body = """{"jsonrpc":"2.0","id":1,"method":"$method","params":{"_meta":{
            "io.modelcontextprotocol/protocolVersion":"$version","io.modelcontextprotocol/clientCapabilities":{},
            "io.modelcontextprotocol/clientInfo":{"name":"local-mcp-probe","version":"1"}}}}""".toByteArray(Charsets.UTF_8)
        val connection = endpoint.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 2000
            connection.readTimeout = 3000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $bearer")
            connection.setRequestProperty("Mcp-Method", method)
            connection.setRequestProperty("MCP-Protocol-Version", version)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json, text/event-stream")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            return connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TARGET = "app.smallthingz.control.diagnostic"
        const val LOOPBACK = "127.0.0.1"
    }
}
