package dev.aicore.app.phone.browser.cdp

import android.content.Context
import android.content.pm.PackageManager
import dev.aicore.app.phone.browser.BrowserBackend
import java.io.File

internal data class InstalledCdpEndpoint(val socket: String, val uid: Int) {
    companion object {
        // The documented Chrome endpoint is fixed. Other Chromium browsers may expose
        // a package-specific name. Every candidate still requires peer verification.
        private val socketPattern = Regex("[A-Za-z0-9_.-]{1,85}_devtools_remote(?:_[0-9]{1,10})?")

        fun sockets(packageName: String, unixSockets: Sequence<String>): List<String> {
            if (!BrowserBackend.isPackageName(packageName)) return emptyList()
            return buildList {
                add("chrome_devtools_remote")
                val packageSocket = packageName + "_devtools_remote"
                if (packageSocket.matches(socketPattern)) add(packageSocket)
                unixSockets.take(16_384)
                    .mapNotNull { it.trim().substringAfterLast(' ').takeIf { name -> name.startsWith('@') } }
                    .map { it.drop(1) }
                    .filter { it.length <= 107 && it.matches(socketPattern) && !it.startsWith("webview_devtools_remote") }
                    .distinct()
                    .take(32)
                    .forEach { if (it !in this) add(it) }
            }
        }

        fun packageUid(pm: PackageManager, packageName: String): Int? {
            if (!BrowserBackend.isPackageName(packageName)) return null
            return runCatching {
                val app = pm.getApplicationInfo(packageName, 0)
                val owners = pm.getPackagesForUid(app.uid)
                app.uid.takeIf { app.enabled && owners?.singleOrNull() == packageName }
            }.getOrNull()
        }

        fun discover(context: Context, packageName: String): List<InstalledCdpEndpoint> {
            val uid = packageUid(context.packageManager, packageName) ?: return emptyList()
            if (uid == context.applicationInfo.uid) return emptyList()
            val names = runCatching {
                File("/proc/net/unix").useLines { sockets(packageName, it) }
            }.getOrElse { sockets(packageName, emptySequence()) }
            return names.map { InstalledCdpEndpoint(it, uid) }
        }
    }
}

internal data class InstalledBrowserTab(val id: String, val title: String, val url: String)
internal data class InstalledBrowserAttachment(
    val transport: OwnedCdpTransport,
    val packageName: String,
    val browserPath: String,
)

private val targetIdPattern = Regex("[a-zA-Z0-9_-]{1,128}")
private val browserPathPattern = Regex("/devtools/browser(?:/[a-zA-Z0-9_-]{1,128})?")
private val protocolPattern = Regex("1[.][0-9]{1,3}")

internal fun validCdpTargetId(value: String): Boolean = value.matches(targetIdPattern)

internal fun verifiedCdpPeer(expectedUid: Int, pinnedPid: Int, peerUid: Int, peerPid: Int): Boolean =
    peerUid == expectedUid && peerPid > 0 && (pinnedPid == 0 || peerPid == pinnedPid)

internal fun browserDebuggerPath(
    selectedPackage: String, reportedPackage: String, protocol: String, webSocketUrl: String,
): String? {
    if (reportedPackage.isNotEmpty() && reportedPackage != selectedPackage) return null
    if (!protocol.matches(protocolPattern) || !webSocketUrl.startsWith("ws://localhost/")) return null
    return webSocketUrl.removePrefix("ws://localhost").takeIf { it.matches(browserPathPattern) }
}

internal fun supportedCdpPage(url: String): Boolean = url == "about:blank" || validCdpUrl(url)

internal fun cdpBackendAuthorized(
    attachedPackage: String,
    selectedPackage: String,
    cancelled: Boolean,
    granted: () -> Boolean,
): Boolean = !cancelled && attachedPackage == selectedPackage && granted()

internal fun isCdpBrokerUid(uid: Int): Boolean = uid == 0 || uid == OwnedCdpUserService.SHELL_UID
