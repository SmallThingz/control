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

internal class OwnedCdpTransport(
    private val pid: Int,
    private val uid: Int,
    private val socketName: String = "webview_devtools_remote_$pid",
) {
    fun pageId(): String {
        val entries = JSONArray(readJson("/json/list"))
        check(entries.length() == 1) { "Expected exactly one owned WebView" }
        return targetId(entries.getJSONObject(0)) ?: error("Invalid owned WebView target")
    }

    fun attachBrowser(packageName: String): InstalledBrowserAttachment {
        val (browserPath, peerPid) = connect { input, socket ->
            val version = JSONObject(readJson(input, socket, "/json/version"))
            val path = browserDebuggerPath(
                packageName, version.optString("Android-Package"), version.optString("Protocol-Version"),
                version.optString("webSocketDebuggerUrl"),
            ) ?: error("Unexpected browser debugger endpoint")
            path to socket.peerCredentials.pid
        }
        val pinned = OwnedCdpTransport(peerPid, uid, socketName)
        check(pinned.withChannel(browserPath) { it.call("Browser.getVersion") } != null)
        return InstalledBrowserAttachment(pinned, packageName, browserPath)
    }

    fun browserIsCurrent(packageName: String, browserPath: String): Boolean {
        val version = JSONObject(readJson("/json/version"))
        return browserPath == browserDebuggerPath(
            packageName, version.optString("Android-Package"), version.optString("Protocol-Version"),
            version.optString("webSocketDebuggerUrl"),
        )
    }

    fun browserTabs(): List<InstalledBrowserTab> = parseBrowserTabs(readJson("/json/list"))

    internal fun parseBrowserTabs(response: String): List<InstalledBrowserTab> {
        val entries = JSONArray(response)
        return (0 until entries.length()).mapNotNull { index ->
            val item = entries.optJSONObject(index) ?: return@mapNotNull null
            val id = targetId(item) ?: return@mapNotNull null
            val url = item.optString("url").takeIf(::supportedCdpPage) ?: return@mapNotNull null
            InstalledBrowserTab(id, boundedTabTitle(item.optString("title")), url)
        }
    }

    private fun boundedTabTitle(title: String): String {
        val limit = 256
        if (title.length <= limit) return title
        val splitsPair = Character.isSurrogatePair(title[limit - 1], title[limit])
        return title.substring(0, if (splitsPair) limit - 1 else limit)
    }

    fun createBrowserTab(path: String, url: String): String? {
        require(validCdpUrl(url))
        return withChannel(path) {
            val created = it.call("Target.createTarget", JSONObject().put("url", url)) ?: return@withChannel null
            created.getString("targetId").also { targetId -> check(validCdpTargetId(targetId)) }
        }
    }

    fun perform(id: String, action: OwnedCdpAction, url: String): Boolean {
        require(validCdpTargetId(id))
        return withChannel("/devtools/page/$id") { channel ->
            when (action) {
                OwnedCdpAction.OPEN -> {
                    val reply = channel.call("Page.navigate", JSONObject().put("url", url)) ?: return@withChannel false
                    !reply.has("errorText") && !reply.optBoolean("isDownload") && reply.optString("frameId").isNotEmpty()
                }
                OwnedCdpAction.BACK, OwnedCdpAction.FORWARD, OwnedCdpAction.RELOAD -> {
                    val history = channel.call("Page.getNavigationHistory") ?: return@withChannel false
                    val index = history.getInt("currentIndex") + action.historyOffset
                    val entry = history.getJSONArray("entries").optJSONObject(index) ?: return@withChannel false
                    val address = entry.getString("url")
                    if (address != "about:blank" && !validCdpUrl(address)) return@withChannel false
                    if (action == OwnedCdpAction.RELOAD) channel.call("Page.reload") != null
                    else channel.call("Page.navigateToHistoryEntry", JSONObject().put("entryId", entry.getInt("id"))) != null
                }
            }
        }
    }

    private fun targetId(target: JSONObject): String? {
        val id = target.optString("id")
        return id.takeIf {
            validCdpTargetId(it) && target.optString("type") == "page" &&
                target.optString("webSocketDebuggerUrl") == "ws://localhost/devtools/page/$it"
        }
    }

    private fun readJson(path: String): String = connect { input, socket -> readJson(input, socket, path) }

    private fun readJson(input: InputStream, socket: LocalSocket, path: String): String {
        socket.send("GET $path HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
        val (status, headers) = input.headers()
        check(status.startsWith("HTTP/1.1 200 "))
        val length = headers["content-length"]?.toIntOrNull() ?: error("Missing debug response length")
        return input.readBounded(length).decodeToString()
    }

    fun openPageChannel(target: String): PageChannel {
        require(validCdpTargetId(target))
        return openChannel("/devtools/page/$target")
    }

    private fun <T> withChannel(path: String, operation: (PageChannel) -> T): T =
        openChannel(path).use(operation)

    private fun openChannel(path: String): PageChannel {
        val connection = openConnection()
        try {
            val (socket, input) = connection
            val key = b64(ByteArray(16).also(random::nextBytes))
            socket.send(
                "GET $path HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\n" +
                    "Connection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: $key\r\n\r\n",
            )
            val (status, headers) = input.headers()
            val accept = b64(MessageDigest.getInstance("SHA-1").digest((key + websocketGuid).encodeToByteArray()))
            check(status.startsWith("HTTP/1.1 101 ") && headers["sec-websocket-accept"] == accept)
            return PageChannel(socket, input)
        } catch (failure: Throwable) {
            connection.socket.close()
            throw failure
        }
    }

    private fun <T> connect(operation: (InputStream, LocalSocket) -> T): T {
        val (socket, input) = openConnection()
        return socket.use { operation(input, socket) }
    }

    private data class Connection(val socket: LocalSocket, val input: DeadlineInput)

    private fun openConnection(): Connection {
        val socket = LocalSocket()
        try {
            socket.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
            val peer = socket.peerCredentials
            check(verifiedCdpPeer(uid, pid, peer.uid, peer.pid)) { "Unexpected debug socket owner" }
            socket.soTimeout = 750
            return Connection(socket, DeadlineInput(BufferedInputStream(socket.inputStream)))
        } catch (failure: Throwable) {
            socket.close()
            throw failure
        }
    }

    internal class DeadlineInput(private val source: InputStream) : InputStream() {
        private var deadline = SystemClock.elapsedRealtime() + 2500
        fun renew() { deadline = SystemClock.elapsedRealtime() + 2500 }
        override fun read(): Int {
            check(SystemClock.elapsedRealtime() < deadline) { "Browser debug response timed out" }
            return source.read()
        }
    }

    internal class PageChannel(private val socket: LocalSocket, private val input: DeadlineInput) : AutoCloseable {
        override fun close() = socket.close()
        private var nextId = 1

        fun call(method: String, parameters: JSONObject = JSONObject()): JSONObject? {
            input.renew()
            val id = nextId++
            val request = JSONObject().put("id", id).put("method", method).put("params", parameters)
            socket.frame(1, request.toString().encodeToByteArray())
            repeat(24) {
                val reply = JSONObject(input.message(socket).decodeToString())
                if (reply.optInt("id", -1) == id) {
                    if (reply.has("error")) return null
                    return reply.getJSONObject("result")
                }
            }
            error("Missing CDP response")
        }
    }

    private companion object {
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
