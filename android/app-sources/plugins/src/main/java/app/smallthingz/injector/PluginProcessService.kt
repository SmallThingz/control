package app.smallthingz.injector

import android.content.Context
import android.os.Binder
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@Keep
class PluginProcessService @Keep constructor(context: Context) : IPluginProcess.Stub() {
    private val owner = context.applicationInfo.uid
    private val used = AtomicBoolean()

    override fun launch(archive: ParcelFileDescriptor, result: ParcelFileDescriptor, installation: String,
                        stateToken: String, hook: String, runtime: String, event: String, inputs: String) {
        if (Binder.getCallingUid() != owner || !used.compareAndSet(false, true)) {
            archive.close()
            result.close()
            return
        }
        Thread {
            ParcelFileDescriptor.AutoCloseInputStream(archive).use { input ->
                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(result)).use { output ->
                    val receipt = runCatching {
                        val base = File(if (android.os.Process.myUid() == 0) "/data/local" else "/data/local/tmp")
                        val staged = File.createTempFile("injector-", ".zip", base)
                        try {
                            android.system.Os.chmod(staged.path, 384)
                            staged.outputStream().use { input.copyTo(it) }
                            PluginProcess.staged(staged, installation, stateToken, hook, runtime, event, su = false, inputs = inputs)
                        } finally { staged.delete() }
                    }.getOrElse { PluginOutput(-1, (it as? PluginUnknown)?.partial ?: byteArrayOf()) }
                    runCatching {
                        output.writeInt(receipt.code)
                        output.writeInt(receipt.bytes.size)
                        output.write(receipt.bytes)
                    }
                }
            }
        }.start()
    }

    override fun destroy() { System.exit(0) }
}
