package dev.aicore.app.phone.browser.cdp

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import androidx.annotation.Keep
import dev.aicore.app.phone.browser.BrowserAddress
import java.util.concurrent.atomic.AtomicReference

internal enum class OwnedCdpAction(val wire: String, val historyOffset: Int = 0) {
    OPEN("cdp_open"), BACK("cdp_back", -1), FORWARD("cdp_forward", 1), RELOAD("cdp_reload");

    fun accepts(url: String): Boolean = if (this == OPEN) validCdpUrl(url) else url.isEmpty()
}

internal fun validCdpUrl(url: String): Boolean = url.length in 1..2048 &&
    BrowserAddress.navigationUri(url)?.scheme.equals("https", ignoreCase = true)

/** Started by Shizuku under adb shell. Each binding can pin one page in its own caller's process. */
@Keep
class OwnedCdpUserService @Keep constructor(context: Context) : Binder() {
    private val ownerUid = context.applicationInfo.uid
    private data class Attachment(val pid: Int, val transport: OwnedCdpTransport, val pageId: String)
    private val attached = AtomicReference<Attachment?>(null)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) {
            reply?.writeString(DESCRIPTOR)
            return true
        }
        if (code == DESTROY) {
            check(getCallingUid() == SHELL_UID || getCallingUid() == ownerUid)
            kotlin.system.exitProcess(0)
        }
        if (code != ATTACH && code != ACTION) return super.onTransact(code, data, reply, flags)
        check(Process.myUid() == SHELL_UID && getCallingUid() == ownerUid)
        val pid = getCallingPid()
        check(pid > 0 && pid != Process.myPid())
        data.enforceInterface(DESCRIPTOR)
        val result = when (code) {
            ATTACH -> {
                require(data.dataAvail() == 0)
                check(attached.get() == null)
                val transport = OwnedCdpTransport(pid, ownerUid)
                val id = runCatching { transport.pageId() }.getOrNull()
                id != null && attached.compareAndSet(null, Attachment(pid, transport, id))
            }
            ACTION -> {
                val name = data.readString()
                val action = OwnedCdpAction.entries.find { it.wire == name }
                val url = requireNotNull(data.readString())
                require(action != null && action.accepts(url) && data.dataAvail() == 0)
                val current = attached.get()
                if (current?.pid != pid) false
                else runCatching { current.transport.perform(current.pageId, action, url) }.getOrDefault(false)
            }
            else -> false
        }
        requireNotNull(reply).writeNoException()
        reply.writeInt(if (result) 1 else 0)
        return true
    }

    companion object {
        internal const val SHELL_UID = 2000
        private const val DESCRIPTOR = "dev.aicore.app.phone.browser.cdp.OwnedCdpUserService"
        private const val DESTROY = 16777115
        internal const val ATTACH = IBinder.FIRST_CALL_TRANSACTION
        internal const val ACTION = ATTACH + 1

        internal fun call(binder: IBinder, code: Int, action: OwnedCdpAction? = null, url: String = ""): Boolean {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                if (action != null) {
                    data.writeString(action.wire)
                    data.writeString(url)
                }
                if (!binder.transact(code, data, reply, 0)) return false
                reply.readException()
                return reply.readInt() == 1
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}
