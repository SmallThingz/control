package app.smallthingz.injector

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.reverb.*
import smallthingz.ui.text.view.NativePlainTextViewGeometry
import smallthingz.ui.text.view.NativeSourceAccessibilityNode
import smallthingz.ui.text.view.PlainTextAccessibilityWindowScope
import java.util.concurrent.Executors

/** Shared Reverb panel. Only the receipt adapter and storage actions belong to injector. */
class PluginIncidentsActivity : InjectorActivity() {
    private var contentCreated = false
    private val runtime by lazy { PluginRuntime(applicationContext) }
    private val worker = Executors.newSingleThreadExecutor()
    private val frames by lazy { AndroidUiFrameClock(Choreographer.getInstance()) }
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frames) }
    private lateinit var root: FrameLayout
    private lateinit var content: ReverbIncidentsContentView
    private var observer: java.io.Closeable? = null
    private var accessibility: AutoCloseable? = null
    private var listAccessibility: AutoCloseable? = null
    private var selectionModeObservation: AutoCloseable? = null
    private var disposed = false
    private var resumed = false
    private var lifecycleGeneration = 0L
    private val presentation = IncidentSelectionHistory()
    private val readsOwner = lazy {
        IncidentReadController(
            read = {
                val rows = runtime.incidents()
                val names = PluginStore(applicationContext).list().associate { it.manifest.id to it.manifest.name }
                incidentHistory(rows, names)
            },
            execute = { worker.execute(it) },
            dispatch = { runOnUiThread(it) },
            schedule = { delay, action ->
                val task = Runnable { action() }
                root.postDelayed(task, delay)
                AutoCloseable { root.removeCallbacks(task) }
            },
            onResult = { result ->
                result.onSuccess(presentation::loaded).onFailure { presentation.failed() }
                content.bind(presentation.history)
            })
    }
    private val reads by readsOwner
    private val publishSelection = Runnable {
        if (entryAdmitted && resumed && !disposed) content.bind(presentation.history)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!entryAdmitted) return
        contentCreated = true
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val theme = injectorTheme(this)
        val restoredPosition = savedInstanceState?.takeIf { it.containsKey(LIST_INDEX) }?.let {
            ReverbIncidentListPosition(it.getInt(LIST_INDEX), it.getInt(LIST_OFFSET))
        }
        root = FrameLayout(this)
        content = ReverbIncidentsContentView(this, theme, texts,
            ReverbIncidentActions(
                toggleAcknowledged = { edit(listOf(it), false) },
                delete = { edit(listOf(it), true) },
                deleteMany = { edit(it, true) },
                copy = { target ->
                    (target as? IncidentTarget)?.let {
                        getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Plugin incident", it.diagnostic))
                    }
                }),
            onBack = ::finish, frames = frames, scope = scope,
            durationScale = { Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) },
            inputRoot = root, savedPosition = NativeIncidentsSavedPosition(restoredPosition))
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val safe = reverbIncidentSafeInsets(insets)
            content.setStatusBarInsets(Insets.of(maxOf(bars.left, safe.left), safe.top,
                maxOf(bars.right, safe.right), 0))
            view.setPadding(0, 0, 0, bars.bottom)
            insets
        }
        val cursor = PlainTextAccessibilityWindowScope(root)
        val geometry = NativePlainTextViewGeometry(root, clips = content::semanticsClip)
        val source: (View) -> NativeSourceAccessibilityNode = { NativeSourceAccessibilityNode.fromView(it) }
        accessibility = content.bindHeaderAccessibility(cursor, geometry, source)
        listAccessibility = content.bindListAccessibility(cursor, geometry, source)
        content.bindSourceAccessibility(source)
        val selectionBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (!content.consumeSelectionBack()) {
                    isEnabled = false
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, selectionBack)
        selectionModeObservation = content.observeSelectionMode {
            selectionBack.isEnabled = it
            presentation.setSelecting(it)
            // The shared view is still changing its selection map inside this callback.
            if (!it) root.post(publishSelection)
        }
    }

    override fun onScreenPanelProgress(progress: Float) {
        if (::content.isInitialized) content.setPanelProgress(progress)
    }

    override fun onResume() {
        super.onResume()
        if (!contentCreated || !entryAdmitted) return
        resumed = true
        ++lifecycleGeneration
        content.bind(presentation.history)
        reads.start()
        observer = runtime.observe { scheduleLoad() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (!contentCreated || !entryAdmitted) { super.onSaveInstanceState(outState); return }
        super.onSaveInstanceState(outState)
        content.savePosition()?.let { position ->
            outState.putInt(LIST_INDEX, position.firstVisibleItemIndex)
            outState.putInt(LIST_OFFSET, position.firstVisibleItemScrollOffset)
        }
    }

    private fun scheduleLoad() {
        if (!entryAdmitted || !resumed || disposed) return
        reads.refresh()
    }

    private fun edit(targets: List<ReverbIncidentTarget>, delete: Boolean) {
        if (!entryAdmitted || !resumed || disposed || !presentation.history.canMutate) return
        val accepted = acceptedIncidentEdit(targets)
        val ids = accepted.ids
        if (ids.isEmpty()) return
        val lifecycle = lifecycleGeneration
        worker.execute {
            val result = runCatching {
                if (delete) runtime.editIncidents(ids, true)
                else runtime.setIncidentAcknowledged(ids, accepted.acknowledged)
            }
            runOnUiThread {
                if (entryAdmitted && !disposed && resumed && lifecycle == lifecycleGeneration) {
                    if (result.isFailure) {
                        presentation.failed()
                        content.bind(presentation.history)
                    }
                    scheduleLoad()
                }
            }
        }
    }

    override fun onPause() {
        if (!contentCreated) { super.onPause(); return }
        resumed = false
        ++lifecycleGeneration
        if (readsOwner.isInitialized()) reads.stop()
        observer?.close(); observer = null
        root.removeCallbacks(publishSelection)
        super.onPause()
    }

    override fun onDestroy() {
        disposed = true
        if (!contentCreated) {
            worker.shutdown()
            super.onDestroy()
            return
        }
        if (readsOwner.isInitialized()) reads.destroy()
        observer?.close()
        root.removeCallbacks(publishSelection)
        listAccessibility?.close()
        listAccessibility = null
        accessibility?.close()
        selectionModeObservation?.close()
        selectionModeObservation = null
        content.dispose()
        scope.cancel()
        // Accepted acknowledgement/deletion work finishes even if the panel closes.
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val LIST_INDEX = "incidents.list.index"
        private const val LIST_OFFSET = "incidents.list.offset"

        private val texts = ReverbIncidentTexts(
            title = "Incidents", back = "Back", clearSelection = "Clear selection",
            selectionCount = { "$it selected" }, multiSelect = "Select incidents",
            selectAll = "Select all", deselectAll = "Deselect all", deleteSelected = "Delete selected",
            clearAll = "Clear incidents", clearConfirmation = "Clear this incident history? Plugin logs and recovery evidence will be kept.",
            cancel = "Cancel", empty = "No incidents", emptyDetail = "Plugin failures and interrupted operations appear here.",
            loading = "Loading incidents…", unavailable = "Incident history is unavailable",
            stale = "Could not refresh incident history", select = "Select", deselect = "Deselect",
            markChecked = "Mark checked", markUnchecked = "Mark unchecked", openOptions = "Incident options",
            copy = "Copy details", delete = "Delete incident")
    }
}
