package dev.aicore.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.aicore.app.R
import app.smallthingz.injector.NativePluginSource
import dev.aicore.app.phone.browser.BrowserAppStore
import dev.aicore.app.phone.browser.browserAppAssetMime
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal enum class PersonalAppsOperation(val argument: String) {
    SELECT("select"), CREATE("create"), UPDATE("update"), PREVIEW("preview"),
}

/** A user-requested Git operation survives its settings view; only its subscriber owns UI. */
internal object PersonalAppsGit {
    private val running = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val worker = newIdleSerialWorker()
    private val observers = mutableSetOf<() -> Unit>()
    val busy get() = running.get()

    fun observe(changed: () -> Unit): AutoCloseable {
        observers.add(changed)
        return AutoCloseable { observers.remove(changed) }
    }

    @JvmOverloads
    fun run(context: Context, selection: PersonalAppsSelection, operation: PersonalAppsOperation,
        sync: Boolean = false,
        finished: (Result<PersonalAppsSelection>) -> Unit): AutoCloseable {
        require(!sync || operation == PersonalAppsOperation.UPDATE)
        val subscriber = AtomicReference<((Result<PersonalAppsSelection>) -> Unit)?>(finished)
        if (!running.compareAndSet(false, true)) {
            finished(Result.failure(PersonalAppsFailure("busy")))
            return AutoCloseable {}
        }
        val app = context.applicationContext
        observers.toList().forEach { it() }
        worker.execute {
            val result = runCatching { execute(app, selection, operation, sync) }
            running.set(false)
            main.post {
                subscriber.getAndSet(null)?.invoke(result)
                observers.toList().forEach { it() }
            }
        }
        return AutoCloseable { subscriber.set(null) }
    }

    private fun execute(context: Context, selection: PersonalAppsSelection,
        operation: PersonalAppsOperation, sync: Boolean): PersonalAppsSelection {
        val repository = PersonalAppsRepository(context)
        val before = repository.read()
        if (operation in listOf(PersonalAppsOperation.UPDATE, PersonalAppsOperation.PREVIEW)) {
            require(before == selection) { "Repository selection changed" }
        }
        val home = termuxHomeForUser(android.os.Process.myUid() / 100000)
        val base = "$home/.control/apps-repository/checkouts/"
        require(selection.checkout.startsWith(base) &&
            Regex("[a-f0-9]{64}(?:-[0-9]+-[0-9]+)*").matches(selection.checkout.removePrefix(base)))
        val proof = UUID.randomUUID().toString()
        val acknowledgement = UUID.randomUUID().toString()
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val launch = AtomicBoolean(true)
        var connected = false
        var stage: File? = null
        try {
            listener.soTimeout = 10000
            val bin = home.removeSuffix("home") + "usr/bin"
            val script = context.resources.openRawResource(R.raw.personal_apps_git).bufferedReader().use { it.readText() }
            val command = ShellCommand("$bin/timeout", listOf("120", "$bin/bash", "-s", "--",
                if (sync) "sync" else operation.argument, selection.remote, selection.account,
                if (selection.githubCli) "github-cli" else "git", selection.checkout,
                listener.localPort.toString(), proof, acknowledgement, before?.checkout.orEmpty()), home, stdin = script)
            main.post {
                if (launch.get() && !TermuxWorkspace.startBrowserBackend(context, command)) {
                    launch.set(false)
                    listener.close()
                }
            }
            val received = listener.accept().use { socket ->
                connected = true
                socket.soTimeout = 125000
                val input = BufferedInputStream(socket.getInputStream())
                require(input.line(64) == proof)
                socket.getOutputStream().write((acknowledgement + "\n").toByteArray())
                input.expect("READY")
                val checkout = input.line(4096)
                require(checkout.startsWith(base) &&
                    Regex("[a-f0-9]{64}(?:-[0-9]+-[0-9]+)*").matches(checkout.removePrefix(base)))
                val next = if (sync || operation == PersonalAppsOperation.PREVIEW) {
                    Files.createDirectories(repository.previews.toPath())
                    require(Files.isDirectory(repository.previews.toPath(), NOFOLLOW_LINKS))
                    val preview = Files.createTempDirectory(repository.previews.toPath(), ".receiving-").toFile()
                    stage = preview
                    receivePreview(input, preview)
                    File(preview, ".control-preview").writeText("1")
                    val generation = UUID.randomUUID().toString()
                    val target = File(repository.previews, generation)
                    Files.move(preview.toPath(), target.toPath(), ATOMIC_MOVE)
                    stage = target
                    syncTransferDirectory(repository.previews)
                    selection.copy(checkout = checkout, preview = generation)
                } else {
                    input.expect("DONE")
                    selection.copy(checkout = checkout,
                        preview = before?.takeIf { it.remote == selection.remote && it.account == selection.account }?.preview)
                }
                repository.save(next, before)
                stage = null
                // Pruning in Termux starts only after the new selection is durably published.
                runCatching { socket.getOutputStream().write("COMMITTED\n".toByteArray()) }
                next
            }
            runCatching { repository.cleanupPreviews(before?.preview) }
            return received
        } catch (error: Exception) {
            if (!launch.get() || !connected && error is SocketTimeoutException) throw PersonalAppsFailure("termux_unavailable")
            throw error
        } finally {
            launch.set(false)
            listener.close()
            stage?.let { leftover ->
                // Atomic publication can succeed before directory sync reports a failure.
                if (runCatching { repository.read()?.preview == leftover.name }.getOrDefault(true)) return@let
                removeControlTree(leftover)
            }
        }
    }

    private fun receivePreview(input: InputStream, directory: File) {
        val counts = mutableMapOf<String, Int>()
        val sizes = mutableMapOf<String, Long>()
        val paths = mutableSetOf<String>()
        val sources = mutableMapOf<String, MutableList<Pair<String, Long>>>()
        while (true) {
            val kind = input.line(16)
            if (kind == "DONE") break
            if (kind == "ERROR") throw PersonalAppsFailure(input.line(64))
            require(kind == "FILE")
            val path = input.line(2048)
            val parts = path.split('/')
            require(parts.size in 2..18 && parts.all { it.isNotEmpty() && it != "." && it != ".." &&
                !it.equals(".git", ignoreCase = true) &&
                it.none { character -> character.isISOControl() || character == '\\' } })
            val id = parts.first()
            require(id.length <= BrowserAppStore.MAX_ID_LENGTH && Regex("[a-z0-9]+(?:-[a-z0-9]+)*").matches(id))
            val relative = parts.drop(1).joinToString("/")
            val size = input.line(16).toLong()
            require(size in 0..(2L * 1024 * 1024) && paths.add(path))
            sources.getOrPut(id) { mutableListOf() }.add(relative to size)
            counts[id] = (counts[id] ?: 0) + 1
            sizes[id] = (sizes[id] ?: 0L) + size
            require(counts.size <= BrowserAppStore.MAX_APPS && counts.getValue(id) <= 512 && sizes.getValue(id) <= 8 * 1024 * 1024)
            val file = File(directory, path)
            Files.createDirectories(file.parentFile.toPath())
            file.outputStream().use { output ->
                var remaining = size
                val buffer = ByteArray(8192)
                while (remaining > 0) {
                    val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    require(count > 0) { "Incomplete source snapshot" }
                    output.write(buffer, 0, count)
                    remaining -= count
                }
                output.fd.sync()
            }
        }
        val validation = BrowserAppStore(directory)
        val web = counts.keys.filter { id ->
            val folder = File(directory, id)
            if (File(folder, "plugin.json").isFile) {
                try { NativePluginSource.inspect(folder) }
                catch (_: IllegalArgumentException) { throw PersonalAppsFailure("native_source_invalid") }
                false
            } else true
        }.toSet()
        require(validation.list().map { it.id }.toSet() == web) { "An app needs a supported entry file" }
        web.forEach { id ->
            sources.getValue(id).forEach { (relative, size) ->
                require(relative.split('/').none { it.startsWith('.') })
                val limit = when (relative) {
                    "index.html" -> BrowserAppStore.MAX_HTML_BYTES
                    "drawing.ui", "start.sh" -> BrowserAppStore.MAX_SCRIPT_BYTES
                    "title.txt" -> BrowserAppStore.MAX_TITLE_BYTES
                    "backend.port" -> 7
                    "autostart" -> 6
                    else -> { require(browserAppAssetMime(relative) != null); 2 * 1024 * 1024 }
                }
                require(size <= limit)
            }
            require(validation.read(id) != null) { "Invalid app source" }
        }
    }

    private fun InputStream.line(limit: Int): String {
        val bytes = ArrayList<Byte>()
        while (bytes.size <= limit) {
            val value = read()
            require(value >= 0) { "Repository operation disconnected; retry after checking the checkout" }
            if (value == 10) return bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
            bytes.add(value.toByte())
        }
        error("Repository response is too long")
    }

    private fun InputStream.expect(expected: String) {
        val value = line(16)
        if (value == "ERROR") throw PersonalAppsFailure(line(64))
        require(value == expected) { "Incomplete repository response" }
    }
}

internal class PersonalAppsFailure(val reason: String) : Exception(reason)
