package dev.aicore.app.phone

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.aicore.app.BuildConfig
import dev.aicore.app.R
import java.io.InputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Owns the connector for the Android MCP listener, including its idle foreground service. */
internal object PhoneTunnel {
    enum class State(val label: String, private val labelResource: Int) {
        STOPPED("Stopped", R.string.rc_diag_tunnel_stopped), STARTING("Connecting tunnel…", R.string.rc_diag_tunnel_connecting), CONNECTED("Tunnel connected", R.string.rc_diag_tunnel_connected),
        RETRYING("Tunnel disconnected · retrying", R.string.rc_diag_tunnel_retrying), MISSING("Tunnel client missing from this build", R.string.rc_diag_tunnel_missing),
        NOT_CONFIGURED("Set up the selected tunnel in Settings", R.string.rc_diag_tunnel_setup);

        fun label(context: Context): String = context.getString(labelResource)
    }

    private class Running(val process: java.lang.Process, val directory: File, val provider: TunnelProvider,
        val cloudflarePort: Int?) {
        var unhealthySince = SystemClock.elapsedRealtime()
        fun port() = cloudflarePort ?: readHealthPort(directory.resolve("health.url"))
    }

    private val worker = PhoneTunnelScheduler(stopped = {
        state == State.STOPPED && bearer == null && running == null
    })
    @Volatile private var app: Context? = null
    @Volatile var state: State = State.STOPPED
        private set
    private var bearer: String? = null
    private var generation = 0L
    private var running: Running? = null
    private var nextDelay = 1L

    fun initialize(context: Context) {
        if (BuildConfig.PRIVATE_CHATGPT_BOOTSTRAP) TunnelConfigStore(context).seedPrivateChatGpt()
        app = context.applicationContext
        PhoneAppTools.initialize(context)
    }

    fun provider(context: Context): TunnelProvider = provider(context, pendingSettingsImportWhenUnlocked(context))

    private fun provider(context: Context, pending: File?): TunnelProvider {
        val name = tunnelProviderBeforeSettingsRecovery(context, pending) {
            preferences(context).getString("provider", null)
        }
        return TunnelProvider.entries.firstOrNull { it.name == name } ?: TunnelProvider.CHATGPT
    }

    fun setProvider(context: Context, provider: TunnelProvider) {
        preferences(context).edit().putString("provider", provider.name).apply()
        refresh()
    }

    fun hasConfiguration(context: Context, provider: TunnelProvider): Boolean {
        val pending = pendingSettingsImportWhenUnlocked(context)
        return CommittedPhoneSettings.access {
            if (settingsRouteRecoveryRequired(context, pending)) return@access false
            val store = TunnelConfigStore(context)
            when (provider) {
                TunnelProvider.CHATGPT -> store.chatGpt() != null
                TunnelProvider.CLOUDFLARE -> store.cloudflareToken() != null &&
                    runCatching { store.cloudflareOAuthForExport() != null }.getOrDefault(false)
            }
        }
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
        val pending = pendingSettingsImportWhenUnlocked(context)
        val (choice, chatGpt, cloudflare) = CommittedPhoneSettings.access {
            val recovering = settingsRouteRecoveryRequired(context, pending)
            val provider = if (recovering) running?.provider ?: provider(context, pending) else provider(context, pending)
            val store = if (running == null && !recovering) TunnelConfigStore(context) else null
            Triple(provider, store?.takeIf { provider == TunnelProvider.CHATGPT }?.chatGpt(),
                store?.takeIf { provider == TunnelProvider.CLOUDFLARE }?.cloudflareToken())
        }
        var child = running
        if (child != null && !child.process.isAlive) {
            Log.w("PhoneTunnel", "stage=child-exit provider=${child.provider.name} exit=${child.process.exitValue()}")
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
            if (chatGpt == null && cloudflare == null) { state = State.NOT_CONFIGURED; return }
            child = try {
                launch(context, launcher, binary, choice, credential, chatGpt, cloudflare)
            } catch (failure: Exception) {
                Log.w("PhoneTunnel", "stage=launch provider=${choice.name} exception=${failure.javaClass.simpleName}")
                null
            }
            running = child
            if (child == null) {
                state = State.RETRYING
                schedule(ticket, nextDelay)
                return
            }
        }
        val ready = child.port()?.let { port ->
            when (child.provider) {
                TunnelProvider.CHATGPT -> healthy(port, "readyz") && healthy(port, "metrics")
                TunnelProvider.CLOUDFLARE -> healthy(port, "ready")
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
                Log.w("PhoneTunnel", "stage=health-timeout provider=${child.provider.name}")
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
                    "--mcp.server-url", PhoneRuntimeEndpoints.current.mcpUrl,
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

    private fun healthy(port: Int, path: String): Boolean = runCatching {
        val connection = URL("http://127.0.0.1:$port/$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.connectTimeout = 1200
            connection.readTimeout = 1200
            connection.instanceFollowRedirects = false
            connection.responseCode == 200 && (path != "metrics" || connection.inputStream.use {
                val deadline = SystemClock.elapsedRealtime() + 1200
                hasRecentTunnelPoll(it, System.currentTimeMillis() / 1000.0) {
                    SystemClock.elapsedRealtime() >= deadline
                }
            })
        } finally { connection.disconnect() }
    }.getOrDefault(false)
}

private const val pollMetricName = "commands_poll_last_successful_timestamp_seconds"
private val pollMetric = Regex("""^commands_poll_last_successful_timestamp_seconds(?:\{[^\r\n]*\})?[ \t]+(\S+)""")

internal fun hasRecentTunnelPoll(input: InputStream, now: Double, expired: () -> Boolean = { false }): Boolean {
    val chunk = ByteArray(8192)
    val line = ByteArray(16 * 1024)
    var remaining = 4 * 1024 * 1024
    var length = 0
    var skipped = false

    fun recent(): Boolean {
        if (skipped || length < pollMetricName.length) return false
        val sample = pollMetric.find(String(line, 0, length, Charsets.UTF_8)) ?: return false
        val seconds = sample.groupValues[1].toDoubleOrNull() ?: return false
        return seconds > 0.0 && now - seconds in -30.0..180.0
    }

    while (remaining > 0 && !expired()) {
        val count = input.read(chunk, 0, minOf(chunk.size, remaining))
        if (expired()) return false
        if (count < 0) return recent()
        if (count == 0) return false
        remaining -= count
        for (index in 0 until count) {
            val byte = chunk[index]
            if (byte == 10.toByte()) {
                if (recent()) return true
                length = 0
                skipped = false
            } else if (!skipped) {
                if (length == line.size || (length < pollMetricName.length && byte.toInt() != pollMetricName[length].code)) {
                    skipped = true
                } else {
                    line[length++] = byte
                }
            }
        }
    }
    // The limit may split a timestamp. Only complete samples count as healthy.
    return false
}
