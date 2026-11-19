package dev.aicore.app.phone.browser.cdp

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import android.util.Base64
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

internal class OwnedCdpTransport(private val pid: Int, private val uid: Int) {
    fun pageId(): String = connect { input, socket ->
        socket.send("GET /json/list HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
        val (status, headers) = input.headers()
        check(status.startsWith("HTTP/1.1 200 "))
        val length = headers["content-length"]?.toIntOrNull() ?: error("Missing target list length")
        val entries = JSONArray(input.readBounded(length).decodeToString())
        check(entries.length() == 1) { "Expected exactly one owned WebView" }
        val page = entries.getJSONObject(0)
        val id = page.getString("id")
        check(page.getString("type") == "page" && id.matches(pageIdPattern))
        check(page.getString("webSocketDebuggerUrl") == "ws://localhost/devtools/page/$id")
        id
    }

    fun perform(id: String, action: OwnedCdpAction, url: String): Boolean = connect { input, socket ->
        require(id.matches(pageIdPattern))
        val key = b64(ByteArray(16).also(random::nextBytes))
        socket.send(
            "GET /devtools/page/$id HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\n" +
                "Connection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: $key\r\n\r\n",
        )
        val (status, headers) = input.headers()
        val accept = b64(MessageDigest.getInstance("SHA-1").digest((key + websocketGuid).encodeToByteArray()))
        check(status.startsWith("HTTP/1.1 101 ") && headers["sec-websocket-accept"] == accept)
        val channel = PageChannel(input, socket)
        when (action) {
            OwnedCdpAction.OPEN -> {
                val reply = channel.call("Page.navigate", JSONObject().put("url", url)) ?: return@connect false
                !reply.has("errorText") && !reply.optBoolean("isDownload") && reply.optString("frameId").isNotEmpty()
            }
            OwnedCdpAction.BACK, OwnedCdpAction.FORWARD, OwnedCdpAction.RELOAD -> {
                val history = channel.call("Page.getNavigationHistory") ?: return@connect false
                val index = history.getInt("currentIndex") + action.historyOffset
                val entry = history.getJSONArray("entries").optJSONObject(index) ?: return@connect false
                val address = entry.getString("url")
                if (address != "about:blank" && !validCdpUrl(address)) return@connect false
                if (action == OwnedCdpAction.RELOAD) channel.call("Page.reload") != null
                else channel.call("Page.navigateToHistoryEntry", JSONObject().put("entryId", entry.getInt("id"))) != null
            }
        }
    }

    private fun <T> connect(operation: (InputStream, LocalSocket) -> T): T = LocalSocket().use { socket ->
        check(pid > 0)
        socket.connect(LocalSocketAddress("webview_devtools_remote_$pid", LocalSocketAddress.Namespace.ABSTRACT))
        val peer = socket.peerCredentials
        check(peer.pid == pid && peer.uid == uid) { "Unexpected WebView socket owner" }
        socket.soTimeout = 750
        val source = BufferedInputStream(socket.inputStream)
        val deadline = SystemClock.elapsedRealtime() + 2500
        val input = object : InputStream() {
            override fun read(): Int {
                check(SystemClock.elapsedRealtime() < deadline) { "WebView debug response timed out" }
                return source.read()
            }
        }
        operation(input, socket)
    }

    private class PageChannel(private val input: InputStream, private val socket: LocalSocket) {
        private var nextId = 1

        fun call(method: String, parameters: JSONObject = JSONObject()): JSONObject? {
            val id = nextId++
            val request = JSONObject().put("id", id).put("method", method).put("params", parameters)
            socket.frame(1, request.toString().encodeToByteArray())
            repeat(24) {
                val reply = JSONObject(input.message(socket).decodeToString())
                if (reply.optInt("id", -1) == id) return reply.optJSONObject("result")
            }
            return null
        }
    }

    private companion object {
        val pageIdPattern = Regex("[a-zA-Z0-9_-]{1,128}")
        val random = SecureRandom()
        const val websocketGuid = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        const val maxBody = 128 * 1024
        fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

        fun LocalSocket.send(request: String) = outputStream.write(request.encodeToByteArray())

        fun InputStream.byte(): Int = read().also { if (it < 0) throw EOFException() }

        fun InputStream.headers(): Pair<String, Map<String, String>> {
            val header = StringBuilder()
            while (header.length < 8192) {
                header.append(byte().toChar())
                if (!header.endsWith("\r\n\r\n")) continue
                val lines = header.substring(0, header.length - 4).split("\r\n")
                val fields = mutableMapOf<String, String>()
                for (line in lines.drop(1)) {
                    check(':' in line)
                    val name = line.substringBefore(':').lowercase(java.util.Locale.ROOT)
                    check(fields.put(name, line.substringAfter(':').trim()) == null)
                }
                return lines.first() to fields
            }
            throw IOException("Oversized WebView debug header")
        }

        fun InputStream.readBounded(length: Int): ByteArray {
            require(length in 0..maxBody)
            return ByteArray(length) { byte().toByte() }
        }

        fun InputStream.message(socket: LocalSocket): ByteArray {
            val message = java.io.ByteArrayOutputStream()
            var started = false
            repeat(32) {
                val header = byte()
                check(header and 0x70 == 0)
                val size = byte()
                check(size and 0x80 == 0)
                val length = when (size) {
                    126 -> (byte() shl 8) or byte()
                    127 -> {
                        var value = 0
                        repeat(8) {
                            check(value <= maxBody shr 8)
                            value = (value shl 8) or byte()
                        }
                        value
                    }
                    else -> size
                }
                val final = header and 0x80 != 0
                val operation = header and 0x0f
                if (operation >= 8) {
                    check(final && length <= 125)
                    val bytes = readBounded(length)
                    when (operation) {
                        8 -> throw EOFException()
                        9 -> socket.frame(10, bytes)
                        10 -> Unit
                        else -> error("Invalid WebView debug frame")
                    }
                } else {
                    check(if (started) operation == 0 else operation == 1)
                    check(length <= maxBody - message.size())
                    message.write(readBounded(length))
                    started = true
                    if (final) return message.toByteArray()
                }
            }
            throw IOException("Oversized WebView debug message")
        }

        fun LocalSocket.frame(opcode: Int, data: ByteArray) {
            check(data.size <= 65535)
            val stream = outputStream
            stream.write(0x80 or opcode)
            if (data.size < 126) stream.write(0x80 or data.size)
            else {
                stream.write(0x80 or 126)
                stream.write(data.size shr 8)
                stream.write(data.size and 255)
            }
            val mask = ByteArray(4).also(random::nextBytes)
            stream.write(mask)
            stream.write(ByteArray(data.size) { index -> (data[index].toInt() xor mask[index % 4].toInt()).toByte() })
        }
    }
}
