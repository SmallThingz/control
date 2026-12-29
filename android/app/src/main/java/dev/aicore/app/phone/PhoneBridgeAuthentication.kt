package dev.aicore.app.phone

import android.view.View
import android.app.Activity
import android.app.KeyguardManager
import android.os.Looper
import android.content.Context
import android.os.UserManager
import android.os.Process
import android.system.Os
import android.util.AtomicFile
import org.json.JSONObject
import org.json.JSONArray
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import java.io.File
import java.nio.file.Files

/** Keep the immutable lease/consent model independent of Android/JNI lifecycle actions. */
internal fun PendingOAuthLease.closeGate(): Boolean = PhoneBridgeAuthentication.closeOAuthGate(this)

/** Android wiring stays outside the ownership state machine, so the same implementation is host-testable. */
internal val LocalPhoneBridge.Companion.shared: LocalPhoneBridge get() = PhoneBridgeAuthentication.localBridge
internal fun LocalPhoneBridge.beginPendingOAuth(owner: Any, context: Context, bearer: String,
    pairingToken: String): PendingOAuthLease? = reservePendingOAuth(owner, bearer, pairingToken) {
    PhoneBridgeAuthentication.beginPendingOAuth(context, bearer, pairingToken)
}

/** Authentication is captured at listener startup, never from the Settings draft or a pairing key. */
internal object PhoneBridgeAuthentication {
    internal val localBridge: LocalPhoneBridge by lazy {
        LocalPhoneBridge(PhoneAppTools::startBridge, ::stop, PhoneBridgeNative::isRunning, PhoneTunnel::listenerChanged,
            closePending = ::closeOAuthGate, stopPending = ::stopOwnedListener, currentOAuthLease = ::currentOAuthLease)
    }
    @Volatile var isOAuthRunning: Boolean = false
        private set
    @Volatile var activeLocalEndpoint: LocalMcpEndpoint? = null
        private set

    fun start(context: Context, bearer: String, pairingToken: String, files: String): Boolean =
        CommittedPhoneSettings.access {
            if (settingsRouteRecoveryRequired(context, pendingSettingsImportWhenUnlocked(context))) return@access false
            val provider = PhoneTunnel.provider(context)
            if (provider == TunnelProvider.LOCAL) {
                val local = TunnelConfigStore(context).localEndpoint()
                if (PhoneLocalNetworkAccess.missing(context, local)) throw LocalNetworkPermissionRequired()
                val started = PhoneBridgeNative.startLocal(bearer, pairingToken, files, PhoneAppTools::class.java,
                    local.host, local.port, PhoneRuntimeEndpoints.current.pairPort, local.publicOrigin)
                if (!started) throw LocalListenerUnavailable()
                activeLocalEndpoint = local
                isOAuthRunning = false
                return@access true
            }
            val oauth = provider == TunnelProvider.CLOUDFLARE
            if (oauth && TunnelConfigStore(context).cloudflareMode() == CloudflareConnectionMode.QUICK) return@access false
            val auth = try {
                if (oauth) {
                    check(context.getSystemService(UserManager::class.java)?.isUserUnlocked == true)
                    val stored = checkNotNull(TunnelConfigStore(context).cloudflareOAuthForExport())
                    check(stored.config.ownerKey != bearer && stored.config.ownerKey != pairingToken)
                    val directory = privateDirectory(privateDirectory(context.noBackupFilesDir, "cloudflare-oauth"), stored.generation)
                    val owner = File(directory, "owner.key")
                    check(listOf(owner, File(owner.path + ".bak"), File(owner.path + ".new")).none { Files.isSymbolicLink(it.toPath()) })
                    val record = AtomicFile(owner)
                    if (owner.exists() || File(owner.path + ".bak").exists()) {
                        val retained = if (File(owner.path + ".bak").exists()) File(owner.path + ".bak") else owner
                        val metadata = Os.stat(retained.path)
                        check(retained.isFile && metadata.st_uid == Process.myUid() && metadata.st_mode and 511 == 384)
                        val bytes = record.openRead().use { readControlBytes(it, 256) }
                        try { check(bytes.toString(Charsets.US_ASCII) == stored.config.ownerKey) }
                        finally { bytes.fill(0) }
                    } else {
                        val bytes = stored.config.ownerKey.toByteArray(Charsets.US_ASCII)
                        val output = record.startWrite()
                        try {
                            Os.fchmod(output.fd, 384)
                            output.write(bytes)
                            record.finishWrite(output)
                        } catch (failure: Exception) {
                            record.failWrite(output)
                            throw failure
                        } finally { bytes.fill(0) }
                    }
                    // Native independently rejects unsafe/corrupt files and retains the existing snapshot.
                    JSONObject().put("mode", "cloudflare_oauth").put("publicOrigin", stored.config.publicOrigin)
                        .put("ownerKeyFile", owner.absolutePath)
                        .put("tokenStateFile", File(directory, "oauth-tokens.json").absolutePath)
                } else JSONObject().put("mode", "static")
            } catch (_: Exception) {
                return@access false
            }
            if (oauth) {
                // Keep the named origin, owner identity and durable grant generation exactly.
                val owner = File(auth.getString("ownerKeyFile"))
                val config = JSONObject().put("ownerKeyFile", owner.absolutePath)
                    .put("tokenStateFile", auth.getString("tokenStateFile")).put("tokenGeneration", owner.parentFile!!.name)
                val lease = beginNativePending(bearer, pairingToken, files, config, null) ?: return@access false
                if (activatePendingOAuth(lease, auth.getString("publicOrigin")) == OAuthActivationResult.READY) return@access true
                stopOwnedListener(lease)
                return@access false
            }
            val endpoints = PhoneRuntimeEndpoints.current
            val started = PhoneBridgeNative.startWithAuth(bearer, pairingToken, files, PhoneAppTools::class.java,
                endpoints.mcpPort, endpoints.pairPort, auth.toString())
            if (started) isOAuthRunning = oauth
            started
        }

    private val pending = AtomicReference<PendingOAuthLease?>(null)

    fun currentOAuthLease(): PendingOAuthLease? = pending.get()?.takeUnless { it.closed.get() }

    private fun beginNativePending(bearer: String, pairingToken: String, files: String, config: JSONObject, directory: File?): PendingOAuthLease? {
        val endpoints = PhoneRuntimeEndpoints.current
        val raw = PhoneBridgeNative.beginPendingOAuth(bearer, pairingToken, files, PhoneAppTools::class.java,
            endpoints.mcpPort, endpoints.pairPort, config.toString()) ?: return null
        val json = JSONObject(raw)
        val nativeLease = json.getString("nativeLease")
        val generation = json.getLong("generation")
        try {
            val lease = PendingOAuthLease(nativeLease, generation, json.getInt("mcpPort"), json.getInt("pairPort"), directory)
            check(lease.mcpPort == endpoints.mcpPort && lease.pairPort == endpoints.pairPort)
            check(pending.compareAndSet(null, lease))
            isOAuthRunning = true
            return lease
        } catch (_: Exception) {
            PhoneBridgeNative.closeOAuthGate(nativeLease, generation)
            PhoneBridgeNative.stopOwnedListener(nativeLease, generation)
            return null
        }
    }

    fun beginPendingOAuth(context: Context, bearer: String, pairingToken: String): PendingOAuthLease? =
        CommittedPhoneSettings.access {
            if (settingsRouteRecoveryRequired(context, pendingSettingsImportWhenUnlocked(context)) ||
                PhoneTunnel.provider(context) != TunnelProvider.CLOUDFLARE ||
                TunnelConfigStore(context).cloudflareMode() != CloudflareConnectionMode.QUICK ||
                context.getSystemService(UserManager::class.java)?.isUserUnlocked != true ||
                pending.get() != null || PhoneBridgeNative.isRunning()) return@access null
            var directory: File? = null
            var receipt: PendingOAuthLease? = null
            try {
                val generation = UUID.randomUUID().toString()
                val parent = privateDirectory(context.noBackupFilesDir, "quick-oauth")
                val fresh = File(parent, generation)
                check(fresh.mkdir()) // Never reuse or clean an existing generation.
                directory = fresh
                Os.chmod(fresh.path, 448)
                privateDirectory(parent, generation)
                val owner = File(directory, "owner.key")
                check(owner.createNewFile())
                Os.chmod(owner.path, 384)
                val random = ByteArray(32).also(SecureRandom()::nextBytes)
                val key = random.joinToString("") { "%02x".format(it) }
                random.fill(0)
                check(key != bearer && key != pairingToken)
                owner.outputStream().use { output -> output.write(key.toByteArray(Charsets.US_ASCII)); output.fd.sync() }
                val config = JSONObject().put("ownerKeyFile", owner.absolutePath)
                    .put("tokenStateFile", File(directory, "oauth-tokens.json").absolutePath).put("tokenGeneration", generation)
                receipt = beginNativePending(bearer, pairingToken, context.filesDir.canonicalPath, config, directory)
                receipt
            } catch (_: Exception) {
                receipt?.let { PhoneBridgeNative.closeOAuthGate(it.nativeLease, it.generation); PhoneBridgeNative.stopOwnedListener(it.nativeLease, it.generation) }
                null
            } finally {
                if (pending.get() !== receipt || receipt == null) directory?.deleteRecursively()
            }
        }

    fun activatePendingOAuth(lease: PendingOAuthLease, canonicalOrigin: String): OAuthActivationResult {
        if (pending.get() !== lease || lease.closed.get()) return OAuthActivationResult.STALE
        val result = OAuthActivationResult.entries.getOrNull(PhoneBridgeNative.activatePendingOAuth(lease.nativeLease, lease.generation, canonicalOrigin))
            ?: OAuthActivationResult.PREPARE_FAILED
        if (result == OAuthActivationResult.INVALID_ORIGIN || result == OAuthActivationResult.PREPARE_FAILED) closeOAuthGate(lease)
        return if (lease.closed.get() && result == OAuthActivationResult.READY) OAuthActivationResult.STALE else result
    }

    /** Safe on the child exit waiter: revoke before enqueuing any worker cleanup. */
    fun closeOAuthGate(lease: PendingOAuthLease): Boolean {
        lease.closed.set(true)
        return PhoneBridgeNative.closeOAuthGate(lease.nativeLease, lease.generation)
    }

    fun stopOwnedListener(lease: PendingOAuthLease): Boolean {
        closeOAuthGate(lease)
        val stopped = PhoneBridgeNative.stopOwnedListener(lease.nativeLease, lease.generation)
        if (stopped && pending.compareAndSet(lease, null)) {
            isOAuthRunning = false
            lease.storageDirectory?.deleteRecursively()
        }
        return stopped
    }

    fun pendingOAuthConsents(lease: PendingOAuthLease, session: String): List<PendingOAuthConsent> {
        if (pending.get() !== lease || lease.closed.get()) return emptyList()
        val raw = PhoneBridgeNative.pendingOAuthConsents(lease.nativeLease, lease.generation, session) ?: return emptyList()
        return runCatching {
            val values = JSONArray(raw)
            List(values.length()) { index ->
                val item = values.getJSONObject(index)
                PendingOAuthConsent(lease, item.getString("transaction"), item.getString("capability"), item.getString("session"),
                    item.getString("clientId"), item.getString("origin"), item.getString("resource"),
                    item.getString("redirectUri"), item.getString("scope"),
                    android.os.SystemClock.elapsedRealtime() + item.getLong("expiresInMillis").coerceIn(0, 300_000))
            }
        }.getOrDefault(emptyList())
    }

    /** The owning PhoneSession supplies a closure over its exact current attached Presentation,
     * owned modal surface/offer, and native session id. Invoke only from its Allow/Deny surface. */
    fun decideOAuthConsent(owner: PhoneSession, activity: Activity, surface: View, consent: PendingOAuthConsent,
        allow: Boolean, currentPresentation: (String) -> Boolean): Boolean {
        val lease = consent.lease
        if (android.os.SystemClock.elapsedRealtime() >= consent.expiresAtElapsedRealtimeMillis) return false
        // currentPresentation rechecks the exact owner/body/consent through the
        // Presentation's ownsOAuthConsentSurface proof. Ordinary Dialog windows have their
        // own token; comparing it with the Activity decor rejects legitimate modals.
        if (Looper.myLooper() != Looper.getMainLooper() || PhoneSession.current !== owner || !owner.active ||
            activity.isFinishing || activity.isDestroyed || !surface.isAttachedToWindow || !surface.isShown || !surface.hasWindowFocus() ||
            surface.windowToken == null ||
            activity.getSystemService(UserManager::class.java)?.isUserUnlocked != true ||
            activity.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false ||
            !LocalPhoneBridge.shared.ownsOAuthLease(owner, lease) || pending.get() !== lease || lease.closed.get() ||
            !currentPresentation(consent.session)) return false
        return PhoneBridgeNative.decideOAuthConsent(lease.nativeLease, lease.generation, consent.session, consent.transaction, consent.capability, allow)
    }

    fun stop() {
        val lease = pending.get()
        if (lease != null) { stopOwnedListener(lease); return }
        try { PhoneBridgeNative.stop() } finally {
            isOAuthRunning = false
            activeLocalEndpoint = null
        }
    }

    private fun privateDirectory(parent: File, name: String): File = File(parent, name).also {
        check(!Files.isSymbolicLink(it.toPath()))
        if (!it.exists()) {
            check(it.mkdir())
            Os.chmod(it.path, 448) // 0700; native validates ownership and existing state permissions.
        }
        val metadata = Os.stat(it.path)
        check(it.isDirectory && metadata.st_uid == Process.myUid() && metadata.st_mode and 511 == 448)
    }
}
