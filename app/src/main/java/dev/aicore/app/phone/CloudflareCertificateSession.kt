package dev.aicore.app.phone

import java.util.Base64
import org.json.JSONObject
import org.json.JSONTokener

/** Both supported login mechanisms feed the same management operations and journal. */
internal interface CloudflareManagementAuth : AutoCloseable {
    val certificateBinding: CloudflareCertificateBinding? get() = null
    fun access(calls: CloudflareRequestScope): CloudflareSecret
    fun authorize(method: String, path: List<String>): CloudflareCapability? = null
}

internal data class CloudflareCertificateBinding(val accountId: String, val zoneId: String)

/** An endpoint's successful read is never evidence that its write permission was granted. */
internal enum class CloudflareCapability {
    ZONE_DETAILS, TUNNEL_LIST, TUNNEL_CREATE, TUNNEL_CONFIGURATION_READ,
    TUNNEL_CONFIGURATION_WRITE, TUNNEL_TOKEN, DNS_READ, DNS_CREATE,
}

/** Private, in-memory management credential. Login deletes the PEM before handing this
 * session to the wizard; process death needs another attended login. Never export this
 * object, put it in TunnelConfigStore, or reuse it as a connector/Control owner credential.
 *
 * Official pinned sources: credentials/origin_cert.go and credentials/credentials.go
 * at cloudflare/cloudflared tag 2026.10.7. They bind accountID+zoneID and use apiToken as
 * Bearer. No permission list is encoded in the certificate. Each actual endpoint must
 * authorize its own request; the management client returns a typed capability failure
 * on denial, without falling back to CLI create/route or requesting manual credentials.
 */
internal class CloudflareCertificateSession private constructor(
    override val certificateBinding: CloudflareCertificateBinding,
    private var credential: CloudflareSecret?,
) : CloudflareManagementAuth {
    private val scopes = java.util.Collections.newSetFromMap(java.util.WeakHashMap<CloudflareRequestScope, Boolean>())
    @Synchronized override fun access(calls: CloudflareRequestScope): CloudflareSecret {
        calls.check()
        val value = credential ?: throw CloudflareFailure(CloudflareFailure.Kind.LOGIN_REQUIRED)
        scopes.add(calls)
        return value
    }

    override fun authorize(method: String, path: List<String>): CloudflareCapability {
        val account = listOf("accounts", certificateBinding.accountId, "cfd_tunnel")
        val zone = listOf("zones", certificateBinding.zoneId)
        return when {
            path == zone && method == "GET" -> CloudflareCapability.ZONE_DETAILS
            path == zone + "dns_records" && method == "GET" -> CloudflareCapability.DNS_READ
            path == zone + "dns_records" && method == "POST" -> CloudflareCapability.DNS_CREATE
            path == account && method == "GET" -> CloudflareCapability.TUNNEL_LIST
            path == account && method == "POST" -> CloudflareCapability.TUNNEL_CREATE
            path.size == 5 && path.take(3) == account && cloudflareTunnelId(path[3]) -> when {
                path[4] == "configurations" && method == "GET" -> CloudflareCapability.TUNNEL_CONFIGURATION_READ
                path[4] == "configurations" && method == "PUT" -> CloudflareCapability.TUNNEL_CONFIGURATION_WRITE
                path[4] == "token" && method == "GET" -> CloudflareCapability.TUNNEL_TOKEN
                else -> throw CloudflareFailure(CloudflareFailure.Kind.PERMISSION)
            }
            else -> throw CloudflareFailure(CloudflareFailure.Kind.PERMISSION)
        }
    }

    @Synchronized override fun close() {
        credential = null
        scopes.toList().forEach(CloudflareRequestScope::cancel)
        scopes.clear()
    }
    override fun toString() = "CloudflareCertificateSession([redacted])"

    companion object {
        /** Accept only the modern schema re-encoded by pinned login.go, not arbitrary
         * legacy PEM/key material. Source-derived parser controls use synthetic bytes.
         */
        internal fun parse(bytes: ByteArray): CloudflareCertificateSession = cloudflareResponse {
            require(bytes.size in 1..MAX_CERTIFICATE_BYTES)
            require(bytes.all { it.toInt() in 9..13 || it.toInt() in 32..126 })
            val text = String(bytes, Charsets.US_ASCII)
            val match = PEM.matchEntire(text) ?: throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE)
            val encoded = match.groupValues[1].replace("\n", "")
            val decoded = Base64.getDecoder().decode(encoded)
            try {
                require(Base64.getEncoder().encodeToString(decoded) == encoded)
                val json = try { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(decoded)).toString() }
                catch (_: java.nio.charset.CharacterCodingException) { throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE) }
                val tokener = JSONTokener(json)
                val value = tokener.nextValue() as? JSONObject ?: throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE)
                require(tokener.nextClean() == '\u0000')
                val keys = value.keys().asSequence().toSet()
                require(keys == setOf("accountID", "zoneID", "apiToken") ||
                    keys == setOf("accountID", "zoneID", "apiToken", "endpoint"))
                fun field(name: String): String = value.get(name) as? String
                    ?: throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE)
                val account = field("accountID"); val zone = field("zoneID")
                require(cloudflareId(account) && cloudflareId(zone))
                if ("endpoint" in keys && field("endpoint").isNotEmpty())
                    throw CloudflareFailure(CloudflareFailure.Kind.UNSUPPORTED_REGION)
                CloudflareCertificateSession(CloudflareCertificateBinding(account, zone), CloudflareSecret.of(field("apiToken")))
            } finally { decoded.fill(0) }
        }

        internal const val MAX_CERTIFICATE_BYTES = 32 * 1024
        private val PEM = Regex("-----BEGIN ARGO TUNNEL TOKEN-----\\n([A-Za-z0-9+/=\\n]+)-----END ARGO TUNNEL TOKEN-----\\n?")
    }
}
