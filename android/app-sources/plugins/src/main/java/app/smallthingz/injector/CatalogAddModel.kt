package app.smallthingz.injector

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel

internal class CatalogAddModel(application: Application) : AndroidViewModel(application) {
    private val catalog = PluginCatalog(application)
    private val main = Handler(Looper.getMainLooper())
    val dialog = CatalogAddState { url, complete ->
        DeviceTweaks.worker.execute {
            val error = try {
                catalog.addSource(url)
                null
            } catch (failure: Exception) {
                catalogError(failure)
            }
            main.post { complete(error) }
        }
    }
}

/** The Activity owns only the window. Draft and dispatch are retained together on the main thread. */
internal class CatalogAddState(private val enqueue: (String, (String?) -> Unit) -> Unit) {
    var draft: String? = null
        private set
    var selectionStart = 0
        private set
    var selectionEnd = 0
        private set
    var error: String? = null
        private set
    var pending = false
        private set
    var onChanged: ((saved: Boolean) -> Unit)? = null

    fun open() {
        if (draft == null) draft = ""
    }

    fun edit(text: String) {
        if (draft == null || pending || draft == text) return
        draft = text
        selectionStart = text.length
        selectionEnd = text.length
        error = null
        onChanged?.invoke(false)
    }

    /** Window teardown captures the final caret/range without triggering a UI callback. */
    fun retainSelection(text: String, start: Int, end: Int) {
        if (draft != text || start < 0 || end < 0) return
        selectionStart = start.coerceAtMost(text.length)
        selectionEnd = end.coerceAtMost(text.length)
    }

    private fun clearDraft() {
        draft = null
        selectionStart = 0
        selectionEnd = 0
    }

    fun cancel(): Boolean {
        if (pending) return false
        clearDraft()
        error = null
        return true
    }

    fun submit() {
        val url = draft?.trim() ?: return
        if (pending) return
        if (url.isEmpty()) {
            error = "Enter an HTTPS catalog URL."
            onChanged?.invoke(false)
            return
        }
        error = null
        pending = true
        enqueue(url) { failure ->
            pending = false
            error = failure
            if (failure == null) clearDraft()
            onChanged?.invoke(failure == null)
        }
        onChanged?.invoke(false)
    }
}
