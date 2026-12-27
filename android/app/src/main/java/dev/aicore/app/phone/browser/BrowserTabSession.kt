package dev.aicore.app.phone.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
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
                if (url == null) Entry(null, null, null) else Entry(url,
                    row.optString("title").browserTitle().ifEmpty { null },
                    row.optString("preview").takeIf { it.matches(PREVIEW_ID) },
                    row.optBoolean("popup"),
                    if (row.has("opener")) row.optInt("opener", -1) else null)
            }
            BrowserTabSession(tabs, selected)
        }.getOrNull()
    }
}

/** Serialized file work keeps captures, deletions and reads ordered across Activity recreation. */
internal class BrowserTabStore(context: Context, private val worker: Executor = io) {
    private val prefs = context.getSharedPreferences("browser_open_tabs", Context.MODE_PRIVATE)
    private val directory = File(context.noBackupFilesDir, "browser_previews")
    private val main = Handler(Looper.getMainLooper())

    // The map replaces the retained-ID set. Its values remember the epoch
    // immediately before each ID was first admitted by save(). Dropping an
    // ID drops that proof permanently, even if a later save re-adds its name.
    private var retained: Map<String, Any>? = null
    private var admissionEpoch = Any()
    private val captureOwner = Any()

    // A cached raster alone is not proof that its exact optional JPEG was
    // actually written. Keep only a weak reference to the original bitmap;
    // the existing LRU remains the sole host cache and its eviction is unchanged.
    internal class Capture internal constructor(val id: String, private val owner: Any,
        private val admission: Any, bitmap: Bitmap) {
        private val original = WeakReference(bitmap)
        private val generation = bitmap.generationId
        @Volatile private var written = false

        internal fun completed(bitmap: Bitmap) {
            // Mark only after compression and stream close succeed. This is
            // ordinary optional preview I/O, not a crash-durable receipt.
            written = original.get() === bitmap && bitmap.generationId == generation
        }

        internal fun canReuse(owner: Any, retainedAdmission: Any?, id: String?, previous: Bitmap?, next: Bitmap): Boolean =
            written && this.owner === owner && admission === retainedAdmission && this.id == id && previous != null &&
                original.get() === previous && !previous.isRecycled && !next.isRecycled &&
                previous.generationId == generation && previous.width == next.width &&
                previous.height == next.height && previous.config == next.config && previous.sameAs(next)
    }

    fun read() = prefs.getString("session", null)?.let(BrowserTabSession::decode)

    fun save(session: BrowserTabSession) {
        prefs.edit().putString("session", session.encode()).apply()
        val keep = session.tabs.mapNotNull { it.preview }.toSet()
        val previous = retained
        if (keep == previous?.keys) return
        retained = keep.associateWith { previous?.get(it) ?: admissionEpoch }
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

    fun capture(bitmap: Bitmap, priorId: String? = null, previous: Bitmap? = null,
        prior: Capture? = null): Capture {
        // Every overview open/switch may capture again. An exact, already
        // written image needs no new UUID, JPEG, session ID update or prune.
        // A pending/failed write or missing/replaced original always takes
        // the existing path instead: never infer successful storage from pixels.
        val lease = captureLease(captureOwner)
        val retainedAdmission = priorId?.let { retained?.get(it) }
        if (prior?.canReuse(lease, retainedAdmission, priorId, previous, bitmap) == true) return prior
        val id = UUID.randomUUID().toString().replace("-", "")
        val file = File(directory, id)
        val capture = Capture(id, lease, admissionEpoch, bitmap)
        worker.execute {
            runCatching {
                file.parentFile?.mkdirs()
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
                capture.completed(bitmap)
            }.onFailure { file.delete() }
        }
        return capture
    }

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
    }
}
