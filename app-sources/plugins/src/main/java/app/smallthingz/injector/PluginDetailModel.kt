package app.smallthingz.injector

import android.app.Activity
import java.lang.ref.WeakReference
import android.app.Application
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import java.util.UUID
import java.util.concurrent.RejectedExecutionException

internal fun PluginManifest.supportsApplicationRefresh(): Boolean =
    id == MIUI_RETENTION_ID && triggers.packageChanges && hooks.run != null

internal data class PluginDetailState(
    val manifest: PluginManifest? = null,
    val installed: InstalledPlugin? = null,
    val receipt: PluginReceipt? = null,
    val loading: String? = null,
    val message: String? = null,
    val error: Boolean = false,
    val removed: Boolean = false,
    val inputs: Map<String, Any>? = null,
    val inputError: String? = null,
    val corruptInputs: Boolean = false,
    val inputRevision: Int = 0,
    val replacement: PluginManifest? = null,
    val replacementSource: String? = null,
    val replacing: Boolean = false,
    val loadingEnabled: Boolean? = null,
    val settingsReceiptRevision: Long? = null,
    val restoreAvailable: Boolean = false,
    val refreshIssue: String? = null,
    val staleUpdateOffer: Boolean = false,
    val replacementIsZip: Boolean = false,
) {
    val busy: Boolean get() = loading != null || receipt?.status == "running"
    val showsApplicationRefresh: Boolean get() = installed?.let { plugin ->
        plugin.requestedOn && plugin.manifest.supportsApplicationRefresh()
    } == true

    fun canRefreshApplications(hasUnsettledInputs: Boolean): Boolean =
        showsApplicationRefresh && refreshIssue == null && !busy && !waiting && !replacing && !staleUpdateOffer && !removed &&
            receipt?.status != "unknown" && !corruptInputs && inputError == null &&
            (installed?.manifest?.ui?.inputs.isNullOrEmpty() || inputs != null) && !hasUnsettledInputs
    val canReviewReplacement: Boolean get() = installed?.let { plugin ->
        !plugin.enabled || !replacementIsZip && plugin.manifest.runtime == "shell" && plugin.manifest.session == null &&
            (plugin.manifest.triggers == PluginTriggers(false, null, false) ||
                replacement?.let { enabledCatalogReplacement(plugin.manifest, it) == EnabledCatalogReplacement.PACKAGE_CHANGES } == true ||
                (plugin.manifest.backend == "root" && replacement?.liveUpdate != null))
    } == true
    val waiting: Boolean get() = receipt?.status == "waiting"
    val canCancelSessionStart: Boolean get() = manifest?.session != null && loading == null &&
        receipt?.status == "running" && receipt.event == "enable"
    fun canToggle(checked: Boolean): Boolean = when {
        waiting -> checked && loading == null
        busy -> checked && canCancelSessionStart
        else -> true
    }
    fun switchChecked(plugin: InstalledPlugin? = installed): Boolean = requestedEnabled ?: (plugin?.requestedOn == true)
    val canRequestEnable: Boolean get() = installed?.requestedOn == false

    val requestedEnabled: Boolean? get() = if (loading != null && loadingEnabled != null) loadingEnabled
    else if (receipt?.status in setOf("running", "waiting")) {
        when (receipt?.event) {
            "enable" -> true
            "disable" -> false
            else -> null
        }
    } else null
}

internal data class PluginInputBackCandidate(val installationId: String, val requestKey: String)
internal enum class PluginInputBackStatus { WAITING, READY }

/** Survives configuration changes without resubmitting installs or plugin actions. */
class PluginDetailModel(application: Application) : AndroidViewModel(application) {
    private val store = PluginStore(application)
    private val catalog by lazy { PluginCatalog(application) }
    private val runtime = PluginRuntime(application)
    internal fun cpuMonitorMayReadRoot(plugin: InstalledPlugin): Boolean {
        val root = CapabilityAccess.overview(getApplication<Application>()).first { it.capability == Capability.ROOT }.state
        return allowCpuMonitorRoot(root) { runtime.cpuMonitorHasRootProof(plugin.manifest.id, plugin.installationId) }
    }
    private val worker = idleUiExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var foregroundActivity: WeakReference<Activity>? = null
    internal fun setForegroundActivity(activity: Activity?) { foregroundActivity = activity?.let(::WeakReference) }
    private var initialized = false
    private var pluginId: String? = null
    private var entry: CatalogEntry? = null
    private var updateOffer: CatalogUpdateOffer? = null
    internal var completedCatalogUpdate = false
        private set
    private var zipUri: Uri? = null
    private var zipReview: PluginZipReview? = null
    private var zipArchive: PluginZipArchive? = null
    private val zipImport = PluginZipImport(store, application.cacheDir)
    private var observation: java.io.Closeable? = null
    private var observedId: String? = null
    private data class QueuedInput(val value: Any, val draft: PluginInputDraftSnapshot)
    private val pendingInputs = linkedMapOf<String, QueuedInput>()
    internal val hasPendingInputEdits: Boolean get() = pendingInputs.isNotEmpty() || pendingReset != null
    private data class DeferredEnable(val activity: WeakReference<Activity>?)
    private var enableAfterSave: DeferredEnable? = null
    private data class InputRequest(val key: String, val edits: Map<String, Any>, val drafts: Map<String, PluginInputDraftSnapshot>,
        val reset: Boolean)
    private data class CommittedInput(val value: Any, val revision: Long, val drafts: PluginInputDraftSnapshot)
    private data class InputRead(val snapshot: PluginRuntimeState, val revision: Long?, val values: Result<Map<String, Any>>?)
    private var inputRequest: InputRequest? = null
    private data class InputBackTicket(
        val candidate: PluginInputBackCandidate,
        val queued: Map<String, QueuedInput>,
        val activeValues: Map<String, Any>,
        val expectedValues: Map<String, Any>,
        var activeSucceeded: Boolean = false,
        var queuedKey: String? = null,
        var successRevision: Long? = null,
        var ready: Boolean = false,
    )
    private var inputBackTicket: InputBackTicket? = null
    private val committedInputs = linkedMapOf<String, CommittedInput>()
    private var committedReset: InputRequest? = null
    private var observedInputRevision = 0L
    private var refreshInputs = false
    private var pendingReset: Map<String, PluginInputDraftSnapshot>? = null
    private var cleared = false
    private var validatingInstallation = false
    private var busy = false
    private var inputRevision = 0
    internal val inputDrafts = mutableMapOf<String, Any?>()
    internal val rawInputDrafts = mutableMapOf<String, String>()
    internal var state = PluginDetailState()
        private set
    internal var onChanged: (() -> Unit)? = null

    internal fun open(id: String?, catalogEntry: CatalogEntry?, zip: Uri?, offer: CatalogUpdateOffer? = null) {
        if (initialized) return
        initialized = true
        pluginId = offer?.pluginId ?: id
        entry = catalogEntry
        updateOffer = offer
        zipUri = zip
        reload()
    }

    /** Re-entry checks identity only; it never reconciles or retries an operation. */
    internal fun revalidateInstallation() {
        val plugin = state.installed ?: return
        if (cleared || state.removed || validatingInstallation) return
        validatingInstallation = true
        worker.execute {
            val result = runCatching { store.get(plugin.manifest.id)?.installationId }
            main.post {
                validatingInstallation = false
                if (cleared || state.removed) return@post
                result.fold(onSuccess = { generation ->
                    acceptInstallationObservation(plugin.manifest.id, generation)
                }, onFailure = {
                    publish(state.copy(message = it.message ?: "Could not verify the plugin installation.", error = true))
                })
            }
        }
    }

    private fun acceptInstallationObservation(id: String, generation: String?): Boolean {
        val next = detailInstallationObservation(state, id, generation)
        if (next !== state) {
            observation?.close()
            observation = null
            observedId = null
            pendingInputs.clear()
            pendingReset = null
            enableAfterSave = null
            inputRequest = null
            refreshInputs = false
            publish(next)
        }
        return !state.removed
    }

    internal fun reload(message: String? = null) {
        cancelInputBack()
        if (busy || cleared || state.removed) return
        val zip = zipUri
        val reviewed = zipReview
        if (pluginId == null && reviewed != null) {
            // Retained hosted bytes outlive the external URI; retry never reopens that URI.
            publish(PluginDetailState(manifest = reviewed.manifest, message = message))
            return
        }
        if (pluginId == null && zip != null) {
            val reviewNew = PluginHost.isHosted(getApplication<Application>())
            task("Reading ZIP…", requestedEnabled = null, discard = { it: PluginZipSelection -> it.close() }, action = {
                zipImport.select(openZip(zip), reviewNew = reviewNew).also {
                    if (it.review == null) runCatching { runtime.notifyStateChanged(requireNotNull(it.plugin).manifest.id) }
                        .onFailure { error -> Log.w("PluginDetailModel", "Could not notify observers of a committed installation", error) }
                }
            }) { selection ->
                zipReview = selection.review
                zipArchive = selection.archive
                if (selection.review == null || selection.archive != null) zipUri = null
                val plugin = selection.plugin
                if (plugin != null) installed(plugin)
                else publish(PluginDetailState(manifest = requireNotNull(selection.review).manifest))
            }
            return
        }
        task("Loading plugin…", {
            val id = pluginId
            val selected = entry
            if (id != null) {
                val offer = updateOffer
                offer?.requireCurrent(store.get(id)?.installationId)
                // Selecting a duplicate ZIP is review only; pending update recovery is a separate action.
                if (zipReview == null) inspectInterruptedUpdate(id)
                val active = store.get(id)
                offer?.requireCurrent(active?.installationId)
                val plugin = requireNotNull(active) { "This plugin is no longer installed." }
                zipReview?.let { review ->
                    check(plugin.installationId == review.installationId) { "Installation changed. Choose the ZIP again." }
                    return@task installedState(plugin, message).copy(replacement = review.manifest,
                        replacementSource = "Selected ZIP", replacementIsZip = true)
                }
                val candidate = selected?.takeUnless { plugin.sourcePin?.sameCatalogArtifact(it.release) == true }
                    ?.let(catalog::manifest)
                require(candidate == null || candidate.id == plugin.manifest.id) { "Catalog plugin identity changed." }
                installedCatalogState(plugin, message, candidate, selected)
            } else {
                val manifest = requireNotNull(selected?.let(catalog::manifest)) { "Missing plugin details." }
                inspectInterruptedUpdate(manifest.id)
                val plugin = store.get(manifest.id)
                if (plugin != null) installedCatalogState(plugin, message, manifest, selected)
                else PluginDetailState(manifest = manifest, message = message)
            }
        }) { loaded ->
            val previous = state.receipt
            val receipt = loaded.receipt
            val sameInstallation = state.installed != null && state.installed?.installationId == loaded.installed?.installationId
            val preserveLifecycle = sameInstallation && previous != null &&
                (receipt == null || !acceptDetailReceipt(previous, receipt, freshSnapshot = true))
            val staleInputs = loaded.installed != null &&
                !isCurrentSettingsRead(loaded.settingsReceiptRevision, if (sameInstallation) observedInputRevision else 0)
            if (staleInputs) refreshInputs = true
            else loaded.settingsReceiptRevision?.let { observedInputRevision = it }
            val current = if (preserveLifecycle)
                loaded.copy(receipt = previous, installed = state.installed, message = state.message, error = state.error)
                else loaded
            publish(if (staleInputs && sameInstallation) current.copy(inputs = state.inputs,
                inputError = state.inputError, corruptInputs = state.corruptInputs, inputRevision = state.inputRevision,
                settingsReceiptRevision = state.settingsReceiptRevision)
            else current.copy(inputRevision = if (current.inputs != state.inputs) ++inputRevision else state.inputRevision))
        }
    }

    private fun installedCatalogState(
        plugin: InstalledPlugin, message: String?, candidate: PluginManifest?, selected: CatalogEntry?,
    ): PluginDetailState {
        val installed = installedState(plugin, message)
        val pin = selected?.release ?: return installed
        if (plugin.sourcePin?.sameCatalogArtifact(pin) == true) return installed
        return installed.copy(replacement = candidate, replacementSource = pin.repository)
    }

    internal fun install() {
        val manifest = state.manifest ?: return
        if (cleared || busy || state.installed != null) return
        val manual = zipReview
        if (manual != null) {
            if (manual.installationId != null || manual.manifest != manifest) return
            val snapshot = zipArchive
            if (snapshot != null) {
                // In-memory acquisition on main precedes enqueue and any subsequent Activity close.
                val lease = snapshot.acquire()
                installPackage("Installing…", lease) { zipImport.install(manual, lease) }
            } else {
                if (PluginHost.isHosted(getApplication<Application>())) {
                    publish(state.copy(error = true, message = "The ZIP review is unavailable. Choose the ZIP again."))
                    return
                }
                val zip = zipUri ?: return
                installPackage("Installing…") { zipImport.install(manual, openZip(zip)) }
            }
            return
        }
        val selected = entry ?: return
        installPackage("Installing…") { catalog.install(selected, expectedManifest = manifest) }
    }

    private fun installPackage(label: String, lease: PluginZipArchive.Lease? = null, install: () -> InstalledPlugin) {
        task(label, requestedEnabled = null, release = { lease?.close() }, action = {
            install().also { committed ->
                // The Store has returned. Publish even if the Detail UI closes before its callback.
                runCatching { runtime.notifyStateChanged(committed.manifest.id) }
                    .onFailure { Log.w("PluginDetailModel", "Could not notify observers of a committed installation", it) }
            }
        }) { plugin ->
            closeZipReview()
            installed(plugin)
        }
    }

    private fun inspectInterruptedUpdate(id: String) {
        if (runtime.hasPendingLiveUpdate(id)) runtime.reconcileLiveUpdate(id)
    }

    private fun openZip(uri: Uri) = getApplication<Application>().contentResolver.openInputStream(uri)
        ?: error("The selected file is unavailable. Choose the ZIP again.")

    /** Null means accepted; a rejected review never changes an operation already in progress. */
    internal fun replace(expectedInstallationId: String, reviewed: PluginManifest): String? {
        cancelInputBack()
        if (cleared || state.removed) return "This screen is closed. Reopen the catalog entry."
        val current = state.installed ?: return "This plugin is no longer installed. Close and review the catalog entry again."
        val selected = entry
        val manual = zipReview
        val zip = zipUri
        if (manual != null && PluginHost.isHosted(getApplication<Application>()) && zipArchive == null)
            return "The ZIP review is unavailable. Choose the ZIP again."
        if (selected == null && (manual == null || zip == null && zipArchive == null)) return "Close and review the package again."
        if (manual != null && (manual.installationId != expectedInstallationId || manual.manifest != reviewed))
            return "Installation changed. Choose the ZIP again."
        if (busy || state.busy || state.replacing || pendingInputs.isNotEmpty() || enableAfterSave != null || inputRequest != null || pendingReset != null || refreshInputs) {
            return if (state.loading == "Saving…" || pendingInputs.isNotEmpty()) "Wait for settings to finish saving."
                else "Wait for the current action to finish."
        }
        if (current.installationId != expectedInstallationId || state.replacement != reviewed || current.manifest.id != reviewed.id) {
            return "Installation changed. Close and review the catalog entry again."
        }
        val offer = updateOffer
        val lease = if (manual != null) zipArchive?.acquire() else null
        state = state.copy(replacing = true)
        val accepted = task("Replacing…", requestedEnabled = null, release = { lease?.close() }, action = {
            offer?.requireCurrent(store.get(offer.pluginId)?.installationId)
            val next = if (manual != null) {
                runtime.checkReplacement(reviewed.id, expectedInstallationId)
                val publication: (() -> InstalledPlugin) -> InstalledPlugin = { publish ->
                    runtime.replaceInstallation(reviewed.id, expectedInstallationId, publish = publish)
                }
                if (lease != null) zipImport.replace(manual, lease, publication)
                else zipImport.replace(manual, openZip(requireNotNull(zip)), publication)
            } else {
                catalog.replaceReviewed(requireNotNull(selected), current, reviewed)
            }
            val active = store.get(reviewed.id)
            check(if (manual != null) next.installationId != expectedInstallationId &&
                active?.installationId == next.installationId && active.sourcePin == null
            else catalogReplacementConfirmed(expectedInstallationId, next.installationId, active?.installationId,
                requireNotNull(selected).release, active?.sourcePin)) {
                "Could not confirm the replacement is active. Reopen the plugin to check its status."
            }
            val committed = requireNotNull(active)
            committed to runCatching { installedState(committed, null) }
        }) { (next, loaded) ->
            // Drafts are installation-scoped; replacement never interprets old drafts with the new schema.
            if (inputDrafts.isNotEmpty() || rawInputDrafts.isNotEmpty()) {
                sessionDrafts[expectedInstallationId] = inputDrafts.toMap() to rawInputDrafts.toMap()
            }
            inputDrafts.clear(); rawInputDrafts.clear(); pendingInputs.clear()
            enableAfterSave = null; inputRequest = null; refreshInputs = false; pendingReset = null
            committedInputs.clear(); committedReset = null; observedInputRevision = 0L
            pluginId = next.manifest.id; entry = null
            closeZipReview()
            completedCatalogUpdate = offer != null
            updateOffer = null
            val adopted = loaded.getOrElse { failure ->
                PluginDetailState(manifest = next.manifest, installed = next,
                    inputError = failure.message ?: "Could not read the replacement settings.")
            }
            observedInputRevision = adopted.settingsReceiptRevision ?: 0L
            refreshInputs = loaded.isSuccess && adopted.settingsReceiptRevision == null
            // onChanged disposes old controls synchronously; ignore their queued flush during this transition.
            publish(adopted.copy(replacing = true))
            publish(state.copy(replacing = false))
        }
        return if (accepted) null else "This screen is closed or unavailable. Reopen the plugin."
    }

    private fun installed(plugin: InstalledPlugin) {
        pluginId = plugin.manifest.id
        entry = null
        reload()
    }

    private fun readInputs(plugin: InstalledPlugin): InputRead {
        val id = plugin.manifest.id
        val before = runtime.snapshot(id)
        check(before.installationId == plugin.installationId) { "Installation changed since editing." }
        val values = runCatching { PluginInputs.loadValues(plugin) }
        val after = runtime.snapshot(id)
        check(after.installationId == plugin.installationId) { "Installation changed since editing." }
        val revision = settingsReadRevision(before.inputRevision, after.inputRevision,
            before.receipt.isConfigureInFlight(), after.receipt.isConfigureInFlight())
        return InputRead(after, revision, values.takeIf { revision != null })
    }

    private fun installedState(plugin: InstalledPlugin, message: String?): PluginDetailState {
        val read = readInputs(plugin)
        val values = read.values
        return PluginDetailState(plugin.manifest, plugin.copy(enabled = read.snapshot.enabled, refreshSuppressed = read.snapshot.refreshSuppressed), read.snapshot.receipt, message = message,
            inputs = values?.getOrNull(), inputError = values?.exceptionOrNull()?.message,
            corruptInputs = values?.exceptionOrNull() is PluginInputStateException,
            error = read.snapshot.error, restoreAvailable = read.snapshot.restoreAvailable, refreshIssue = read.snapshot.refreshIssue, settingsReceiptRevision = read.revision)
    }

    private fun captureDraft(id: String) = PluginInputDraftSnapshot(id in inputDrafts, inputDrafts[id], rawInputDrafts[id])

    private fun PluginReceipt?.isConfigureInFlight() =
        this?.event == "configure" && status in setOf("running", "waiting")

    /** Call on a committed edit/release. Pending edits coalesce by input ID while work is in flight. */
    internal fun saveInputs(edits: Map<String, Any>, enable: Boolean = false) {
        cancelInputBack()
        val plugin = state.installed ?: return
        if (cleared || state.replacing) return
        val validated = runCatching {
            val schema = CpuPolicyProjection.effectiveSchema(plugin)?.inputs.orEmpty().associateBy { it.id }
            edits.mapValues { (id, value) ->
                requireNotNull(schema[id]) { "Unknown input: $id" }.validate(value)
            }
        }.getOrElse {
            publish(state.copy(message = it.message, error = true))
            return
        }
        pendingInputs.putAll(validated.filter { (id, value) ->
            busy || pendingInputs.containsKey(id) || inputRequest?.edits?.containsKey(id) == true ||
                committedInputs.containsKey(id) || pendingReset != null || inputRequest?.reset == true ||
                refreshInputs || state.inputs?.get(id) != value
        }.mapValues { (id, value) -> QueuedInput(value, captureDraft(id)) })
        if (enable && state.canRequestEnable) enableAfterSave = DeferredEnable(foregroundActivity)
        drainInputs()
    }

    private fun drainInputs() {
        if (cleared || busy || state.receipt?.status in setOf("running", "waiting")) return
        val plugin = state.installed ?: return
        if (refreshInputs) {
            refreshInputs = false
            val committed = committedInputs.toMap()
            val reset = committedReset
            task("Saving…", requestedEnabled = null, preserveStatus = true, failed = { refreshInputs = true },
                action = { readInputs(plugin).also { it.values?.getOrThrow() } }) { read ->
                if (state.installed?.installationId != plugin.installationId) return@task
                if (!isCurrentSettingsRead(read.revision, observedInputRevision)) {
                    cancelInputBack()
                    refreshInputs = true
                    publish(state.copy(loading = null))
                    read.snapshot.receipt?.takeIf { it.isConfigureInFlight() }?.let(::acceptReceipt)
                    return@task
                }
                val revision = requireNotNull(read.revision)
                observedInputRevision = maxOf(observedInputRevision, revision)
                val saved = requireNotNull(read.values).getOrThrow()
                fun newerEdit(id: String) = id in pendingInputs || inputRequest?.edits?.containsKey(id) == true
                fun clearIfUnchanged(id: String, draft: PluginInputDraftSnapshot) {
                    if (!newerEdit(id) && draft == captureDraft(id)) {
                        inputDrafts.remove(id)
                        rawInputDrafts.remove(id)
                    }
                }
                committed.forEach { (id, applied) ->
                    retireAcknowledgedDraft(plugin.manifest.ui, saved, id, applied.value, revision > applied.revision,
                        newerEdit(id), applied.drafts, inputDrafts, rawInputDrafts)
                    if (committedInputs[id] == applied) committedInputs.remove(id)
                }
                reset?.drafts?.forEach { (id, draft) -> clearIfUnchanged(id, draft) }
                if (committedReset === reset) committedReset = null
                if (inputDrafts.isEmpty() && rawInputDrafts.isEmpty()) sessionDrafts.remove(plugin.installationId)
                observeInputBackRead(read, saved, revision)
                publish(state.copy(inputs = saved, inputRevision = ++inputRevision, settingsReceiptRevision = revision,
                    loading = null, inputError = null, corruptInputs = false))
            }
            return
        }
        if (inputRequest != null) return
        if (pendingInputs.isEmpty() && pendingReset == null) {
            val enable = enableAfterSave
            enableAfterSave = null
            if (enable != null) execute("enable", progress = null, activityAtRequest = enable.activity)
            return
        }
        val reset = pendingReset
        val queued = if (reset == null) pendingInputs.toMap().also { pendingInputs.clear() } else emptyMap()
        val request = InputRequest("ui/settings/${UUID.randomUUID()}", queued.mapValues { it.value.value },
            reset ?: queued.mapValues { it.value.draft }, reset != null)
        pendingReset = null
        inputRequest = request
        observeInputBackRequest(plugin, request)
        task("Saving…", requestedEnabled = null, failed = {
            if (inputRequest?.key == request.key) {
                inputRequest = null
                pendingInputs.clear()
                enableAfterSave = null
                pendingReset = null
            }
        }, action = {
            try {
                runtime.configureInputs(plugin.manifest.id, plugin.installationId, request.edits, request.key, reset = request.reset) { receipt ->
                    main.post { acceptReceipt(receipt) }
                }
            } catch (failure: Exception) {
                runtime.status(request.key) ?: throw failure
            }
        }, done = ::acceptReceipt)
    }

    internal fun resetInputs() {
        cancelInputBack()
        if (state.installed == null || cleared || state.replacing) return
        pendingInputs.clear()
        pendingReset = (inputDrafts.keys + rawInputDrafts.keys).associateWith(::captureDraft)
        enableAfterSave = null
        drainInputs()
    }

    internal fun restoreAction(generation: String?) = restoreMenuAction(generation,
        current = { state.takeUnless { cleared || busy || hasPendingInputEdits } }) { plugin, revision ->
        val key = "ui/${UUID.randomUUID()}"
        val progress = if (BatteryRestorationInspection.supports(plugin)) "Verifying restoration…" else "Restoring…"
        task(progress, { runtime.restoreChanges(plugin.manifest.id, plugin.installationId, revision, key) }, ::acceptReceipt)
    }

    internal val hasPendingInputWork: Boolean
        get() = hasPendingInputEdits || inputRequest != null || refreshInputs || state.loading == "Saving…"

    /** A pure preflight for Back previews. Committing Back captures only work accepted by saveInputs. */
    internal fun inputBackCandidate(): PluginInputBackCandidate? {
        val plugin = state.installed ?: return null
        val request = inputRequest ?: return null
        if (cleared || plugin.enabled || request.reset || request.edits.isEmpty() || pendingReset != null ||
            enableAfterSave != null || state.waiting || state.replacing || state.removed || state.staleUpdateOffer ||
            state.error || state.inputError != null || state.corruptInputs || state.inputs == null) return null
        return PluginInputBackCandidate(plugin.installationId, request.key)
    }

    internal fun trackInputBack(candidate: PluginInputBackCandidate): Boolean {
        cancelInputBack()
        if (inputBackCandidate() != candidate || pendingInputs.isEmpty()) return false
        val request = requireNotNull(inputRequest)
        val queued = pendingInputs.toMap()
        val activeValues = requireNotNull(state.inputs) + request.edits
        inputBackTicket = InputBackTicket(candidate, queued, activeValues,
            activeValues + queued.mapValues { it.value.value })
        return true
    }

    internal val inputBackStatus: PluginInputBackStatus?
        get() = inputBackTicket?.let { if (it.ready) PluginInputBackStatus.READY else PluginInputBackStatus.WAITING }

    internal fun cancelInputBack() { inputBackTicket = null }

    private fun observeInputBackRequest(plugin: InstalledPlugin, request: InputRequest) {
        val ticket = inputBackTicket ?: return
        if (plugin.installationId != ticket.candidate.installationId || plugin.enabled || !ticket.activeSucceeded ||
            ticket.queuedKey != null || request.reset || request.edits != ticket.queued.mapValues { it.value.value } ||
            request.drafts != ticket.queued.mapValues { it.value.draft }) {
            cancelInputBack()
            return
        }
        ticket.queuedKey = request.key
    }

    private fun observeInputBackReceipt(receipt: PluginReceipt) {
        val ticket = inputBackTicket ?: return
        if (receipt.event != "configure" ||
            receipt.generation != null && receipt.generation != ticket.candidate.installationId ||
            receipt.key != ticket.candidate.requestKey && receipt.key != ticket.queuedKey ||
            receipt.status in setOf("fail", "unknown", "cancelled", "waiting")) {
            cancelInputBack()
            return
        }
        // Configure's direct callback can precede the generation-bearing journal snapshot.
        // It can report failure, but only the ordinary snapshot/readback proves success.
        if (receipt.generation == null) return
        if (receipt.status == "success") {
            if (receipt.key == ticket.candidate.requestKey) ticket.activeSucceeded = true
            else ticket.successRevision = receipt.revision
        }
    }

    private fun observeInputBackRead(read: InputRead, saved: Map<String, Any>, revision: Long) {
        val ticket = inputBackTicket ?: return
        val snapshot = read.snapshot
        val receipt = snapshot.receipt
        if (snapshot.installationId != ticket.candidate.installationId || snapshot.enabled ||
            receipt == null || receipt.generation != ticket.candidate.installationId || receipt.event != "configure" ||
            receipt.status != "success" || revision < receipt.revision || pendingReset != null || enableAfterSave != null) {
            cancelInputBack()
            return
        }
        if (ticket.queuedKey == null) {
            if (receipt.key != ticket.candidate.requestKey || !inputBackValuesMatch(ticket.activeValues, saved) ||
                pendingInputs != ticket.queued) {
                cancelInputBack()
            } else {
                ticket.activeSucceeded = true
            }
            return
        }
        val successRevision = ticket.successRevision
        if (successRevision != null && receipt.revision != successRevision || receipt.key != ticket.queuedKey ||
            !inputBackValuesMatch(ticket.expectedValues, saved) || pendingInputs.isNotEmpty() || inputRequest != null) {
            cancelInputBack()
            return
        }
        ticket.successRevision = receipt.revision
        // The caller publishes these incoming values next. Do not inspect the previous loading state.
        ticket.ready = true
    }

    private fun inputBackValuesMatch(expected: Map<String, Any>, saved: Map<String, Any>): Boolean =
        (expected.keys + saved.keys).all { id ->
            CpuPolicyProjection.savedChoice(state.manifest?.ui, expected, id) ==
                CpuPolicyProjection.savedChoice(state.manifest?.ui, saved, id)
        }

    internal fun canRefreshApplications(): Boolean = state.canRefreshApplications(
        hasPendingInputWork || inputDrafts.isNotEmpty() || rawInputDrafts.isNotEmpty(),
    )

    internal fun refreshApplications() {
        if (canRefreshApplications()) execute("run", "Refreshing applications…")
    }

    internal fun execute(event: String, progress: String? = null) =
        execute(event, progress, activityAtRequest = foregroundActivity)

    private fun execute(event: String, progress: String?, activityAtRequest: WeakReference<Activity>?) {
        cancelInputBack()
        val plugin = state.installed ?: return
        if (event == "disable") {
            pendingInputs.clear()
            enableAfterSave = null
            pendingReset = null
        }
        if (busy || state.receipt?.status == "running" && !(event == "disable" && state.canCancelSessionStart)) return
        if (state.waiting && event != "disable") return
        if (event == "enable" && !state.canRequestEnable) return
        if (event == "disable" && !plugin.enabled && !state.waiting &&
            state.receipt?.event == "disable" && state.receipt?.status == "success") return
        val key = "ui/${UUID.randomUUID()}"
        val label = progress ?: when (event) { "enable" -> "Enabling…"; "disable" -> "Disabling…"; else -> "Applying…" }
        task(label, requestedEnabled = when (event) {
            "enable" -> true
            "disable" -> false
            else -> null
        }, action = {
            runtime.approveInstallation(plugin.manifest.id, plugin.installationId)
            // The scoped observer owns updates. A waiting request must not retain this ViewModel.
            if ((plugin.manifest.runtime == "native" || plugin.manifest.session != null) && event != "disable") {
                val activity = requireNotNull(activityAtRequest?.get()) { "Open injector to start this session." }
                runtime.executeForeground(activity, plugin.manifest.id, event, key, plugin.installationId)
            } else runtime.execute(plugin.manifest.id, event, key, plugin.installationId)
        }) { receipt -> acceptReceipt(receipt) }
    }

    private fun observe(id: String) {
        if (observedId == id) return
        observation?.close()
        observedId = id
        observation = runtime.observe(id) observer@{ snapshot ->
            // Our replacement emits before its task adopts the returned installation.
            if (!cleared && observedId == snapshot.id && state.replacing &&
                state.installed?.installationId != snapshot.installationId) {
                revalidateInstallation()
                return@observer
            }
            if (cleared || observedId != snapshot.id || !acceptInstallationObservation(snapshot.id, snapshot.installationId)) return@observer
            if (snapshot.inputRevision > observedInputRevision) {
                observedInputRevision = snapshot.inputRevision
                refreshInputs = true
            }
            val receipt = snapshot.receipt
            val current = state.receipt
            if (receipt != null && current != null && receipt.revision < current.revision) {
                drainInputs()
                return@observer
            }
            state.installed?.takeIf { it.installationId == snapshot.installationId }?.let { plugin ->
                if (plugin.enabled != snapshot.enabled || plugin.refreshSuppressed != snapshot.refreshSuppressed ||
                    state.restoreAvailable != snapshot.restoreAvailable || state.refreshIssue != snapshot.refreshIssue) {
                    publish(state.copy(installed = plugin.copy(enabled = snapshot.enabled, refreshSuppressed = snapshot.refreshSuppressed),
                        restoreAvailable = snapshot.restoreAvailable, refreshIssue = snapshot.refreshIssue))
                }
            }
            if (receipt != null) acceptReceipt(receipt) else drainInputs()
        }
    }

    private fun acceptReceipt(receipt: PluginReceipt) {
        if (cleared || receipt.id != observedId) return
        val ticket = inputBackTicket
        if (receipt.key == ticket?.candidate?.requestKey || receipt.key == ticket?.queuedKey ||
            acceptDetailReceipt(state.receipt, receipt) || inputRequest?.key == receipt.key &&
            (state.receipt?.key != receipt.key || acceptDetailReceipt(state.receipt, receipt))) {
            observeInputBackReceipt(receipt)
        }
        // A later request can own the public status while this edit's acknowledgement is still in flight.
        inputRequest?.takeIf { it.key == receipt.key &&
            (state.receipt?.key != receipt.key || acceptDetailReceipt(state.receipt, receipt)) }?.let { request ->
            when (receipt.status) {
                "success" -> {
                    committedInputs.putAll(request.edits.mapValues { (id, value) ->
                        CommittedInput(value, receipt.revision, request.drafts.getValue(id))
                    })
                    if (request.reset) committedReset = request
                    inputRequest = null
                    refreshInputs = true
                }
                "fail" -> {
                    retireRejectedDrafts(request)
                    inputRequest = null
                    enableAfterSave = null
                }
                "unknown", "cancelled" -> {
                    inputRequest = null
                    pendingInputs.clear()
                    enableAfterSave = null
                    pendingReset = null
                }
            }
        }
        if (!acceptDetailReceipt(state.receipt, receipt)) {
            if (!busy) {
                publish(state.copy(loading = null))
                drainInputs()
            }
            return
        }
        val failed = receipt.status in setOf("fail", "unknown")
        if (receipt.event == "disable" && receipt.status in setOf("running", "success")) {
            enableAfterSave = null
        }
        if (receipt.event == "configure" && receipt.status == "success") {
            observedInputRevision = maxOf(observedInputRevision, receipt.revision)
            refreshInputs = true
        }
        publish(state.copy(receipt = receipt, loading = if (busy) state.loading else null,
            message = null, error = failed))
        if (drainsSettingsAfterReceipt(receipt.status)) drainInputs()
    }

    private fun retireRejectedDrafts(request: InputRequest) {
        val plugin = state.installed ?: return
        if (request.reset || state.inputs == null || state.corruptInputs) return
        val schema = CpuPolicyProjection.effectiveSchema(plugin)
        val types = schema?.inputs.orEmpty().associate { it.id to it.type }
        val retired = request.edits.keys.filterTo(mutableSetOf()) { id ->
            val type = types[id] ?: PluginInputType.CHOICE.takeIf {
                plugin.manifest.ui?.cpuPolicies == true && CpuPolicyProjection.reserved(id)
            }
            type in setOf(PluginInputType.CHOICE, PluginInputType.TOGGLE, PluginInputType.SLIDER, PluginInputType.APPLICATIONS) &&
                id !in pendingInputs && request.drafts[id]?.raw == null &&
                request.drafts[id] == captureDraft(id)
        }
        // Range endpoints are one edit; keep both drafts if either has a newer edit.
        schema?.ranges.orEmpty().forEach { range ->
            if (range.lower in request.edits && range.upper in request.edits &&
                (range.lower !in retired || range.upper !in retired)) {
                retired.remove(range.lower)
                retired.remove(range.upper)
            }
        }
        retired.forEach { id ->
            inputDrafts.remove(id)
            rawInputDrafts.remove(id)
        }
    }

    internal fun remove() {
        cancelInputBack()
        val plugin = state.installed ?: return
        if (busy || plugin.enabled || state.receipt?.status in setOf("running", "waiting", "unknown")) return
        task("Removing…", { runtime.remove(plugin.manifest.id, plugin.installationId) }) {
            publish(state.copy(removed = true, loading = null))
        }
    }

    internal fun loadFiles(done: (Result<List<Pair<String, String>>>) -> Unit) {
        val plugin = state.installed ?: return
        if (busy) return
        task("Loading files…", {
            plugin.directory.walkTopDown().filter { it.isFile }.take(300).map { file ->
                file.relativeTo(plugin.directory).path to
                    if (file.extension in setOf("sh", "json", "txt", "md") && file.length() <= 32_768)
                        file.readText() else "${file.length()} bytes"
            }.toList()
        }) { files ->
            publish(state.copy(loading = null))
            done(Result.success(files))
        }
    }

    private fun <T> task(label: String, action: () -> T, done: (T) -> Unit) {
        task(label, requestedEnabled = null, action = action, done = done)
    }

    private fun <T> task(label: String, requestedEnabled: Boolean?, failed: (Throwable) -> Unit = {},
        preserveStatus: Boolean = false,
        discard: (T) -> Unit = {}, release: () -> Unit = {},
        action: () -> T, done: (T) -> Unit): Boolean {
        if (busy || cleared || state.removed) { release(); return false }
        if (label != "Saving…") cancelInputBack()
        busy = true
        try {
            publish(state.copy(loading = label, loadingEnabled = requestedEnabled,
                message = if (preserveStatus) state.message else null, error = preserveStatus && state.error))
            // Rendering may synchronously finish the Activity and clear/shut down this model.
            // No submission was accepted yet; do not enqueue or turn normal teardown into a crash.
            if (cleared || state.removed) {
                release()
                busy = false
                state = state.copy(loading = null, loadingEnabled = null, replacing = false)
                return false
            }
            val command = Runnable {
                val outcome = try { runCatching(action) } finally { release() }
                val delivery = Runnable deliver@{
                    if (cleared || state.removed) { outcome.onSuccess(discard); return@deliver }
                    busy = false
                    outcome.fold(onSuccess = {
                        try { done(it) } catch (error: Throwable) { discard(it); throw error }
                        drainInputs()
                    }, onFailure = {
                        cancelInputBack()
                        failed(it)
                        val message = if (it is CatalogHttpException)
                            it.reviewMessage(getApplication<Application>().resources.configuration.locales[0])
                        else it.message ?: "The action failed. Try again."
                        publish(if (preserveStatus) state.copy(loading = null, inputError = message)
                            else state.copy(loading = null, replacing = false, message = message, error = true,
                                staleUpdateOffer = it is StaleCatalogUpdateOffer))
                        if (!preserveStatus && refreshInputs) drainInputs()
                    })
                }
                try {
                    if (!main.post(delivery)) outcome.onSuccess(discard)
                } catch (error: Throwable) {
                    outcome.onSuccess(discard)
                    throw error
                }
            }
            // Catch only rejection by the executor, never an equally typed render/observer error.
            val rejection = try { worker.execute(command); null }
                catch (error: RejectedExecutionException) { error }
            if (rejection != null) {
                cancelInputBack()
                release()
                busy = false
                if (!cleared && !state.removed) failed(rejection)
                val reset = state.copy(loading = null, loadingEnabled = null, replacing = false)
                val message = "Could not start the action. Reopen the plugin."
                val rejected = if (preserveStatus) reset.copy(inputError = message)
                    else reset.copy(error = true, message = message)
                if (cleared || state.removed) state = rejected else publish(rejected)
                // Do not run success callbacks or automatically retry input work on rejection.
                return false
            }
            return true
        } catch (error: Throwable) {
            cancelInputBack()
            release()
            busy = false
            state = state.copy(loading = null, loadingEnabled = null, replacing = false)
            throw error
        }
    }

    private fun closeZipReview() {
        zipArchive?.close()
        zipArchive = null
        zipReview = null
        zipUri = null
    }

    private fun publish(value: PluginDetailState) {
        inputBackTicket?.let { ticket ->
            if (value.installed?.installationId != ticket.candidate.installationId || value.installed?.enabled != false ||
                value.removed || value.replacing || value.staleUpdateOffer || value.error || value.inputError != null ||
                value.corruptInputs || value.loadingEnabled == true) cancelInputBack()
        }
        if (state.installed == null && value.installed != null && inputDrafts.isEmpty()) {
            sessionDrafts[value.installed.installationId]?.let { (values, raw) ->
                inputDrafts.putAll(values)
                rawInputDrafts.putAll(raw)
            }
        }
        state = value
        value.installed?.let { observe(it.manifest.id) }
        onChanged?.invoke()
    }

    internal fun releaseApplicationPageModel() = onCleared()

    override fun onCleared() {
        cancelInputBack()
        state.installed?.let { plugin ->
            if (inputDrafts.isNotEmpty() || rawInputDrafts.isNotEmpty()) {
                sessionDrafts[plugin.installationId] = inputDrafts.toMap() to rawInputDrafts.toMap()
                if (sessionDrafts.size > 16) sessionDrafts.remove(sessionDrafts.keys.first())
            }
        }
        cleared = true
        closeZipReview()
        observation?.close()
        observation = null
        foregroundActivity = null
        enableAfterSave = null
        onChanged = null
        // Let an explicitly started mutation finish; never interrupt installation halfway through.
        worker.shutdown()
    }

    private companion object {
        // Keep navigation drafts in this app session only, scoped to the exact installation.
        val sessionDrafts = linkedMapOf<String, Pair<Map<String, Any?>, Map<String, String>>>()
    }
}


internal fun isCurrentSettingsRead(revision: Long?, observedRevision: Long): Boolean =
    revision != null && revision >= observedRevision

internal fun settingsReadRevision(before: Long, after: Long, configuringBefore: Boolean, configuringAfter: Boolean): Long? =
    before.takeIf { it == after && !configuringBefore && !configuringAfter }

internal fun drainsSettingsAfterReceipt(status: String): Boolean =
    status in setOf("success", "fail", "cancelled", MIUI_INVENTORY_STATUS)

internal data class PluginInputDraftSnapshot(val hasParsed: Boolean, val parsed: Any?, val raw: String?)

internal fun retireAcknowledgedDraft(schema: PluginInputs?, saved: Map<String, Any>, id: String, applied: Any,
    superseded: Boolean, newerEdit: Boolean, submitted: PluginInputDraftSnapshot,
    parsed: MutableMap<String, Any?>, raw: MutableMap<String, String>) {
    if (newerEdit || !superseded && CpuPolicyProjection.savedChoice(schema, saved, id) != applied) return
    if (submitted == PluginInputDraftSnapshot(id in parsed, parsed[id], raw[id])) {
        parsed.remove(id)
        raw.remove(id)
    }
}
