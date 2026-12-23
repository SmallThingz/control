package dev.aicore.app.phone

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Publisher registration, never user-entered credentials. Scope IDs come from the
 * publisher's authenticated /oauth/scopes catalog, not API permission display names.
 * https://developers.cloudflare.com/fundamentals/oauth/create-an-oauth-client/
 */
internal class CloudflarePublisherOAuth(
    val clientId: String,
    redirectUri: String,
    scopes: Set<String>,
    val refreshEnabled: Boolean,
) {
    val redirect: HttpUrl = redirectUri.toHttpUrl()
    val scopes: Set<String> = scopes.toSet()
    init {
        require(clientId.length in 1..256 && clientId.all { it.code in 33..126 })
        require(redirect.isHttps && redirect.username.isEmpty() && redirect.password.isEmpty() &&
            redirect.query == null && redirect.fragment == null && redirect.toString() == redirectUri)
        require(this.scopes.isNotEmpty() && this.scopes.size <= 64 && this.scopes.all {
            it.length in 1..128 && it.all { c -> c.code in 33..126 && c != '"' && c != '\\' }
        })
    }
}

/** No data-class generated toString/copy/component methods for credential values. */
internal class CloudflareSecret private constructor(private val value: String) {
    fun value(): String = value
    override fun toString() = "CloudflareSecret([redacted])"
    companion object {
        fun of(value: String): CloudflareSecret {
            require(value.length in 1..16384 && value.all { it.code in 33..126 })
            return CloudflareSecret(value)
        }
    }
}

internal class CloudflareOAuthTokens(
    val access: CloudflareSecret,
    val refresh: CloudflareSecret?,
    val expiresAtNanos: Long,
    val scopes: Set<String>,
) {
    override fun toString() = "CloudflareOAuthTokens([redacted])"
}

/** In-memory login attempts. Process death intentionally requires a new login.
 * Caller opens begin() in the external browser and supplies its exact App Link callback.
 * No manifest registration or browser/account action occurs in this class.
 */
internal class CloudflareAccountOAuth(
    private val publisher: CloudflarePublisherOAuth,
    private val http: CloudflareManagementHttp = CloudflareManagementHttp(),
    private val now: () -> Long = System::nanoTime,
    private val random: SecureRandom = SecureRandom(),
) {
    private class Attempt(val state: String, val verifier: String, val expires: Long,
        val calls: CloudflareRequestScope = CloudflareRequestScope())
    private val lock = Any()
    private var pending: Attempt? = null
    private var exchanging: Attempt? = null

    fun begin(): String = synchronized(lock) {
        cancelLocked()
        val attempt = Attempt(entropy(), entropy(), now() + TEN_MINUTES)
        pending = attempt
        AUTH.newBuilder().addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", publisher.clientId)
            .addQueryParameter("redirect_uri", publisher.redirect.toString())
            .addQueryParameter("scope", publisher.scopes.sorted().joinToString(" "))
            .addQueryParameter("state", attempt.state)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", encode(MessageDigest.getInstance("SHA-256")
                .digest(attempt.verifier.toByteArray(Charsets.US_ASCII))))
            .build().toString()
    }

    fun cancel() = synchronized(lock) { cancelLocked() }
    private fun cancelLocked() {
        pending?.calls?.cancel(); exchanging?.calls?.cancel()
        pending = null; exchanging = null
    }

    /** Blocking HTTP; dispatch on the setup worker, never the Activity main thread. */
    fun completeCallback(address: String): CloudflareAccountSession {
        val callback = try { address.toHttpUrl() } catch (_: IllegalArgumentException) {
            throw CloudflareFailure(CloudflareFailure.Kind.CALLBACK)
        }
        val attempt = synchronized(lock) {
            val candidate = pending ?: throw CloudflareFailure(CloudflareFailure.Kind.CALLBACK)
            if (now() - candidate.expires >= 0) {
                cancelLocked(); throw CloudflareFailure(CloudflareFailure.Kind.EXPIRED_LOGIN)
            }
            val base = callback.newBuilder().query(null).fragment(null).build()
            val state = callback.queryParameterValues("state").singleOrNull()
            if (base != publisher.redirect || callback.fragment != null || state == null ||
                !MessageDigest.isEqual(state.toByteArray(Charsets.UTF_8), candidate.state.toByteArray(Charsets.US_ASCII)))
                throw CloudflareFailure(CloudflareFailure.Kind.CALLBACK)
            pending = null // A matching callback is consumed even on denial/malformed code.
            if (callback.queryParameterNames.any { it !in setOf("state", "code", "error", "error_description", "error_uri", "iss") } ||
                callback.queryParameterNames.any { callback.queryParameterValues(it).size != 1 } ||
                callback.queryParameterValues("iss").singleOrNull()?.let { it != "https://dash.cloudflare.com" } == true)
                throw CloudflareFailure(CloudflareFailure.Kind.CALLBACK)
            if (callback.queryParameter("error") != null) throw CloudflareFailure(CloudflareFailure.Kind.DENIED)
            exchanging = candidate
            candidate
        }
        try {
            val code = callback.queryParameterValues("code").singleOrNull()
                ?.takeIf { it.length in 1..8192 && it.all { c -> c.code in 33..126 } }
                ?: throw CloudflareFailure(CloudflareFailure.Kind.CALLBACK)
            val form = FormBody.Builder().add("grant_type", "authorization_code")
                .add("client_id", publisher.clientId).add("redirect_uri", publisher.redirect.toString())
                .add("code", code).add("code_verifier", attempt.verifier).build()
            val tokens = parseTokens(http.oauth(TOKEN, form, attempt.calls), null)
            return synchronized(lock) {
                if (exchanging !== attempt || attempt.calls.cancelled)
                    throw CloudflareFailure(CloudflareFailure.Kind.CANCELLED)
                exchanging = null
                CloudflareAccountSession(this, tokens, now)
            }
        } finally { synchronized(lock) { if (exchanging === attempt) exchanging = null } }
    }

    internal fun refresh(previous: CloudflareOAuthTokens, calls: CloudflareRequestScope): CloudflareOAuthTokens {
        val refresh = previous.refresh
        if (!publisher.refreshEnabled || refresh == null) throw CloudflareFailure(CloudflareFailure.Kind.LOGIN_REQUIRED)
        val form = FormBody.Builder().add("grant_type", "refresh_token")
            .add("client_id", publisher.clientId).add("refresh_token", refresh.value()).build()
        return parseTokens(http.oauth(TOKEN, form, calls), previous)
    }

    private fun parseTokens(value: JSONObject, previous: CloudflareOAuthTokens?): CloudflareOAuthTokens = cloudflareResponse {
        if (!value.getString("token_type").equals("Bearer", ignoreCase = true))
            throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE)
        val seconds = value.getLong("expires_in")
        if (seconds !in 1..31_536_000) throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE)
        val granted = if (value.has("scope")) value.getString("scope").split(' ').filter(String::isNotEmpty).toSet()
            else previous?.scopes ?: publisher.scopes
        if (!granted.containsAll(publisher.scopes)) throw CloudflareFailure(CloudflareFailure.Kind.PERMISSION)
        val refresh = if (publisher.refreshEnabled && value.has("refresh_token"))
            CloudflareSecret.of(value.getString("refresh_token")) else previous?.refresh
        CloudflareOAuthTokens(CloudflareSecret.of(value.getString("access_token")), refresh,
            now() + seconds * 1_000_000_000L, granted.toSet())
    }

    private fun entropy() = ByteArray(32).also(random::nextBytes).let(::encode)
    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    companion object {
        private const val TEN_MINUTES = 600_000_000_000L
        private val AUTH = "https://dash.cloudflare.com/oauth2/auth".toHttpUrl()
        private val TOKEN = "https://dash.cloudflare.com/oauth2/token".toHttpUrl()
    }
}

/** Refresh is serialized and credentials are session-local. A future private account
 * credential store must persist rotated refresh credentials separately from exports;
 * this class deliberately never puts them in TunnelConfigStore or setup results.
 */
internal class CloudflareAccountSession internal constructor(
    private val oauth: CloudflareAccountOAuth,
    tokens: CloudflareOAuthTokens,
    private val now: () -> Long,
) : CloudflareManagementAuth {
    private var tokens: CloudflareOAuthTokens? = tokens
    private var refreshUncertain = false
    @Synchronized override fun access(calls: CloudflareRequestScope): CloudflareSecret {
        calls.check()
        var current = tokens ?: throw CloudflareFailure(CloudflareFailure.Kind.LOGIN_REQUIRED)
        if (refreshUncertain) throw CloudflareFailure(CloudflareFailure.Kind.LOGIN_REQUIRED)
        if (now() - current.expiresAtNanos >= 0) {
            // A lost refresh response may have rotated the credential. Never replay it.
            refreshUncertain = true
            current = oauth.refresh(current, calls)
            tokens = current
            refreshUncertain = false
        }
        return current.access
    }
    @Synchronized override fun close() { tokens = null }
    override fun toString() = "CloudflareAccountSession([redacted])"
}
