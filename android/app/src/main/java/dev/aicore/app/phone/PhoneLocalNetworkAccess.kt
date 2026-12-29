package dev.aicore.app.phone

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.net.URI
import java.util.Locale

/** The OS's LAN permission is separate from the authenticated listener and loopback. */
internal object PhoneLocalNetworkAccess {
    const val permission = "android.permission.ACCESS_LOCAL_NETWORK"

    fun requiresListenerGrant(sdk: Int, target: Int, host: String): Boolean =
        sdk >= 37 && target >= 37 && LocalMcpEndpoint.validHost(host) && !host.startsWith("127.")

    fun missing(context: Context, endpoint: LocalMcpEndpoint): Boolean =
        requiresListenerGrant(Build.VERSION.SDK_INT, context.applicationInfo.targetSdkVersion, endpoint.host) &&
            context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED

    /** Only a deliberate omnibox address is considered; never resolve DNS to infer intent. */
    fun requiresBrowserGrant(sdk: Int, target: Int, url: String): Boolean {
        if (sdk < 37 || target < 37) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme !in setOf("http", "https") || uri.rawUserInfo != null) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host == "localhost" || host == "localhost." || host == "[::1]") return false
        if (host.removeSuffix(".").endsWith(".local")) return true
        if (LocalMcpEndpoint.validHost(host)) {
            val parts = host.split('.').map(String::toInt)
            return parts[0] == 10 || (parts[0] == 172 && parts[1] in 16..31) ||
                (parts[0] == 192 && parts[1] == 168) || (parts[0] == 169 && parts[1] == 254)
        }
        // URI already validated the IPv6 literal. ULA and link-local only; no DNS.
        if (host.startsWith("[") && '%' !in host) {
            val first = host.substring(1).substringBefore(':').toIntOrNull(16) ?: return false
            return first in 0xfc00..0xfdff || first in 0xfe80..0xfebf
        }
        return false
    }

    fun missingForBrowser(context: Context, url: String): Boolean =
        requiresBrowserGrant(Build.VERSION.SDK_INT, context.applicationInfo.targetSdkVersion, url) &&
            context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED

    fun requiresExternalBridgeGrant(sdk: Int, target: Int, address: String): Boolean {
        val uri = runCatching { URI(address.trim()) }.getOrNull() ?: return false
        if (uri.scheme != "https" || uri.host == null || uri.rawUserInfo != null ||
            uri.rawQuery != null || uri.rawFragment != null || uri.rawPath.orEmpty() !in setOf("", "/")) return false
        return requiresBrowserGrant(sdk, target, uri.toString())
    }

    fun missingForExternalBridge(context: Context, address: String): Boolean =
        requiresExternalBridgeGrant(Build.VERSION.SDK_INT, context.applicationInfo.targetSdkVersion, address) &&
            context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED

    /** Read only the committed route. Never dispatch a permission prompt from a service. */
    fun missingForSelectedLocal(context: Context): Boolean = runCatching {
        CommittedPhoneSettings.access {
            PhoneTunnel.provider(context) == TunnelProvider.LOCAL &&
                missing(context, TunnelConfigStore(context).localEndpoint())
        }
    }.getOrDefault(false)
}
