package dev.aicore.app.phone

import android.content.Context
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Owns the connector for the Android MCP listener, including its idle foreground service. */
internal object PhoneTunnel {
    enum class State(val label: String) {
        STOPPED("Stopped"), STARTING("Connecting tunnel…"), CONNECTED("Tunnel connected"),
        RETRYING("Tunnel disconnected · retrying"), MISSING("Tunnel client missing from this build"),
        NOT_CONFIGURED("Set up the selected tunnel in Settings"),
    }

    private class Running(val process: java.lang.Process, val directory: File, val provider: TunnelProvider,
        val cloudflarePort: Int?) {
        var unhealthySince = SystemClock.elapsedRealtime()
        fun port() = cloudflarePort ?: readHealthPort(directory.resolve("health.url"))
    }

    private val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var app: Context? = null
    @Volatile var state: State = State.STOPPED
        private set
    private var bearer: String? = null
    private var generation = 0L
    private var running: Running? = null
    private var nextDelay = 1L

    fun initialize(context: Context) { app = context.applicationContext }

    fun provider(context: Context): TunnelProvider {
        val name = preferences(context).getString("provider", null)
        return TunnelProvider.entries.firstOrNull { it.name == name } ?: TunnelProvider.CHATGPT
    }

    fun setProvider(context: Context, provider: TunnelProvider) {
        preferences(context).edit().putString("provider", provider.name).apply()
        refresh()
    }

    private fun preferences(context: Context) = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)

    fun listenerChanged(credential: String?) {
        worker.execute {
            if (credential == bearer) return@execute
            bearer = credential
            restart()
        }
    }

    fun refresh() { worker.execute { restart() } }

    private fun restart() {
        val ticket = ++generation
        nextDelay = 1
        if (!closeChild()) {
            state = State.RETRYING
            worker.schedule({ if (ticket == generation) restart() }, 2, TimeUnit.SECONDS)
            return
        }
        if (bearer == null) state = State.STOPPED else {
            state = State.STARTING
            poll(ticket)
        }
    }

    private fun poll(ticket: Long) {
        if (ticket != generation) return
        val credential = bearer ?: return
        val context = app ?: return
        val choice = provider(context)
        var child = running
        if (child != null && !child.process.isAlive) {
            closeChild()
            state = State.RETRYING
            schedule(ticket, nextDelay)
            return
        }
        if (child != null && child.provider != choice) { restart(); return }
        if (child == null) {
            val library = File(context.applicationInfo.nativeLibraryDir)
            val launcher = library.resolve("librc_tunnel_launcher.so")
            val binary = library.resolve(if (choice == TunnelProvider.CHATGPT) "librc_openai_tunnel.so" else "librc_cloudflared.so")
            if (!launcher.canExecute() || !binary.canExecute()) { state = State.MISSING; return }
            val store = TunnelConfigStore(context)
            val chatGpt = if (choice == TunnelProvider.CHATGPT) store.chatGpt() else null
            val cloudflare = if (choice == TunnelProvider.CLOUDFLARE) store.cloudflareToken() else null
            if (chatGpt == null && cloudflare == null) { state = State.NOT_CONFIGURED; return }
            child = runCatching { launch(context, launcher, binary, choice, credential, chatGpt, cloudflare) }.getOrNull()
            running = child
            if (child == null) {
                state = State.RETRYING
                schedule(ticket, nextDelay)
                return
            }
        }
        val ready = child.port()?.let { port ->
            when (child.provider) {
                TunnelProvider.CHATGPT -> get(port, "readyz") != null && hasRecentPoll(get(port, "metrics"))
                TunnelProvider.CLOUDFLARE -> get(port, "ready") != null
            }
        } == true
        val now = SystemClock.elapsedRealtime()
        if (ready) {
            state = State.CONNECTED
            nextDelay = 1
            child.unhealthySince = 0
            schedule(ticket, 10, backOff = false)
        } else {
            if (child.unhealthySince == 0L) child.unhealthySince = now
            val duration = now - child.unhealthySince
            if (duration >= 60_000) {
                state = State.RETRYING
                if (!closeChild()) {
                    worker.schedule({ if (ticket == generation) restart() }, 2, TimeUnit.SECONDS)
                    return
                }
                schedule(ticket, nextDelay)
            } else {
                if (state != State.STARTING || duration >= 30_000) state = State.RETRYING
                schedule(ticket, 2, backOff = false)
            }
        }
    }

    private fun schedule(ticket: Long, seconds: Long, backOff: Boolean = true) {
        if (backOff) nextDelay = (nextDelay * 2).coerceAtMost(30)
        worker.schedule({ poll(ticket) }, seconds, TimeUnit.SECONDS)
    }

    private fun launch(context: Context, launcher: File, binary: File, choice: TunnelProvider, credential: String,
        chatGpt: ChatGptTunnelConfig?, cloudflare: String?): Running {
        val directory = Files.createTempDirectory(deviceStorage(context).cacheDir.toPath(), "rc-tunnel-").toFile()
        try {
            val args = mutableListOf(launcher.path, Process.myPid().toString(), binary.path)
            val env = mutableMapOf("HOME" to directory.path, "TMPDIR" to directory.path,
                "PATH" to "/system/bin", "GODEBUG" to "netdns=cgo", "SSL_CERT_DIR" to "/system/etc/security/cacerts")
            val cloudflarePort = if (chatGpt != null) {
                args += listOf("run", "--control-plane.tunnel-id", chatGpt.tunnelId,
                    "--control-plane.api-key", "env:RC_TUNNEL_API_KEY",
                    "--mcp.server-url", "http://127.0.0.1:8766/mcp",
                    "--mcp.extra-headers", "Authorization: env:RC_TUNNEL_MCP_AUTH",
                    "--mcp.discovery-extra-headers", "Authorization: env:RC_TUNNEL_MCP_AUTH",
                    "--mcp.startup-wait-timeout", "15s", "--health.listen-addr", "127.0.0.1:0",
                    "--health.url-file", directory.resolve("health.url").path)
                chatGpt.organizationId?.let { args += listOf("--control-plane.organization-id", it) }
                env["RC_TUNNEL_API_KEY"] = chatGpt.apiKey
                env["RC_TUNNEL_MCP_AUTH"] = "Bearer $credential"
                null
            } else {
                val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
                args += listOf("tunnel", "--no-autoupdate", "--metrics", "127.0.0.1:$port", "run")
                env["TUNNEL_TOKEN"] = requireNotNull(cloudflare)
                port
            }
            val child = ProcessBuilder(args).directory(directory).apply {
                environment().clear()
                environment().putAll(env)
                redirectInput(File("/dev/null"))
                redirectOutput(File("/dev/null"))
                redirectError(File("/dev/null"))
            }.start()
            return Running(child, directory, choice, cloudflarePort)
        } catch (failure: Exception) {
            directory.deleteRecursively()
            throw failure
        }
    }

    private fun closeChild(): Boolean {
        val child = running ?: return true
        if (child.process.isAlive) {
            child.process.destroyForcibly()
            runCatching { child.process.waitFor(2, TimeUnit.SECONDS) }
        }
        if (child.process.isAlive) return false
        running = null
        child.directory.deleteRecursively()
        return true
    }

    private fun readHealthPort(file: File): Int? {
        if (!file.isFile || file.length() !in 1..96) return null
        val text = runCatching { file.readText().trim() }.getOrNull() ?: return null
        return Regex("http://127\\.0\\.0\\.1:([0-9]{1,5})/?").matchEntire(text)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
    }

    private fun get(port: Int, path: String): String? = runCatching {
        val connection = URL("http://127.0.0.1:$port/$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.connectTimeout = 1200
            connection.readTimeout = 1200
            connection.instanceFollowRedirects = false
            if (connection.responseCode != 200) null else if (path != "metrics") "" else {
                connection.inputStream.use { stream ->
                    val bytes = ByteArray(256 * 1024)
                    var offset = 0
                    while (offset < bytes.size) {
                        val count = stream.read(bytes, offset, bytes.size - offset)
                        if (count <= 0) break
                        offset += count
                    }
                    String(bytes, 0, offset, Charsets.UTF_8)
                }
            }
        } finally { connection.disconnect() }
    }.getOrNull()

    private val pollMetric = Regex("(?m)^commands_poll_last_successful_timestamp_seconds(?:\\{[^\\r\\n]*\\})?[ \\t]+(\\S+)")
    private fun hasRecentPoll(metrics: String?): Boolean {
        val now = System.currentTimeMillis() / 1000.0
        return metrics != null && pollMetric.findAll(metrics).any {
            val seconds = it.groupValues[1].toDoubleOrNull() ?: 0.0
            seconds > 0.0 && now - seconds in -30.0..180.0
        }
    }
}
