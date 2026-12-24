package dev.aicore.app.phone.browser

import java.io.File

/** Lists compile on the caller's worker. WebView threads keep using the last successful load. */
internal object BrowserFilterEngine {
    private val available by lazy {
        try {
            System.loadLibrary("phone_bridge")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    @Volatile private var loaded = false
    val ready: Boolean get() = loaded

    @Synchronized
    fun load(files: List<File>): Boolean {
        if (files.isEmpty() || files.size > 128 || !available) return false
        val paths = files.map { it.absolutePath }
        if (paths.any { '\n' in it || '\r' in it }) return false
        val success = nativeLoad(paths.joinToString("\n"))
        if (success) loaded = true
        return success
    }

    fun matches(url: String, sourceUrl: String, type: String, method: String = "GET"): Boolean =
        loaded && nativeMatches(url, sourceUrl, type, method)

    fun selectors(url: String, classes: List<String> = emptyList(), ids: List<String> = emptyList()): List<String> {
        if (!loaded) return emptyList()
        val css = nativeSelectors(url, classes.joinToString("\n"), ids.joinToString("\n")) ?: return emptyList()
        return css.lineSequence().filter { it.isNotEmpty() }.toList()
    }

    private external fun nativeLoad(paths: String): Boolean
    private external fun nativeMatches(url: String, sourceUrl: String, type: String, method: String): Boolean
    private external fun nativeSelectors(url: String, classes: String, ids: String): String?
}
