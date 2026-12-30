package dev.aicore.app.phone

import android.content.Context
import android.os.Process
import android.os.SystemClock
import dev.aicore.app.BuildConfig
import dev.aicore.app.R
import dev.aicore.app.phone.TunnelIncidentLog.ChildReason
import dev.aicore.app.phone.TunnelIncidentLog.ChildStage
import org.json.JSONObject
import java.io.InputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Owns the connector for the Android MCP listener, including its idle foreground service. */
internal object PhoneTunnel {
    enum class State(val label: String, private val labelResource: Int) {
        STOPPED("Stopped", R.string.rc_diag_tunnel_stopped), STARTING("Connecting tunnel…", R.string.rc_diag_tunnel_connecting), CONNECTED("Tunnel connected", R.string.rc_diag_tunnel_connected),
        RETRYING("Tunnel disconnected · retrying", R.string.rc_diag_tunnel_retrying), MISSING("Tunnel client missing from this build", R.string.rc_diag_tunnel_missing),
        NOT_CONFIGURED("Set up the selected tunnel in Settings", R.string.rc_diag_tunnel_setup),
        DISCONNECTED("Disconnected", R.string.rc_diag_bridge_disconnected);

        fun label(context: Context): String = context.getString(labelResource)
    }

    private class Running(val process: java.lang.Process, val directory: File, val provider: TunnelProvider,
        val cloudflarePort: Int?, val childGeneration: Long) {
        var closeReason: ChildReason? = null
        var reportedControlPlaneRecovery = false
        fun record(stage: ChildStage, reason: ChildReason, exit: Int? = null) =
            TunnelIncidentLog.child(stage, provider, childGeneration, reason, exit)
        var unhealthySince = SystemClock.elapsedRealtime()
        // The existing serial tunnel worker owns this scratch for this child only.
        // Cloudflare/Quick readiness never scans metrics and never allocates it.
        private var pollScratch: TunnelPollScratch? = null
        fun metricsScratch(): TunnelPollScratch = pollScratch ?: TunnelPollScratch().also { pollScratch = it }
        fun port() = cloudflarePort ?: readHealthPort(directory.resolve("health.url"))
    }

    /** One actual PhoneSession and one lease per user Start. Root owns session
     * lifecycle and keys; `owner` is the stable PhoneSession instance.
     * Callbacks run on the tunnel worker and must post UI work, never block it.
     */
    interface QuickOwnerPort {
        fun ownsLease(lease: PendingOAuthLease): Boolean
        /** Complete only after this lease's actual session and matching listener retire.
         * Idempotent for an already retired captured lease; never stop another owner.
         */
        fun retireLease(owner: Any, ticket: Long, lease: PendingOAuthLease, phase: QuickLinkPhase, finished: () -> Unit)
        fun onState(owner: Any, ticket: Long, lease: PendingOAuthLease?, state: State, phase: QuickLinkPhase)
    }
    private class QuickAttempt(val ticket: Long, val lease: PendingOAuthLease) {
        var child: QuickCloudflareConnector.Child? = null
        val failed = AtomicBoolean(false)
        var origin: String? = null
        var unhealthySince = SystemClock.elapsedRealtime()
        var retirementRequested = false
        var retired = false
    }
    private class QuickRun(val owner: Any, val port: QuickOwnerPort, initial: QuickAttempt,
        val onRateLimited: () -> Unit) {
        val link = QuickLinkProgress()
        @Volatile var attempt: QuickAttempt? = initial
        @Volatile var ticket: Long = initial.ticket
        var wake = 0L
        val timer = PhoneTunnelTimerSlot() // serial worker only
    }
    private val quick = AtomicReference<QuickRun?>()
    val quickClosePending: Boolean get() = quick.get()?.link?.phase?.closing == true
    private class QuickEndpoint(val run: QuickRun, val attempt: QuickAttempt, val origin: String)
    private val quickEndpoint = AtomicReference<QuickEndpoint?>()
    data class QuickConnectionDetails(val mcpUrl: String, val fallbackClientId: String)

    val quickConnectionDetails: QuickConnectionDetails? get() = quickEndpoint.get()?.takeIf {
        quick.get() === it.run && it.run.attempt === it.attempt && !it.run.link.phase.closing &&
            !it.attempt.failed.get() && !it.attempt.lease.closed.get()
    }?.let { endpoint ->
        endpoint.attempt.lease.quickFallbackClientId?.let { QuickConnectionDetails("${endpoint.origin}/mcp", it) }
    }

    private val worker = PhoneTunnelScheduler(stopped = {
        state == State.STOPPED && bearer == null && running == null && quick.get() == null
    })
    @Volatile private var app: Context? = null
    private val staticStateEvents = PhoneStaticStateEvents<State> { credential ->
        quick.get() == null && bearer == credential
    }
    @Volatile var state: State = State.STOPPED
        private set(value) {
            field = value
            staticStateEvents.publish(value)
        }
    @Volatile private var bearer: String? = null

    /** An already-paired static owner observes status only, never a new
     * listener/credential. Quick continues using its ticket and lease. */
    fun observeStaticState(credential: String, changed: (State, current: () -> Boolean) -> Unit): AutoCloseable {
        val original = staticStateEvents.observe(credential, changed)
        try {
            worker.execute { staticStateEvents.publish(state) }
        } catch (failure: RuntimeException) {
            original.close()
            throw failure
        }
        return original
    }
    private var generation = 0L
    private val staticTimer = PhoneTunnelTimerSlot() // serial worker only
    // Diagnostic state on the serial worker. One supervisor ticket can launch several children.
    private var childGeneration = 0L
    private var nextLaunchReason = ChildReason.INITIAL
    @Volatile private var running: Running? = null
    private var nextDelay = 1L

    fun initialize(context: Context) {
        TunnelIncidentLog.bind(context)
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
        refresh(ChildReason.PROVIDER_SETTING)
    }

    fun hasConfiguration(context: Context, provider: TunnelProvider): Boolean {
        val pending = pendingSettingsImportWhenUnlocked(context)
        return CommittedPhoneSettings.access {
            if (settingsRouteRecoveryRequired(context, pending)) return@access false
            val store = TunnelConfigStore(context)
            when (provider) {
                TunnelProvider.LOCAL -> runCatching { store.localEndpoint() }.isSuccess
                TunnelProvider.CHATGPT -> store.chatGpt() != null
                TunnelProvider.CLOUDFLARE -> runCatching {
                    store.cloudflareMode() == CloudflareConnectionMode.QUICK ||
                        (store.cloudflareToken() != null && store.cloudflareOAuthForExport() != null)
                }.getOrDefault(false)
            }
        }
    }

    private fun preferences(context: Context) = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)

    fun listenerChanged(credential: String?) {
        worker.execute {
            // Pending/ready Quick leases have an explicit handoff. A delayed legacy
            // notification cannot authorize a connector for that lease.
            quick.get()?.let { run ->
                bearer = credential
                if (credential != null) stopQuick(run.owner)
                return@execute
            }
            if (credential == bearer) return@execute
            val reason = when {
                credential == null -> ChildReason.LISTENER_STOPPED
                bearer == null -> ChildReason.LISTENER_STARTED
                else -> ChildReason.LISTENER_CREDENTIAL_CHANGED
            }
            bearer = credential
            restart(reason)
        }
    }

    fun refresh() = refresh(ChildReason.SETTINGS_REFRESH)

    private fun refresh(reason: ChildReason) {
        quick.get()?.let { stopQuick(it.owner); return }
        worker.execute { restart(reason) }
    }

    /** Call only after the root-owned session has borrowed this exact pending lease.
     * false leaves the rejected lease with the caller for matched retirement.
     */
    @JvmOverloads
    fun startQuick(owner: Any, initialLease: PendingOAuthLease, ownerPort: QuickOwnerPort,
        onRateLimited: () -> Unit = {}): Boolean {
        val context = app ?: return false
        if (initialLease.closed.get() || bearer != null || running != null ||
            !quickSelected(context) || !runCatching { ownerPort.ownsLease(initialLease) }.getOrDefault(false)) return false
        val run = QuickRun(owner, ownerPort, QuickAttempt(0, initialLease), onRateLimited)
        if (!quick.compareAndSet(null, run)) return false
        try {
            worker.execute {
                if (quick.get() !== run) return@execute
                retireStaticTimer()
                val attempt = QuickAttempt(++generation, initialLease)
                run.ticket = attempt.ticket; run.attempt = attempt
                if (run.link.phase.closing) cleanupQuick(run, attempt) else launchQuick(run, attempt)
            }
        } catch (_: Exception) { quick.compareAndSet(run, null); return false }
        return true
    }

    /** Gate revocation precedes queued work, including Stop during launch/activation. */
    fun stopQuick(owner: Any) {
        val run = quick.get()?.takeIf { it.owner === owner } ?: return
        run.link.close(requested = true)
        run.attempt?.lease?.let { runCatching { it.closeGate() } }
        worker.execute {
            if (quick.get() !== run) return@execute
            run.attempt?.let { cleanupQuick(run, it) } ?: finishQuickStop(run)
        }
    }

    private fun quickSelected(context: Context): Boolean = runCatching {
        CommittedPhoneSettings.access {
            val pending = pendingSettingsImportWhenUnlocked(context)
            !settingsRouteRecoveryRequired(context, pending) && provider(context, pending) == TunnelProvider.CLOUDFLARE &&
                TunnelConfigStore(context).cloudflareMode() == CloudflareConnectionMode.QUICK
        }
    }.getOrDefault(false)

    private fun quickCurrent(run: QuickRun, attempt: QuickAttempt): Boolean =
        quick.get() === run && run.attempt === attempt && run.ticket == attempt.ticket &&
            !run.link.phase.closing && !attempt.failed.get() && !attempt.lease.closed.get()

    private fun quickOwned(run: QuickRun, attempt: QuickAttempt): Boolean =
        quickCurrent(run, attempt) && runCatching { run.port.ownsLease(attempt.lease) }.getOrDefault(false)

    private fun launchQuick(run: QuickRun, attempt: QuickAttempt) {
        val context = app
        if (context == null || !quickSelected(context) || !quickOwned(run, attempt)) {
            run.link.close(requested = true); cleanupQuick(run, attempt); return
        }
        publishQuick(run, attempt, State.STARTING, null)
        try {
            // Failed may run synchronously BEFORE launch returns its child. Revoke
            // the captured lease first; installed-child identity is checked later.
            attempt.child = QuickCloudflareConnector.launch(context, attempt.lease.mcpOrigin, attempt.ticket) { ticket, event ->
                if (event is QuickCloudflareConnector.Event.RateLimited) {
                    // The captured grant still belongs to this child after session detach.
                    runCatching { run.onRateLimited() }
                    return@launch
                }
                if (event is QuickCloudflareConnector.Event.Failed) {
                    attempt.failed.set(true)
                    runCatching { attempt.lease.closeGate() }
                    runCatching { TunnelIncidentLog.quickFailure(event.reason) }
                }
                worker.execute {
                    if (quick.get() !== run || run.attempt !== attempt || ticket != attempt.ticket || attempt.child !== event.child)
                        return@execute
                    when (event) {
                        is QuickCloudflareConnector.Event.RateLimited -> Unit
                        is QuickCloudflareConnector.Event.Failed -> cleanupQuick(run, attempt)
                        is QuickCloudflareConnector.Event.Origin -> {
                            if (!quickOwned(run, attempt) || !event.child.isAlive) { cleanupQuick(run, attempt); return@execute }
                            if (attempt.origin != null) { cleanupQuick(run, attempt); return@execute }
                            val activated = runCatching {
                                PhoneBridgeAuthentication.activatePendingOAuth(attempt.lease, event.origin)
                            }.getOrDefault(OAuthActivationResult.PREPARE_FAILED)
                            if (activated != OAuthActivationResult.READY || !quickOwned(run, attempt) || !event.child.isAlive) {
                                cleanupQuick(run, attempt); return@execute
                            }
                            attempt.origin = event.origin
                            pollQuick(run, attempt)
                        }
                    }
                }
            }
            if (!quickOwned(run, attempt) || attempt.child?.isAlive != true) cleanupQuick(run, attempt)
            else pollQuick(run, attempt)
        } catch (_: Exception) {
            // Connector contract: every successfully spawned child returns its owner
            // handle even when monitor startup fails. Exceptions imply no child.
            cleanupQuick(run, attempt)
        }
    }

    private fun pollQuick(run: QuickRun, attempt: QuickAttempt) {
        if (quick.get() !== run || run.attempt !== attempt) return
        val context = app
        if (context == null || !quickSelected(context)) run.link.close(requested = true)
        val child = attempt.child
        if (!quickOwned(run, attempt) || child == null || !child.isAlive) { cleanupQuick(run, attempt); return }
        val healthy = healthy(child.metricsPort, "ready")
        // A child can exit while the bounded health request is in flight.
        if (!quickOwned(run, attempt) || !child.isAlive) { cleanupQuick(run, attempt); return }
        val now = SystemClock.elapsedRealtime()
        if (healthy && attempt.origin != null) {
            attempt.unhealthySince = 0
            publishQuick(run, attempt, State.CONNECTED, attempt.origin)
            scheduleQuick(run, 10) { pollQuick(run, attempt) }
        } else {
            if (attempt.unhealthySince == 0L) attempt.unhealthySince = now
            val elapsed = now - attempt.unhealthySince
            if (elapsed >= 60_000) { cleanupQuick(run, attempt); return }
            publishQuick(run, attempt, State.STARTING, null)
            scheduleQuick(run, 2) { pollQuick(run, attempt) }
        }
    }

    private fun cleanupQuick(run: QuickRun, attempt: QuickAttempt) {
        if (quick.get() !== run || run.attempt !== attempt) return
        retireQuickTimer(run)
        attempt.failed.set(true)
        runCatching { attempt.lease.closeGate() }
        val rateLimited = !run.link.phase.closing && attempt.child?.rateLimitedAfterExitDrain() == true
        val phase = run.link.close(requested = false, rateLimited = rateLimited)
        attempt.child?.closeOutput()
        publishQuick(run, attempt, State.DISCONNECTED, null)
        // Keep the closed listener's ports reserved until the old connector and
        // readers are reaped. Releasing ports earlier could let a surviving child
        // forward its old hostname to a replacement listener on the same port.
        val reaped = attempt.child?.terminateAndReap(2000) ?: true
        if (!reaped) { scheduleQuick(run, 2) { cleanupQuick(run, attempt) }; return }
        attempt.child = null
        if (!attempt.retirementRequested) {
            attempt.retirementRequested = true
            try {
                run.port.retireLease(run.owner, attempt.ticket, attempt.lease, phase) {
                    worker.execute {
                        attempt.retired = true
                        if (quick.get() === run && run.attempt === attempt) cleanupQuick(run, attempt)
                    }
                }
            } catch (_: Exception) { attempt.retirementRequested = false }
        }
        if (!attempt.retired) { scheduleQuick(run, 2) { cleanupQuick(run, attempt) }; return }
        run.attempt = null
        finishQuickStop(run)
    }

    private fun finishQuickStop(run: QuickRun) {
        if (quick.get() !== run || run.attempt != null) return
        retireQuickTimer(run)
        quickEndpoint.set(null)
        state = State.STOPPED
        if (!quick.compareAndSet(run, null)) return
        BridgeAvailabilityService.quickPresentationChanged()
        runCatching { run.port.onState(run.owner, run.ticket, null, State.STOPPED, run.link.phase) }
        if (bearer != null) restart(ChildReason.QUICK_RETIRED)
    }

    private fun publishQuick(run: QuickRun, attempt: QuickAttempt, value: State, origin: String?) {
        if (quick.get() !== run || run.attempt !== attempt) return
        if (origin != null && (!quickOwned(run, attempt) || !run.link.markReady())) return
        // Session polls can observe state before the callback, so publish the endpoint first.
        val previous = quickEndpoint.getAndSet(origin?.let { QuickEndpoint(run, attempt, it) })
        state = value
        runCatching { run.port.onState(run.owner, attempt.ticket, attempt.lease, value, run.link.phase) }
        // Session status can coalesce a readiness loss and recovery back to the same state.
        if (previous?.origin != origin) BridgeAvailabilityService.quickPresentationChanged()
    }

    private fun retireQuickTimer(run: QuickRun) {
        run.wake++
        run.timer.retire()
    }

    private fun scheduleQuick(run: QuickRun, seconds: Long, work: () -> Unit) {
        val wake = ++run.wake
        run.timer.replace(worker, seconds, TimeUnit.SECONDS) {
            if (quick.get() === run && run.wake == wake) work()
        }
    }

    private fun retireStaticTimer() = staticTimer.retire()

    private fun scheduleStatic(ticket: Long, seconds: Long, work: () -> Unit) {
        staticTimer.replace(worker, seconds, TimeUnit.SECONDS) {
            if (ticket == generation && quick.get() == null) work()
        }
    }

    private fun restart(reason: ChildReason) {
        if (quick.get() != null) return
        retireStaticTimer()
        val ticket = ++generation
        nextDelay = 1
        if (!closeChild(reason)) {
            state = State.RETRYING
            scheduleStatic(ticket, 2) { restart(reason) }
            return
        }
        if (bearer == null) state = State.STOPPED else {
            state = State.STARTING
            poll(ticket)
        }
    }

    private fun poll(ticket: Long) {
        if (ticket != generation || quick.get() != null) return
        val credential = bearer ?: return
        val context = app ?: return
        val pending = pendingSettingsImportWhenUnlocked(context)
        var quickMode = false
        val (choice, chatGpt, cloudflare) = CommittedPhoneSettings.access {
            val recovering = settingsRouteRecoveryRequired(context, pending)
            val provider = if (recovering) running?.provider ?: provider(context, pending) else provider(context, pending)
            val store = if (running == null && !recovering) TunnelConfigStore(context) else null
            quickMode = !recovering && provider == TunnelProvider.CLOUDFLARE &&
                TunnelConfigStore(context).cloudflareMode() == CloudflareConnectionMode.QUICK
            Triple(provider, store?.takeIf { provider == TunnelProvider.CHATGPT }?.chatGpt(),
                store?.takeIf { provider == TunnelProvider.CLOUDFLARE && !quickMode }?.cloudflareToken())
        }
        if (quickMode) {
            // A legacy listener notification is not a pending OAuth lease handoff.
            state = State.NOT_CONFIGURED
            if (!closeChild(ChildReason.QUICK_SELECTED)) schedule(ticket, 2, backOff = false)
            return
        }
        if (choice == TunnelProvider.LOCAL) {
            if (running != null && !closeChild(ChildReason.LOCAL_SELECTED)) {
                state = State.RETRYING
                schedule(ticket, 2, backOff = false)
                return
            }
            // listenerChanged is delivered after the native bind succeeds. Local has no connector child.
            state = if (PhoneBridgeAuthentication.activeLocalEndpoint != null) State.CONNECTED else State.NOT_CONFIGURED
            return
        }
        var child = running
        if (child != null && !child.process.isAlive) {
            closeChild(child.closeReason ?: ChildReason.UNREQUESTED_EXIT)
            state = State.RETRYING
            schedule(ticket, nextDelay)
            return
        }
        if (child != null && child.provider != choice) { restart(ChildReason.PROVIDER_CHANGED); return }
        if (child == null) {
            val library = File(context.applicationInfo.nativeLibraryDir)
            val launcher = library.resolve("librc_tunnel_launcher.so")
            val binary = library.resolve(if (choice == TunnelProvider.CHATGPT) "librc_openai_tunnel.so" else "librc_cloudflared.so")
            if (!launcher.canExecute() || !binary.canExecute()) { state = State.MISSING; return }
            if (chatGpt == null && cloudflare == null) { state = State.NOT_CONFIGURED; return }
            val attempt = ++childGeneration
            child = try {
                launch(context, launcher, binary, choice, credential, chatGpt, cloudflare, attempt).also {
                    it.record(ChildStage.START, nextLaunchReason)
                }
            } catch (failure: Exception) {
                TunnelIncidentLog.child(ChildStage.LAUNCH_FAILED, choice, attempt, nextLaunchReason,
                    failure = TunnelIncidentLog.LaunchFailure.classify(failure))
                null
            }
            running = child
            if (child == null) {
                state = State.RETRYING
                schedule(ticket, nextDelay)
                return
            }
        }
        val port = child.port()
        val locallyReady = child.provider == TunnelProvider.CHATGPT && port != null && healthy(port, "readyz")
        val ready = port != null && when (child.provider) {
            TunnelProvider.CHATGPT -> locallyReady && healthy(port, "metrics", child.metricsScratch())
            TunnelProvider.CLOUDFLARE -> healthy(port, "ready")
            TunnelProvider.LOCAL -> false
        }
        val now = SystemClock.elapsedRealtime()
        if (ready) {
            state = State.CONNECTED
            if (child.reportedControlPlaneRecovery) {
                child.reportedControlPlaneRecovery = false
                child.record(ChildStage.RECOVERED, ChildReason.CONTROL_PLANE_HEALTHY)
            }
            nextDelay = 1
            child.unhealthySince = 0
            schedule(ticket, 10, backOff = false)
        } else {
            if (child.unhealthySince == 0L) child.unhealthySince = now
            val duration = now - child.unhealthySince
            if (duration >= 60_000) {
                // A lost upstream connection can leave the last successful poll stale. The client
                // already retries in place. Replacing it here also terminates active deliveries.
                if (locallyReady && port != null && healthy(port, "health/control-plane")) {
                    state = State.RETRYING
                    if (!child.reportedControlPlaneRecovery) {
                        child.reportedControlPlaneRecovery = true
                        child.record(ChildStage.RETRYING, ChildReason.CONTROL_PLANE_RECOVERING)
                    }
                    child.unhealthySince = now
                    schedule(ticket, 2, backOff = false)
                    return
                }
                val reason = if (locallyReady) ChildReason.POLL_STALLED else ChildReason.LOCAL_READINESS
                child.record(ChildStage.HEALTH_TIMEOUT, reason)
                state = State.RETRYING
                if (!closeChild(reason)) {
                    scheduleStatic(ticket, 2) { restart(reason) }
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
        scheduleStatic(ticket, seconds) { poll(ticket) }
    }

    private fun launch(context: Context, launcher: File, binary: File, choice: TunnelProvider, credential: String,
        chatGpt: ChatGptTunnelConfig?, cloudflare: String?, attempt: Long): Running {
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
            TunnelIncidentLog.configureLauncherEnvironment(context, env)
            val child = ProcessBuilder(args).directory(directory).apply {
                environment().clear()
                environment().putAll(env)
                redirectInput(File("/dev/null"))
                redirectOutput(File("/dev/null"))
                redirectError(File("/dev/null"))
            }.start()
            return Running(child, directory, choice, cloudflarePort, attempt)
        } catch (failure: Exception) {
            directory.deleteRecursively()
            throw failure
        }
    }

    private fun closeChild(reason: ChildReason): Boolean {
        nextLaunchReason = reason
        val child = running ?: return true
        if (child.process.isAlive) {
            if (child.closeReason == null) {
                child.closeReason = reason
                child.record(ChildStage.CLOSE, reason)
            }
            child.process.destroyForcibly()
            runCatching { child.process.waitFor(2, TimeUnit.SECONDS) }
        }
        if (child.process.isAlive) return false
        val exitReason = child.closeReason ?: ChildReason.UNREQUESTED_EXIT
        child.record(ChildStage.EXIT, exitReason, child.process.exitValue())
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

    private fun healthy(port: Int, path: String, metricsScratch: TunnelPollScratch? = null): Boolean = runCatching {
        val connection = URL("http://127.0.0.1:$port/$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.connectTimeout = 1200
            connection.readTimeout = 1200
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            val deadline = SystemClock.elapsedRealtime() + 1200
            connection.responseCode == 200 && when (path) {
                "metrics" -> connection.inputStream.use { input ->
                    hasRecentTunnelPoll(input, System.currentTimeMillis() / 1000.0, checkNotNull(metricsScratch)) { SystemClock.elapsedRealtime() >= deadline }
                }
                "health/control-plane" -> connection.inputStream.use { input ->
                    // The pinned connector caps a component response at 24 KiB.
                    val buffer = ByteArray(24 * 1024 + 1)
                    var used = 0
                    while (used < buffer.size && SystemClock.elapsedRealtime() < deadline) {
                        val count = input.read(buffer, used, buffer.size - used)
                        if (count == -1) return@use chatGptPollerRecovering(JSONObject(String(buffer, 0, used, Charsets.UTF_8)))
                        if (count == 0) return@use false
                        used += count
                    }
                    false
                }
                else -> true
            }
        } finally { connection.disconnect() }
    }.getOrDefault(false)
}

/** Local v0.0.21 control-plane health at the instant the connector took its snapshot. */
internal fun chatGptPollerRecovering(body: JSONObject, now: Instant = Instant.now()): Boolean = runCatching {
    if (body.opt("schema_version") != 1 || body.opt("component") != "control-plane") return false
    val snapshot = Instant.parse(body.getString("snapshot_at"))
    if (Duration.between(snapshot, now).abs() > Duration.ofSeconds(5)) return false
    val observed = Instant.parse(body.getString("observed_at"))
    val age = Duration.between(observed, snapshot).toMillis()
    if (age < 0) return false
    val details = body.getJSONObject("details")
    when (body.getString("state")) {
        "polling" -> {
            val deadline = (details.opt("deadline_seconds") as? Number)?.toDouble() ?: return false
            deadline > 0 && deadline <= 600 && age <= deadline * 1000
        }
        "backoff" -> {
            val retry = Instant.parse(details.getString("next_retry"))
            !snapshot.isAfter(retry) && Duration.between(observed, retry) <= Duration.ofMinutes(1)
        }
        "backpressured", "idle" -> age <= 2_000
        else -> false
    }
}.getOrDefault(false)

private const val pollMetricName = "commands_poll_last_successful_timestamp_seconds"
private val pollMetric = Regex("""^commands_poll_last_successful_timestamp_seconds(?:\{[^\r\n]*\})?[ \t]+(\S+)""")

/** A caller-owned workspace, never shared between concurrent scans. Only the
 * current connector retains it; parser state and used lengths stay per call. */
internal class TunnelPollScratch {
    val chunk = ByteArray(8192)
    val line = ByteArray(16 * 1024)
}

internal fun hasRecentTunnelPoll(input: InputStream, now: Double,
    scratch: TunnelPollScratch = TunnelPollScratch(), expired: () -> Boolean = { false }): Boolean {
    val chunk = scratch.chunk
    val line = scratch.line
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
