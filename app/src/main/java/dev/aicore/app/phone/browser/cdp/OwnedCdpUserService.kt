package dev.aicore.app.phone.browser.cdp

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import androidx.annotation.Keep
import dev.aicore.app.phone.browser.BrowserAddress
import dev.aicore.app.phone.browser.BrowserBackend
import org.json.JSONArray
import org.json.JSONObject

internal enum class OwnedCdpAction(val wire: String, val historyOffset: Int = 0) {
    OPEN("cdp_open"), BACK("cdp_back", -1), FORWARD("cdp_forward", 1), RELOAD("cdp_reload");

    fun accepts(url: String): Boolean = if (this == OPEN) validCdpUrl(url) else url.isEmpty()
}

internal fun validCdpUrl(url: String): Boolean = url.length in 1..2048 &&
    BrowserAddress.navigationUri(url)?.scheme.equals("https", ignoreCase = true)

/** Started by an authorized Shizuku broker. One attachment is confined to the caller and selected browser. */
@Keep
class OwnedCdpUserService @Keep constructor(private val context: Context) : Binder() {
    private val ownerUid = context.applicationInfo.uid

    private sealed interface Attachment {
        val callerPid: Int

        data class Owned(
            override val callerPid: Int, val transport: OwnedCdpTransport, val pageId: String,
        ) : Attachment

        data class Installed(
            override val callerPid: Int,
            val browser: InstalledBrowserAttachment,
            val browserUid: Int,
            var selectedTarget: String? = null,
        ) : Attachment
    }

    private var attached: Attachment? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) {
            reply?.writeString(DESCRIPTOR)
            return true
        }
        if (code == DESTROY) {
            check(isCdpBrokerUid(getCallingUid()) || getCallingUid() == ownerUid)
            kotlin.system.exitProcess(0)
        }
        if (code != ATTACH && code != ACTION) return super.onTransact(code, data, reply, flags)
        check(isCdpBrokerUid(Process.myUid()) && getCallingUid() == ownerUid)
        val pid = getCallingPid()
        check(pid > 0 && pid != Process.myPid())
        data.enforceInterface(DESCRIPTOR)
        val packageName = requireNotNull(data.readString())
        require(packageName == BrowserBackend.BUILT_IN || BrowserBackend.isPackageName(packageName))
        check(packageName != BrowserBackend.BUILT_IN || Process.myUid() == SHELL_UID)
        val action = if (code == ACTION) requireNotNull(data.readString()) else ""
        val argument = if (code == ACTION) requireNotNull(data.readString()) else ""
        require(data.dataAvail() == 0 && (code == ATTACH || validAction(packageName, action, argument)))
        val result = synchronized(this) {
            when (code) {
                ATTACH -> if (attached != null) null else runCatching {
                    attach(pid, packageName)?.let { attachment ->
                        attached = attachment
                        JSONObject()
                    }
                }.getOrNull()
                ACTION -> runCatching { execute(pid, packageName, action, argument) }.getOrNull()
                else -> null
            }
        }
        requireNotNull(reply).writeNoException()
        reply.writeString(result?.toString())
        return true
    }

    private fun attach(pid: Int, packageName: String): Attachment? {
        if (packageName == BrowserBackend.BUILT_IN) {
            val transport = OwnedCdpTransport(pid, ownerUid)
            return Attachment.Owned(pid, transport, transport.pageId())
        }
        val deadline = SystemClock.elapsedRealtime() + 3500
        for (endpoint in InstalledCdpEndpoint.discover(context, packageName)) {
            if (SystemClock.elapsedRealtime() >= deadline) break
            val transport = OwnedCdpTransport(0, endpoint.uid, endpoint.socket)
            val browser = runCatching { transport.attachBrowser(packageName) }.getOrNull()
            if (browser != null) return Attachment.Installed(pid, browser, endpoint.uid)
        }
        return null
    }

    private fun execute(pid: Int, packageName: String, action: String, argument: String): JSONObject? {
        val current = attached ?: return null
        if (current.callerPid != pid) return null
        return when (current) {
            is Attachment.Owned -> {
                if (packageName != BrowserBackend.BUILT_IN) return null
                val command = OwnedCdpAction.entries.find { it.wire == action } ?: return null
                JSONObject().takeIf { current.transport.perform(current.pageId, command, argument) }
            }
            is Attachment.Installed -> {
                if (current.browser.packageName != packageName ||
                    InstalledCdpEndpoint.packageUid(context.packageManager, packageName) != current.browserUid
                ) return null
                val (transport, _, path) = current.browser
                if (!transport.browserIsCurrent(packageName, path)) return null
                executeInstalled(current, action, argument)
            }
        }
    }

    private fun executeInstalled(current: Attachment.Installed, action: String, argument: String): JSONObject {
        val (transport, _, path) = current.browser
        return when (action) {
            "cdp_status" -> selectedTarget(current)
            "cdp_tabs" -> {
                val tabs = transport.browserTabs()
                val selection = current.selectedTarget
                if (selection != null && tabs.none { it.id == selection }) current.selectedTarget = null
                tabReport(current, tabs)
            }
            "cdp_select" -> {
                if (transport.browserTabs().none { it.id == argument }) return unavailable()
                current.selectedTarget = argument
                selectedTarget(current)
            }
            OwnedCdpAction.OPEN.wire -> {
                current.selectedTarget = transport.createBrowserTab(path, argument) ?: return unavailable()
                selectedTarget(current)
            }
            else -> {
                val command = OwnedCdpAction.entries.find { it.wire == action } ?: return unavailable()
                val target = current.selectedTarget ?: return unavailable()
                if (transport.browserTabs().none { it.id == target }) {
                    current.selectedTarget = null
                    return unavailable()
                }
                if (transport.perform(target, command, argument)) selectedTarget(current) else unavailable()
            }
        }
    }

    private fun tabReport(current: Attachment.Installed, tabs: List<InstalledBrowserTab>): JSONObject {
        val entries = JSONArray()
        val result = selectedTarget(current).put("tabs", entries).put("truncated", false)
        for (entry in tabs.take(MAX_TABS)) {
            entries.put(JSONObject().put("id", entry.id).put("title", entry.title).put("url", entry.url))
            if (result.toString().encodeToByteArray().size > MAX_TAB_REPORT_BYTES) {
                entries.remove(entries.length() - 1)
                break
            }
        }
        return result.put("truncated", tabs.size > entries.length())
    }

    private fun selectedTarget(current: Attachment.Installed) =
        JSONObject().also { result -> current.selectedTarget?.let { result.put("selected_target", it) } }

    private fun unavailable() = JSONObject().put("unavailable", true)

    companion object {
        private const val MAX_TABS = 40
        // Leave room for the result envelope within the bridge's 32 KiB body limit.
        private const val MAX_TAB_REPORT_BYTES = 24 * 1024
        internal const val SHELL_UID = 2000
        private const val DESCRIPTOR = "dev.aicore.app.phone.browser.cdp.OwnedCdpUserService"
        private const val DESTROY = 16777115
        internal const val ATTACH = IBinder.FIRST_CALL_TRANSACTION
        internal const val ACTION = ATTACH + 1

        internal fun validAction(packageName: String, action: String, argument: String): Boolean {
            if (packageName != BrowserBackend.BUILT_IN) {
                when (action) {
                    "cdp_status", "cdp_tabs" -> return argument.isEmpty()
                    "cdp_select" -> return validCdpTargetId(argument)
                }
            }
            return OwnedCdpAction.entries.find { it.wire == action }?.accepts(argument) == true
        }

        internal fun call(
            binder: IBinder, code: Int, packageName: String, action: String = "", argument: String = "",
        ): JSONObject? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(packageName)
                if (code == ACTION) {
                    data.writeString(action)
                    data.writeString(argument)
                }
                if (!binder.transact(code, data, reply, 0)) return null
                reply.readException()
                return reply.readString()?.let(::JSONObject)
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}
