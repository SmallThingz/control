package dev.aicore.app.phone.browser

import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import dev.aicore.app.phone.LocalApps
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** Observe ordinary file-tool writes while the list or an app is visible. */
internal class BrowserAppFolderObserver(
    context: Context,
    private val worker: Executor,
    private val changed: () -> Unit,
) {
    private val files = context.applicationContext.filesDir
    private val root = File(files, "apps")
    private val main = Handler(Looper.getMainLooper())
    private class Watch(val identity: Any?, val observer: FileObserver)
    private val watchers = mutableMapOf<File, Watch>()
    private class Route(val id: String?) {
        val scheduled = AtomicBoolean(false)
    }
    @Volatile private var active: Route? = null

    fun show(id: String?) {
        if (active?.let { it.id == id } == true) return
        close()
        val route = Route(id)
        active = route
        worker.execute { update(route) }
    }

    @Synchronized
    fun close() {
        active = null
        main.removeCallbacksAndMessages(null)
        watchers.values.forEach { it.observer.stopWatching() }
        watchers.clear()
    }

    private fun schedule(route: Route) {
        if (active !== route || !route.scheduled.compareAndSet(false, true)) return
        main.postDelayed({
            route.scheduled.set(false)
            if (active === route) {
                worker.execute { update(route) }
                changed()
            }
        }, 100L)
    }

    @Suppress("DEPRECATION") // The File constructor requires API 29.
    private fun update(route: Route) {
        if (active !== route) return
        val directories = linkedMapOf<File, Any?>()
        var remaining = 1024
        fun collect(directory: File, depth: Int) {
            if (active !== route || remaining <= 0) return
            try {
                val attrs = Files.readAttributes(directory.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attrs.isDirectory) return
                directories[directory] = attrs.fileKey()
                if (depth == 0) return
                Files.newDirectoryStream(directory.toPath()).use { entries ->
                    for (entry in entries) {
                        if (active !== route || --remaining < 0) break
                        val name = entry.fileName.toString()
                        if (!name.startsWith('.')) collect(entry.toFile(), depth - 1)
                    }
                }
            } catch (_: IOException) {
                // A folder may be removed while an adjacent directory is being observed.
            }
        }
        collect(files, 0)
        collect(root, if (route.id == null) 1 else 0)
        if (route.id != null && root in directories) {
            collect(File(root, route.id), 16)
        }
        synchronized(this) {
            if (active !== route) return
            watchers.entries.removeAll { (directory, watch) ->
                val replaced = directory !in directories || directories[directory] != watch.identity
                if (replaced) watch.observer.stopWatching()
                replaced
            }
            for ((directory, identity) in directories) {
                if (directory in watchers) continue
                val observer = object : FileObserver(directory.path, EVENTS) {
                    override fun onEvent(event: Int, path: String?) {
                        if (directory == files && path == LocalApps.DISABLED_MARKER) {
                            schedule(route)
                            return
                        }
                        if (path?.startsWith('.') == true) return
                        val relevant = when (directory) {
                            files -> path == root.name
                            root -> route.id == null || path == null || path == route.id
                            else -> route.id != null || path == null || path == "title.txt" || path == "index.html" || path == "drawing.ui"
                        }
                        if (relevant) schedule(route)
                    }
                }
                observer.startWatching()
                watchers[directory] = Watch(identity, observer)
            }
        }
    }

    private companion object {
        const val EVENTS = FileObserver.CREATE or FileObserver.DELETE or FileObserver.CLOSE_WRITE or
            FileObserver.MOVED_TO or FileObserver.MOVED_FROM or FileObserver.DELETE_SELF or FileObserver.MOVE_SELF
    }
}
