package dev.aicore.app.phone.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executor
import dev.aicore.app.phone.newIdleSerialWorker

/** Retain navigation targets, never WebView state, form contents or editor drafts. */
internal data class BrowserTabSession(val tabs: List<Entry>, val selected: Int) {
    data class Entry(
        val url: String?,
        val title: String?,
        val preview: String?,
        val openedByPage: Boolean = false,
        val automaticOpener: Int? = null,
    )

    fun popupLineage(): List<BrowserPopupProvenance> {
        val roots = tabs.map {
            val root = BrowserPopupProvenance()
            if (it.openedByPage) root.child(userGesture = true, operation = 0) else root
        }
        return tabs.mapIndexed { index, tab ->
            val opener = tab.automaticOpener ?: return@mapIndexed roots[index]
            // Orphaned automatic popups still cannot create automatic children.
            (roots.getOrNull(opener) ?: BrowserPopupProvenance()).child(userGesture = false, operation = 0)
        }
    }

    fun encode(): String {
        val rows = JSONArray()
        tabs.forEach { tab ->
            val url = retainedBrowserAddress(tab.url)
            val row = JSONObject()
            if (url != null) {
                row.put("url", url).put("title", tab.title?.browserTitle()).put("preview", tab.preview)
            }
            if (tab.openedByPage) row.put("popup", true)
            tab.automaticOpener?.let { row.put("opener", it) }
            rows.put(row)
        }
        return JSONObject().put("selected", selected).put("tabs", rows).toString()
    }

    companion object {
        private val PREVIEW_ID = Regex("[a-f0-9]{32}")

        fun decode(raw: String): BrowserTabSession? = runCatching {
            val data = JSONObject(raw)
            val rows = data.getJSONArray("tabs")
            val selected = data.getInt("selected")
            require(selected in 0 until rows.length())
            val tabs = List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val url = retainedBrowserAddress(row.optString("url"))
                // Navigation payload redaction does not retire a tab's popup
                // identity. Keep the serialized classification and only a
                // valid opener index; an unknown automatic opener stays an
                // orphan automatic child, never an unrestricted root.
                val opener = if (row.has("opener")) {
                    (row.opt("opener") as? Int)?.takeIf { it in 0 until rows.length() && it != index } ?: -1
                } else null
                val popup = row.optBoolean("popup") || opener != null
                if (url == null) Entry(null, null, null, popup, opener) else Entry(url,
                    row.optString("title").browserTitle().ifEmpty { null },
                    row.optString("preview").takeIf { it.matches(PREVIEW_ID) },
                    popup, opener)
            }
            BrowserTabSession(tabs, selected)
        }.getOrNull()
    }
}

internal fun writeBrowserPreview(file: File, bitmap: Bitmap) {
    file.parentFile?.mkdirs()
    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
}

/** Exact pixel proof made off the UI thread; generations reject either raster changing before admission. */
internal class BrowserPreviewPixelMatch private constructor(
    private val previous: Bitmap, private val next: Bitmap,
    private val previousGeneration: Int, private val nextGeneration: Int,
) {
    fun matches(previous: Bitmap, next: Bitmap): Boolean =
        this.previous === previous && this.next === next && !previous.isRecycled && !next.isRecycled &&
            previous.generationId == previousGeneration && next.generationId == nextGeneration

    companion object {
        @WorkerThread
        fun compare(previous: Bitmap?, next: Bitmap): BrowserPreviewPixelMatch? {
            if (previous == null || previous.isRecycled || next.isRecycled ||
                previous.width != next.width || previous.height != next.height || previous.config != next.config) return null
            val previousGeneration = previous.generationId
            val nextGeneration = next.generationId
            if (!previous.sameAs(next)) return null
            return BrowserPreviewPixelMatch(previous, next, previousGeneration, nextGeneration)
                .takeIf { it.matches(previous, next) }
        }
    }
}

/** Serialized file work keeps captures, deletions and reads ordered across Activity recreation. */
internal class BrowserTabStore(context: Context, private val worker: Executor = io,
    private val writePreview: (File, Bitmap) -> Unit = ::writeBrowserPreview) {
    private val prefs = context.getSharedPreferences("browser_open_tabs", Context.MODE_PRIVATE)
    private val directory = File(context.noBackupFilesDir, "browser_previews")
    private val main = Handler(Looper.getMainLooper())

    // The map replaces the retained-ID set. Its values remember the epoch
    // immediately before each ID was first admitted by save(). Dropping an
    // ID drops that proof permanently, even if a later save re-adds its name.
    private class Retention {
        // Immutable maps published by the UI thread; retry checks run on the worker.
        @Volatile var entries: Map<String, Any>? = null
        @Volatile var retriesRetired = false
    }
    private val retention = Retention()
    private var admissionEpoch = Any()
    private val captureOwner = Any()

    // A cached raster alone is not proof that its exact optional JPEG was
    // actually written. Keep only a weak reference to the original bitmap;
    // the existing LRU remains the sole host cache and its eviction is unchanged.
    internal class Capture internal constructor(val id: String, private val owner: Any,
        private val admission: Any, bitmap: Bitmap) {
        private val original = WeakReference(bitmap)
        private val generation = bitmap.generationId
        private enum class State { PENDING, WRITTEN, FAILED }
        private var state = State.PENDING
        private var retryRequested = false
        private var retryUsed = false

        private fun exactOriginal(bitmap: Bitmap): Boolean =
            original.get() === bitmap && !bitmap.isRecycled && bitmap.generationId == generation

        @Synchronized internal fun completed(bitmap: Bitmap) {
            // Only a successful compression and stream close prove a written
            // preview. A pending repeat never supplies that proof.
            state = if (exactOriginal(bitmap)) State.WRITTEN else State.FAILED
        }

        @Synchronized internal fun acceptRepeat(owner: Any, retainedAdmission: Any?, id: String?,
            previous: Bitmap?, next: Bitmap, match: BrowserPreviewPixelMatch?): Boolean {
            if (state == State.FAILED || this.owner !== owner || admission !== retainedAdmission || this.id != id ||
                previous == null || !exactOriginal(previous) || next.isRecycled || previous.width != next.width ||
                previous.height != next.height || previous.config != next.config || match?.matches(previous, next) != true) return false
            // A duplicate of an in-flight optional capture needs no second ID
            // or queued JPEG. Preserve one retry opportunity if it fails.
            if (state == State.PENDING && !retryUsed) retryRequested = true
            return true
        }

        @Synchronized internal fun failed(bitmap: Bitmap, mayRetry: () -> Boolean): Boolean {
            if (state == State.PENDING && retryRequested && !retryUsed && exactOriginal(bitmap) && mayRetry()) {
                retryUsed = true
                return true
            }
            state = State.FAILED
            return false
        }
    }

    fun read() = prefs.getString("session", null)?.let(BrowserTabSession::decode)

    // Existing admitted initial captures may finish for recreation. A closed
    // browser cannot admit another retry of its optional preview.
    fun retirePendingRetries() { retention.retriesRetired = true }

    fun save(session: BrowserTabSession) {
        prefs.edit().putString("session", session.encode()).apply()
        val keep = session.tabs.mapNotNull { it.preview }.toSet()
        val previous = retention.entries
        if (keep == previous?.keys) return
        retention.entries = keep.associateWith { previous?.get(it) ?: admissionEpoch }
        // New captures must be admitted by the next retention change. This
        // conservatively declines ambiguous out-of-order admission, while
        // an unrelated tab's pruning leaves all surviving IDs' proofs intact.
        admissionEpoch = Any()
        val folder = directory
        // Other retained browser instances share the same directory. Their
        // scheduled pruning invalidates older capture leases conservatively.
        captureLease(captureOwner)
        worker.execute { folder.listFiles()?.forEach { if (it.name !in keep) it.delete() } }
    }

    @MainThread
    fun capture(bitmap: Bitmap, priorId: String? = null, previous: Bitmap? = null,
        prior: Capture? = null, match: BrowserPreviewPixelMatch? = null): Capture {
        // Every overview open/switch may capture again. A written exact
        // preview can be reused, or an exact pending preview coalesced without
        // pretending storage succeeded. Failed/stale/missing captures stay new.
        val owner = captureOwner
        val retainedState = retention
        val lease = captureLease(owner)
        val retainedAdmission = priorId?.let { retainedState.entries?.get(it) }
        if (!retainedState.retriesRetired && prior?.acceptRepeat(lease, retainedAdmission, priorId, previous, bitmap, match) == true)
            return prior
        val id = UUID.randomUUID().toString().replace("-", "")
        val file = File(directory, id)
        val admission = admissionEpoch
        val capture = Capture(id, lease, admission, bitmap)
        val write = writePreview
        worker.execute {
            fun attempt(): Throwable? = runCatching {
                write(file, bitmap)
                capture.completed(bitmap)
            }.exceptionOrNull()?.also { runCatching { file.delete() } }
            val firstFailure = attempt()
            if (firstFailure != null && capture.failed(bitmap) {
                    firstFailure is Exception && !retainedState.retriesRetired &&
                        retainedState.entries?.get(id) === admission && ownsCaptureLease(owner, lease)
                }) {
                // The retry is admitted only at the exact still-retained
                // epoch, and runs in this serial turn before later prunes.
                if (attempt() != null) capture.failed(bitmap) { false }
            }
        }
        return capture
    }

    // Use the same serial idle worker as capture writes; the view bounds comparison admission.
    fun comparePreview(work: Runnable) { worker.execute(work) }

    fun load(id: String, lease: BrowserPreviewReadLease, deliver: (Bitmap?) -> Unit) {
        val file = File(directory, id)
        queueBrowserPreviewRead(worker, lease, decode = {
            runCatching {
                if (!lease.active || file.length() !in 1..262144L) return@runCatching null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                if (lease.active && bounds.outWidth == 256 && bounds.outHeight in 1..256)
                    BitmapFactory.decodeFile(file.path) else null
            }.getOrNull()
        }, post = main::post, discard = { it.recycle() }, deliver = deliver)
    }

    private companion object {
        val io = newIdleSerialWorker()
        // Only markers: never retain a store, Activity or Bitmap. A new
        // instance taking over capture/pruning irrevocably invalidates the
        // previous lease, even if the old instance later becomes active again.
        var currentOwner: Any? = null
        var currentLease = Any()
        @Synchronized fun captureLease(owner: Any): Any {
            if (currentOwner !== owner) {
                currentOwner = owner
                currentLease = Any()
            }
            return currentLease
        }
        @Synchronized fun ownsCaptureLease(owner: Any, lease: Any): Boolean =
            currentOwner === owner && currentLease === lease
    }
}
