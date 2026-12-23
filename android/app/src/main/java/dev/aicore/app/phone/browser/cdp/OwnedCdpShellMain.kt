package dev.aicore.app.phone.browser.cdp

import android.content.Context
import android.os.Process
import android.os.Looper
import android.system.Os
import androidx.annotation.Keep
import dev.aicore.app.phone.browser.BrowserBackend
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import org.json.JSONObject

internal const val CDP_PIPE_LIMIT = 128 * 1024

/** One bounded UTF-8 JSON line. EOF in a partial frame is never accepted as a complete request. */
internal fun readCdpPipeLine(input: InputStream, limit: Int = CDP_PIPE_LIMIT): String? {
    require(limit > 0)
    val bytes = ByteArrayOutputStream()
    while (true) {
        val next = input.read()
        if (next == -1) {
            if (bytes.size() == 0) return null
            throw EOFException("Incomplete CDP pipe frame")
        }
        if (next == '\n'.code) break
        check(bytes.size() < limit) { "CDP pipe frame too large" }
        bytes.write(next)
    }
    return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString()
}

/** Privileged child of control only. Standard input/output are its sole transport; no network listener. */
@Keep
object OwnedCdpShellMain {
    @Keep @JvmStatic fun main(args: Array<String>) {
        var handshakeSent = false
        var startupStage = "helper_start_unavailable"
        try {
            require(args.size == 4 && isCdpProcessIdentity(Process.myUid(), Os.getgid()))
            val ownerPackage = args[0]
            val browserPackage = args[1]
            val expectedUid = args[2].toInt()
            val ownerPid = args[3].toInt()
            require(BrowserBackend.isPackageName(ownerPackage) && BrowserBackend.isPackageName(browserPackage))
            require(ownerPackage != browserPackage && expectedUid >= 10_000 && ownerPid > 0)
            // app_process is not an app process. Unsupported platform context access fails closed.
            startupStage = "platform_context_unavailable"
            // ActivityThread constructs Handler fields; app_process does not prepare Java's main Looper.
            if (Looper.myLooper() == null) Looper.prepareMainLooper()
            check(Looper.myLooper() === Looper.getMainLooper())
            val threadClass = Class.forName("android.app.ActivityThread")
            val thread = threadClass.getMethod("systemMain").invoke(null)
            val system = threadClass.getMethod("getSystemContext").invoke(thread) as Context
            val context = system.createPackageContext(ownerPackage, 0)
            startupStage = "debug_socket_unavailable"
            val service = OwnedCdpUserService(context)
            val ready = service.attachDirect(ownerPid, browserPackage, expectedUid)
            write(JSONObject().put("ready", ready).put("uid", Process.myUid()).put("gid", Os.getgid())
                .put("reason", if (ready) JSONObject.NULL else startupStage))
            handshakeSent = true
            if (!ready) return
            var nextSequence = 0L
            while (true) {
                val line = readCdpPipeLine(System.`in`) ?: return
                val request = JSONObject(line)
                require(request.getLong("seq") == nextSequence)
                val action = request.getString("action")
                val argument = request.getString("argument")
                val text = request.opt("text") as? String
                require(OwnedCdpUserService.validAction(browserPackage, action, argument, text))
                val result = service.executeDirect(ownerPid, browserPackage, action, argument, text)
                write(JSONObject().put("seq", nextSequence++).put("result", result ?: JSONObject.NULL))
            }
        } catch (_: Exception) {
            // Fixed startup states only, never exception/page/form/platform detail.
            if (!handshakeSent) runCatching {
                write(JSONObject().put("ready", false).put("uid", Process.myUid()).put("gid", Os.getgid())
                    .put("reason", startupStage))
            }
        } finally {
            kotlin.system.exitProcess(0)
        }
    }

    private fun write(value: JSONObject) {
        val bytes = value.toString().toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= CDP_PIPE_LIMIT)
        System.out.write(bytes)
        System.out.write('\n'.code)
        System.out.flush()
    }
}
