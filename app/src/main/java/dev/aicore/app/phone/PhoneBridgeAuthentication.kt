package dev.aicore.app.phone

import android.content.Context
import android.os.UserManager
import android.os.Process
import android.system.Os
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** Authentication is captured at listener startup, never from the Settings draft or a pairing key. */
internal object PhoneBridgeAuthentication {
    @Volatile var isOAuthRunning: Boolean = false
        private set

    fun start(context: Context, bearer: String, pairingToken: String, files: String): Boolean =
        CommittedPhoneSettings.access {
            if (settingsRouteRecoveryRequired(context, pendingSettingsImportWhenUnlocked(context))) return@access false
            val oauth = PhoneTunnel.provider(context) == TunnelProvider.CLOUDFLARE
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
            val endpoints = PhoneRuntimeEndpoints.current
            val started = PhoneBridgeNative.startWithAuth(bearer, pairingToken, files, PhoneAppTools::class.java,
                endpoints.mcpPort, endpoints.pairPort, auth.toString())
            if (started) isOAuthRunning = oauth
            started
        }

    fun stop() {
        try { PhoneBridgeNative.stop() } finally { isOAuthRunning = false }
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
