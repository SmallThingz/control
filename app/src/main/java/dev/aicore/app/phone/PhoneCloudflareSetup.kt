package dev.aicore.app.phone

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import dev.aicore.app.R
import java.util.UUID
import java.util.concurrent.ExecutorService
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.NativePermissionDialog
import smallthingz.ui.components.NativeSegmentedChoice

/** Main-thread setup owner. Retain only this model across configuration changes, never its
 * attachment. Attach only while foreground and after saved Settings inputs are loaded; detach
 * on pause/destroy without cancelling the model. Browser pause is expected. Process death starts
 * a fresh login. Durable journal handles are allocated on the worker only after confirmation.
 */
internal class PhoneCloudflareSetup internal constructor(
    private val login: CloudflareAccountLogin,
    private val loopbackOrigin: String,
    private val journals: Journals,
    private val http: CloudflareManagementHttp,
    private val worker: ExecutorService,
    private val post: (() -> Unit) -> Unit,
) : AutoCloseable {
    constructor(context: Context, loopbackOrigin: String) : this(
        CloudflareAccountLogin(context.applicationContext), loopbackOrigin, durableJournals(context),
        CloudflareManagementHttp(), newIdleSerialWorker(),
        { work -> check(Handler(Looper.getMainLooper()).post(work)) },
    )

    internal enum class Phase { INTRO, LOGIN, CLEANING, LOADING, CHOOSING, REVIEW, PREPARING, FAILED, READY, CLOSED }
    internal var phase = Phase.INTRO
        private set
    private var generation = 0L
    private var attempt: CloudflareAccountLogin.Attempt? = null
    private var session: CloudflareCertificateSession? = null
    private var api: CloudflareManagementClient? = null
    private var calls: CloudflareRequestScope? = null
    private var browserUrl: String? = null
    private var catalogue: Catalogue? = null
    private var selected: Int? = null
    private var prepared: CloudflarePreparedNamedSetup? = null
    @Volatile private var journal: CloudflareSetupJournal? = null
    private var failureMessage = R.string.rc_cloudflare_setup_failed
    private var remoteEffectsPossible = false
    private var host: Host? = null

    private data class Catalogue(val selection: CloudflareAccountSelection,
        val existing: CloudflareExistingChoices, val proposed: CloudflareNewConnection,
        val resumes: Map<Int, CloudflareSetupJournalSnapshot>)

    /** The actual durable implementation is shared by production and focused host controls.
     * No journal slot is needed to read history. open is called only by review confirmation.
     */
    internal interface Journals {
        fun history(): List<CloudflareSetupJournalSnapshot>
        fun open(resume: CloudflareSetupJournalSnapshot?): CloudflareSetupJournal
    }

    /** A replaceable presentation, also used by focused controller tests. No Activity is
     * captured by login/HTTP callbacks; all delivery goes through the current attachment.
     */
    internal interface Host : AutoCloseable {
        fun render()
        fun selectionChanged()
        fun openBrowser(url: String): Boolean
        fun prepared(value: CloudflarePreparedNamedSetup, journal: CloudflareSetupJournal): Boolean
        fun closed()
    }

    init { CloudflareManagementClient.requireLoopbackService(loopbackOrigin) }

    fun attach(activity: Activity, onOpenBrowser: (String) -> Boolean,
        onPrepared: (CloudflarePreparedNamedSetup, CloudflareSetupJournalStore) -> Boolean, onClosed: () -> Unit): AutoCloseable =
        attachHost(WindowHost(activity, onOpenBrowser, onPrepared, onClosed))

    internal fun attachHost(next: Host): AutoCloseable {
        check(phase != Phase.CLOSED)
        val previous = host
        host = null
        previous?.close()
        host = next
        refresh()
        return AutoCloseable {
            if (host === next) host = null
            next.close()
        }
    }

    internal fun beginLogin() {
        if (phase != Phase.INTRO) return
        phase = Phase.LOGIN
        val ticket = ++generation
        refresh()
        if (phase != Phase.LOGIN || generation != ticket) return
        attempt = login.begin(ticket) { delivered, event ->
            if (delivered != generation || phase == Phase.CLOSED) {
                event.attempt.cancel()
                return@begin
            }
            when (event) {
                is CloudflareAccountLogin.Event.OpenBrowser -> {
                    browserUrl = event.url
                    refresh()
                }
                is CloudflareAccountLogin.Event.Cleaning -> {
                    browserUrl = null
                    phase = Phase.CLEANING
                    refresh()
                }
                is CloudflareAccountLogin.Event.Failed -> fail(R.string.rc_cloudflare_login_failed)
                is CloudflareAccountLogin.Event.Ready -> {
                    browserUrl = null
                    val credential = event.attempt.takeSession()
                    if (credential == null) fail(R.string.rc_cloudflare_login_failed)
                    else {
                        session = credential
                        val client = CloudflareManagementClient(credential, http)
                        api = client
                        phase = Phase.LOADING
                        refresh()
                        if (phase != Phase.LOADING || generation != ticket) return@begin
                        dispatch(ticket, {
                            val selection = client.certificateSelection(it)
                            val existing = client.existingChoices(selection, loopbackOrigin, it)
                            val resumes = matchingPrepared(client, selection, existing, it)
                            Catalogue(selection, existing, client.suggestNewConnection(selection), resumes)
                        }) { value ->
                            catalogue = value
                            selected = null
                            phase = Phase.CHOOSING
                            refresh()
                        }
                    }
                }
            }
        }
    }

    internal fun select(index: Int) {
        val choices = catalogue ?: return
        if (phase != Phase.CHOOSING || index !in 0..choices.existing.compatible.size) return
        selected = index
        host?.selectionChanged()
    }

    internal fun review() {
        if (phase != Phase.CHOOSING || selected == null) return
        phase = Phase.REVIEW
        refresh()
    }

    internal fun back() {
        if (phase != Phase.REVIEW) return
        phase = Phase.CHOOSING
        refresh()
    }

    /** Only the explicit review confirmation reaches remote mutation/adoption or the journal. */
    internal fun confirm() {
        if (phase != Phase.REVIEW) return
        val value = catalogue ?: return
        val choice = selected ?: return
        val client = api ?: return
        val resume = value.resumes[choice]
        val ticket = generation
        phase = Phase.PREPARING
        remoteEffectsPossible = resume == null
        refresh()
        if (phase != Phase.PREPARING || generation != ticket) return
        dispatch(ticket, { scope ->
            scope.check()
            val ownedJournal = journals.open(resume)
            journal = ownedJournal // Retain through cancellation until the FIFO finalizer drains.
            scope.check()
            val setup = CloudflareNamedSetup(client, loopbackOrigin)
            if (resume != null) {
                val result = setup.resumePrepared(checkNotNull(resume.prepared), scope)
                scope.check()
                // A changed/resolved receipt cannot be published as the selected pending setup.
                if (journals.history().none { it == resume && it.pending })
                    throw CloudflareFailure(CloudflareFailure.Kind.LOCAL_PERSISTENCE)
                scope.check()
                result
            } else if (choice == 0) setup.create(value.selection.account, value.selection.zone,
                value.proposed.hostname, value.proposed.tunnelName, ownedJournal, scope)
            else value.existing.compatible[choice - 1].let {
                setup.adopt(value.selection.account, value.selection.zone, it.hostname, it.tunnel.id, ownedJournal, scope)
            }
        }) { result ->
            when (result) {
                is CloudflareNamedSetupResult.Ready -> {
                    prepared = result.value
                    phase = Phase.READY
                    releaseSession()
                    refresh()
                }
                is CloudflareNamedSetupResult.Failed -> {
                    remoteEffectsPossible = resume == null && (result.retainedResources.isNotEmpty() ||
                        result.uncertainStep != null || result.failure.outcomeUnknown)
                    fail(messageFor(result.failure))
                }
            }
        }
    }

    private fun matchingPrepared(client: CloudflareManagementClient, selection: CloudflareAccountSelection,
        existing: CloudflareExistingChoices, scope: CloudflareRequestScope): Map<Int, CloudflareSetupJournalSnapshot> {
        val pending = journals.history().filter { it.pending && it.prepared != null }
        val matches = linkedMapOf<Int, CloudflareSetupJournalSnapshot>()
        for ((index, choice) in existing.compatible.withIndex()) {
            val candidates = pending.filter {
                val binding = checkNotNull(it.prepared)
                binding.accountId == selection.account.id && binding.zoneId == selection.zone.id &&
                    binding.tunnelId == choice.tunnel.id && binding.publicOrigin == choice.publicOrigin
            }
            if (candidates.isEmpty()) continue
            // At most eight durable receipts can require these extra read-only joins. Do not
            // select an older changed fingerprint when another exact receipt is resumable.
            val config = client.configuration(choice.tunnel, scope)
            val dns = client.dns(selection.zone, choice.hostname, scope).singleOrNull() ?: continue
            if (!config.compatible(choice.hostname, loopbackOrigin) || dns.type != "CNAME" || !dns.proxied ||
                dns.target != "${choice.tunnel.id}.cfargotunnel.com") continue
            val fingerprint = config.fingerprint()
            candidates.firstOrNull {
                val binding = checkNotNull(it.prepared)
                binding.dnsRecordId == dns.id && binding.configurationFingerprint == fingerprint
            }?.let { matches[index + 1] = it }
        }
        scope.check()
        return matches
    }

    private fun <T> dispatch(ticket: Long, operation: (CloudflareRequestScope) -> T, complete: (T) -> Unit) {
        val scope = CloudflareRequestScope()
        calls = scope
        try {
            worker.execute {
                val result = runCatching { scope.check(); operation(scope) }
                post {
                    if (generation != ticket || phase == Phase.CLOSED || calls !== scope || scope.cancelled) return@post
                    calls = null
                    result.fold(complete) { failure ->
                        fail(if (failure is CloudflareFailure) messageFor(failure) else R.string.rc_cloudflare_setup_failed)
                    }
                }
            }
        } catch (_: RuntimeException) { fail(R.string.rc_cloudflare_setup_failed) }
    }

    private fun messageFor(failure: CloudflareFailure): Int = when (failure.kind) {
        CloudflareFailure.Kind.CAPABILITY_UNAVAILABLE, CloudflareFailure.Kind.PERMISSION -> R.string.rc_cloudflare_capability_denied
        else -> R.string.rc_cloudflare_setup_failed
    }

    private fun fail(message: Int) {
        if (phase == Phase.CLOSED) return
        generation++
        browserUrl = null
        failureMessage = message
        phase = Phase.FAILED
        calls?.cancel(); calls = null
        attempt?.cancel(); attempt = null
        releaseSession()
        refresh()
    }

    private fun releaseSession() {
        api = null
        session?.close()
        session = null
    }

    private fun refresh() {
        val current = host ?: return
        try { current.render() } catch (_: RuntimeException) { close(); return }
        if (host !== current || phase == Phase.CLOSED) return
        val url = browserUrl
        if (url != null && phase == Phase.LOGIN) {
            // Consume before invoking the Activity: browser pause/reattach must not relaunch it.
            browserUrl = null
            val opened = runCatching { current.openBrowser(url) }.getOrDefault(false)
            if (!opened && phase == Phase.LOGIN) {
                if (host !== current) browserUrl = url // Detached before launch; still unsent.
                else fail(R.string.rc_cloudflare_login_open_failed)
            }
        }
        val ready = prepared
        if (ready != null && phase == Phase.READY && host === current) {
            prepared = null // One delivery, including callbacks which detach/reenter.
            val accepted = runCatching { current.prepared(ready, checkNotNull(journal)) }.getOrDefault(false)
            if (phase == Phase.CLOSED) return
            if (accepted) close() else fail(R.string.rc_cloudflare_setup_interrupted)
        }
    }

    override fun close() {
        if (phase == Phase.CLOSED) return
        generation++ // Retire publication before cancelling owned work.
        phase = Phase.CLOSED
        browserUrl = null
        prepared = null
        catalogue = null
        calls?.cancel(); calls = null
        attempt?.cancel(); attempt = null
        releaseSession()
        // FIFO retirement, after the operation has recorded returned IDs/uncertainty. The
        // presentation's onClosed is not evidence that this durable bookkeeping has drained.
        runCatching { worker.execute { settleJournal() } }
        worker.shutdown() // Drain already submitted cancellation checks; never start a retry.
        val previous = host
        host = null
        try { previous?.closed() } finally { previous?.close() }
    }

    private fun settleJournal() {
        val durable = journal as? CloudflareSetupJournalStore ?: return
        // Failure to inspect/abandon leaves the receipt intact for explicit recovery. No remote
        // deletion, retry, history pruning, or inference that a mutation did not happen.
        runCatching {
            val snapshot = durable.snapshot()
            if (snapshot?.prepared != null) return // Normal Apply still owns this prepared journal.
            if (snapshot?.pending == true && snapshot.events.size == 1 &&
                snapshot.events.single() is CloudflareSetupEvent.Started) durable.abandonUnmutated()
            durable.close()
        }
    }

    private inner class WindowHost(activity: Activity, openBrowser: (String) -> Boolean,
        prepared: (CloudflarePreparedNamedSetup, CloudflareSetupJournalStore) -> Boolean, closed: () -> Unit) : Host {
        private var activity: Activity? = activity
        private var browserCallback: ((String) -> Boolean)? = openBrowser
        private var preparedCallback: ((CloudflarePreparedNamedSetup, CloudflareSetupJournalStore) -> Boolean)? = prepared
        private var closedCallback: (() -> Unit)? = closed
        private var dialog: NativePermissionDialog? = null
        private var choices: NativeSegmentedChoice? = null
        private var rows: List<NativeChoice> = emptyList()
        private var presentation = 0L

        private fun live() = host === this && activity?.let { !it.isFinishing && !it.isDestroyed } == true
        override fun openBrowser(url: String) = live() && browserCallback?.invoke(url) == true
        override fun prepared(value: CloudflarePreparedNamedSetup, journal: CloudflareSetupJournal) =
            live() && journal is CloudflareSetupJournalStore && preparedCallback?.invoke(value, journal) == true
        override fun closed() { closedCallback?.invoke() }

        override fun render() {
            if (!live()) return
            dismiss()
            val owner = activity ?: return
            val version = presentation
            val shownPhase = phase
            val style = PhoneStyle(owner)
            val body = LinearLayout(owner).apply { orientation = LinearLayout.VERTICAL }
            fun text(id: Int) { body.addView(style.text(owner.getString(id))) }
            var summary = R.string.rc_cloudflare_sign_in
            var allow = R.string.rc_cloudflare_sign_in
            var deny = R.string.rc_main_cancel
            var enabled = false
            when (shownPhase) {
                Phase.INTRO -> { text(R.string.rc_cloudflare_sign_in_hint); enabled = true }
                Phase.LOGIN -> text(R.string.rc_cloudflare_signing_in)
                Phase.CLEANING -> text(R.string.rc_cloudflare_setup_cleanup)
                Phase.LOADING -> text(R.string.rc_cloudflare_setup_preparing)
                Phase.CHOOSING -> {
                    summary = R.string.rc_cloudflare_choose_connection
                    allow = R.string.rc_onboarding_continue
                    val value = catalogue ?: return
                    body.addView(style.text(owner.getString(R.string.rc_cloudflare_account_zone,
                        value.selection.account.name, value.selection.zone.name)))
                    rows = listOf(NativeChoice("0", owner.getString(R.string.rc_cloudflare_create_connection) + "\n" + value.proposed.publicOrigin,
                        semantics = NativeChoiceSemantics.RADIO)) + value.existing.compatible.mapIndexed { index, item ->
                        NativeChoice((index + 1).toString(), owner.getString(R.string.rc_cloudflare_use_connection) + "\n" + item.publicOrigin,
                            semantics = NativeChoiceSemantics.RADIO)
                    }
                    choices = NativeSegmentedChoice(owner, style.settingsSelectionPalette,
                        style.appearance.settingsSelectors.segmented.choiceStyle, maxColumns = 1, fixedColumns = 1,
                        activateOnFocusNavigation = false).apply {
                        bind(rows, selected?.toString())
                        onSelectionRequest = { id ->
                            if (!live() || presentation != version || phase != Phase.CHOOSING) false
                            else { id.toIntOrNull()?.let(::select); true }
                        }
                        body.addView(this)
                    }
                    if (value.existing.compatible.isEmpty()) text(R.string.rc_cloudflare_no_existing_connections)
                    for (excluded in value.existing.excluded) {
                        body.addView(style.text(excluded.tunnel.name + "\n" +
                            owner.getString(R.string.rc_cloudflare_connection_incompatible), secondary = true))
                    }
                    enabled = selected != null
                }
                Phase.REVIEW -> {
                    val value = catalogue ?: return
                    val index = selected ?: return
                    val origin = if (index == 0) value.proposed.publicOrigin else value.existing.compatible[index - 1].publicOrigin
                    summary = R.string.rc_cloudflare_choose_connection
                    allow = if (index == 0) R.string.rc_cloudflare_create_connection else R.string.rc_cloudflare_use_connection
                    deny = R.string.rc_browser_back
                    body.addView(style.text(owner.getString(if (index == 0) R.string.rc_cloudflare_confirm_create else R.string.rc_cloudflare_confirm_use, origin)))
                    enabled = true
                }
                Phase.PREPARING -> text(R.string.rc_cloudflare_setup_preparing)
                Phase.FAILED -> {
                    text(failureMessage)
                    if (remoteEffectsPossible) text(R.string.rc_cloudflare_uncertain_remote)
                    allow = R.string.rc_about_close
                    enabled = true
                }
                Phase.READY, Phase.CLOSED -> return
            }
            fun admitted() = live() && presentation == version && phase == shownPhase
            dialog = NativePermissionDialog(owner, style.reverbTheme.controlTheme, null,
                owner.getString(R.string.rc_cloudflare_sign_in), owner.getString(summary),
                owner.getString(deny), owner.getString(allow), scopeBody = body,
                onDeny = { if (admitted()) { if (phase == Phase.REVIEW) back() else this@PhoneCloudflareSetup.close() } },
                onAllow = {
                    if (admitted()) when (phase) {
                        Phase.INTRO -> beginLogin()
                        Phase.CHOOSING -> review()
                        Phase.REVIEW -> confirm()
                        Phase.FAILED -> this@PhoneCloudflareSetup.close()
                        else -> Unit
                    }
                }, onCancel = { if (admitted()) this@PhoneCloudflareSetup.close() }).also {
                it.setAllowEnabled(enabled)
                it.show()
            }
        }

        override fun selectionChanged() {
            if (!live() || phase != Phase.CHOOSING) return
            choices?.bind(rows, selected?.toString())
            dialog?.setAllowEnabled(selected != null)
        }

        private fun dismiss() {
            presentation++
            val old = dialog
            dialog = null
            try { old?.dismiss() } finally {
                choices?.close(); choices = null; rows = emptyList()
            }
        }

        override fun close() {
            activity = null
            browserCallback = null
            preparedCallback = null
            closedCallback = null
            dismiss()
        }
    }

    companion object {
        /** Construction is disk-free. All methods are invoked on the owned serial worker. */
        internal fun durableJournals(context: Context): Journals {
            val app = context.applicationContext
            return object : Journals {
                override fun history() = CloudflareSetupJournalStore.history(app)
                override fun open(resume: CloudflareSetupJournalSnapshot?): CloudflareSetupJournalStore {
                    if (resume == null) {
                        CloudflareSetupJournalStore.pruneResolvedHistory(app)
                        return CloudflareSetupJournalStore.open(app, UUID.randomUUID())
                    }
                    // Explicit selection owns a fresh handle, never revives a retired live owner.
                    val reopened = CloudflareSetupJournalStore.open(app, resume.owner)
                    try {
                        if (!resume.pending || resume.prepared == null || reopened.snapshot() != resume)
                            throw CloudflareFailure(CloudflareFailure.Kind.LOCAL_PERSISTENCE)
                        return reopened
                    } catch (failure: Exception) { reopened.close(); throw failure }
                }
            }
        }
    }
}
