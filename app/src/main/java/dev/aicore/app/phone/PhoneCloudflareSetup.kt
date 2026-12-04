package dev.aicore.app.phone

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import dev.aicore.app.R
import dev.aicore.app.phone.TunnelIncidentLog.NamedLogin
import dev.aicore.app.phone.TunnelIncidentLog.NamedLogin.ManagementOperation
import dev.aicore.app.phone.TunnelIncidentLog.NamedLogin.ManagementResult
import java.util.UUID
import java.util.concurrent.ExecutorService
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.NativeDialogEdge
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
    private val record: (NamedLogin) -> Unit = {},
    private val post: (() -> Unit) -> Unit,
) : AutoCloseable {
    constructor(context: Context, loopbackOrigin: String) : this(
        CloudflareAccountLogin(context.applicationContext), loopbackOrigin, durableJournals(context),
        CloudflareManagementHttp(), newIdleSerialWorker(),
        record = { event -> TunnelIncidentLog.namedLogin(context.applicationContext, event) },
        post = { work -> check(Handler(Looper.getMainLooper()).post(work)) },
    )

    internal enum class Phase { INTRO, LOGIN, CLEANING, LOADING, CHOOSING, PAGE_LOADING, INSPECTING, REVIEW, PREPARING, FAILED, READY, CLOSED }
    internal var phase = Phase.INTRO
        private set
    private var generation = 0L
    private var attempt: CloudflareAccountLogin.Attempt? = null
    private var session: CloudflareCertificateSession? = null
    private var api: CloudflareManagementClient? = null
    private var calls: CloudflareRequestScope? = null
    // Keep the current request in memory across the external browser visit.
    private enum class BrowserLaunch { AUTOMATIC, DISPATCHED, CAN_REOPEN }
    private var browserLaunch = BrowserLaunch.AUTOMATIC
    private var browserRequest: CloudflareAccountLogin.Event.OpenBrowser? = null
    private var catalogue: Catalogue? = null
    private sealed class Selection {
        object Create : Selection()
        data class Existing(val accountId: String, val zoneId: String, val tunnel: CloudflareTunnel) : Selection()
    }
    private data class Reviewed(val selected: Selection, val inspected: CloudflareInspectedChoice? = null,
        val resume: CloudflareSetupJournalSnapshot? = null)
    private var selected: Selection? = null
    private var reviewed: Reviewed? = null
    private var readGeneration = 0L
    private var catalogueGeneration = 0L
    private val pageIds = linkedMapOf<Int, Set<String>>()
    internal var page: CloudflareTunnelPage? = null
        private set
    private var requestedPage = 1
    internal var browsingError: Int? = null
        private set
    internal val reviewedTunnelId: String? get() = reviewed?.inspected?.choice?.tunnel?.id
    private var prepared: CloudflarePreparedNamedSetup? = null
    @Volatile private var journal: CloudflareSetupJournal? = null
    private var failureMessage = R.string.rc_cloudflare_setup_failed
    internal var remoteEffectsPossible = false
        private set
    private var host: Host? = null

    private data class Catalogue(val selection: CloudflareAccountSelection, val proposed: CloudflareNewConnection)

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
        if (browserLaunch == BrowserLaunch.DISPATCHED) browserLaunch = BrowserLaunch.CAN_REOPEN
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
                    browserRequest = event
                    refresh()
                }
                is CloudflareAccountLogin.Event.Cleaning -> {
                    browserRequest = null
                    phase = Phase.CLEANING
                    refresh()
                }
                is CloudflareAccountLogin.Event.Failed -> fail(
                    if (event.processFailure == CloudflareLoginProcess.Failure.TIMEOUT)
                        R.string.rc_cloudflare_sign_in_timeout else R.string.rc_cloudflare_login_failed
                )
                is CloudflareAccountLogin.Event.Ready -> {
                    browserRequest = null
                    val credential = event.attempt.takeSession()
                    if (credential == null) fail(R.string.rc_cloudflare_login_failed)
                    else {
                        session = credential
                        val client = CloudflareManagementClient(credential, http)
                        api = client
                        phase = Phase.LOADING
                        refresh()
                        if (phase != Phase.LOADING || generation != ticket) return@begin
                        dispatch(ticket, { scope ->
                            val selection = observeManagement(ManagementOperation.ZONE_DETAILS) {
                                client.certificateSelection(scope)
                            }
                            Catalogue(selection, client.suggestNewConnection(selection))
                        }) { value ->
                            catalogue = value
                            selected = null
                            phase = Phase.CHOOSING
                            loadPage(1, initialLogin = true, onFailure = ::readFailed)
                        }
                    }
                }
            }
        }
    }

    internal fun select(index: Int) {
        // Index is only a synchronous adapter for existing host controls, never async identity.
        if (index == 0) selectCreate()
        else page?.items?.filter { it.remote }?.getOrNull(index - 1)?.let { selectTunnel(it.id) }
    }

    private fun canChoose() = phase in setOf(Phase.CHOOSING, Phase.PAGE_LOADING, Phase.INSPECTING)

    private fun retireRead() {
        readGeneration++
        calls?.cancel(); calls = null
        reviewed = null
    }

    internal fun selectCreate() {
        if (canChoose()) choose(Selection.Create)
    }

    internal fun selectTunnel(id: String) {
        val value = catalogue ?: return
        if (!canChoose()) return
        val tunnel = page?.items?.singleOrNull { it.id == id && it.remote } ?: return
        choose(Selection.Existing(value.selection.account.id, value.selection.zone.id, tunnel))
    }

    private fun choose(choice: Selection) {
        // Only checked state changes in an idle, error-free chooser. Retain its scroll/focus.
        // Busy/error presentations also need their status and navigation controls rebuilt.
        val retainPresentation = phase == Phase.CHOOSING && browsingError == null
        retireRead()
        selected = choice
        browsingError = null
        phase = Phase.CHOOSING
        if (retainPresentation) {
            try { host?.selectionChanged() } catch (_: RuntimeException) { close() }
        } else refresh()
    }

    internal fun browse() {
        if (!canChoose()) return
        retireRead()
        catalogueGeneration++
        // Reload starts a fresh catalogue. Only its admitted failure can restore the old one.
        val previousPage = page
        val previousIds = pageIds.toMap()
        pageIds.clear()
        page = null
        requestedPage = 1
        loadPage(1) { failure ->
            if (previousPage != null && failure is CloudflareFailure &&
                (failure.kind == CloudflareFailure.Kind.TRANSPORT ||
                    (failure.kind == CloudflareFailure.Kind.HTTP && (failure.status ?: 0) in 500..599))) {
                page = previousPage
                pageIds.putAll(previousIds)
                requestedPage = previousPage.number
            }
            readFailed(failure)
        }
    }

    internal fun loadPage(number: Int) = loadPage(number, onFailure = ::readFailed)

    private fun loadPage(number: Int, initialLogin: Boolean = false, onFailure: (Throwable) -> Unit) {
        val value = catalogue ?: return
        val client = api ?: return
        if (!canChoose() || number !in 1..100) return
        if (number != requestedPage && number != page?.next && number != page?.number?.minus(1)) return
        retireRead()
        selected = null
        requestedPage = number
        browsingError = null
        phase = Phase.PAGE_LOADING
        val read = readGeneration
        val epoch = catalogueGeneration
        val ticket = generation
        // Reject overlaps with other accepted pages, but allow an explicit refetch of this page.
        val otherIds = pageIds.filterKeys { it != number }.values.flatten().toSet()
        fun current() = generation == ticket && readGeneration == read && catalogueGeneration == epoch &&
            catalogue === value && requestedPage == number && phase == Phase.PAGE_LOADING
        refresh()
        if (!current()) return
        dispatch(ticket, { scope ->
            fun readPage() = client.tunnelsPage(value.selection.account, number, scope)
            val result = if (initialLogin) observeManagement(ManagementOperation.TUNNEL_LIST, ::readPage) else readPage()
            if (result.items.any { it.id in otherIds }) throw CloudflareFailure(CloudflareFailure.Kind.INVALID_RESPONSE)
            scope.check()
            result
        }, admitted = ::current, onFailure = onFailure) { result ->
            pageIds[number] = result.items.map { it.id }.toSet()
            page = result
            phase = Phase.CHOOSING
            refresh()
        }
    }

    internal fun review() {
        val value = catalogue ?: return
        val client = api ?: return
        val choice = selected ?: return
        if (phase != Phase.CHOOSING) return
        retireRead()
        if (choice == Selection.Create) {
            reviewed = Reviewed(choice)
            phase = Phase.REVIEW
            refresh()
            return
        }
        choice as Selection.Existing
        phase = Phase.INSPECTING
        val read = readGeneration
        val ticket = generation
        fun current() = generation == ticket && readGeneration == read && catalogue === value &&
            selected == choice && phase == Phase.INSPECTING
        refresh()
        if (!current()) return
        var inspection: CloudflareInspection? = null
        fun publishInspection() {
            inspection?.let { runCatching { record(NamedLogin.Inspection(it)) } }
        }
        dispatch(ticket, { scope ->
            val checked = client.inspectExisting(value.selection, choice.tunnel, loopbackOrigin, scope) {
                inspection = it
            } ?: throw CloudflareFailure(CloudflareFailure.Kind.INCOMPATIBLE)
            val resume = matchingPrepared(checked, scope)
            scope.check()
            Reviewed(choice, checked, resume)
        }, admitted = ::current, onFailure = { failure ->
            publishInspection()
            readFailed(failure)
        }) { result ->
            publishInspection()
            reviewed = result
            phase = Phase.REVIEW
            refresh()
        }
    }

    internal fun back() {
        if (phase != Phase.REVIEW && phase != Phase.PAGE_LOADING && phase != Phase.INSPECTING) return
        retireRead()
        selected = null
        phase = Phase.CHOOSING
        refresh()
    }

    /** Only the explicit review confirmation reaches remote mutation/adoption or the journal. */
    internal fun confirm() {
        if (phase != Phase.REVIEW) return
        val value = catalogue ?: return
        val review = reviewed ?: return
        if (selected != review.selected) return
        val client = api ?: return
        val resume = review.resume
        val ticket = generation
        phase = Phase.PREPARING
        remoteEffectsPossible = review.selected == Selection.Create
        refresh()
        if (phase != Phase.PREPARING || generation != ticket) return
        dispatch(ticket, { scope ->
            scope.check()
            if (resume != null && journals.history().none { it == resume && it.pending })
                throw CloudflareFailure(CloudflareFailure.Kind.LOCAL_PERSISTENCE)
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
            } else if (review.selected == Selection.Create) setup.create(value.selection.account, value.selection.zone,
                value.proposed.hostname, value.proposed.tunnelName, ownedJournal, scope)
            else setup.adopt(checkNotNull(review.inspected), ownedJournal, scope)
        }) { result ->
            when (result) {
                is CloudflareNamedSetupResult.Ready -> {
                    prepared = result.value
                    phase = Phase.READY
                    releaseSession()
                    refresh()
                }
                is CloudflareNamedSetupResult.Failed -> {
                    remoteEffectsPossible = review.selected == Selection.Create && (result.retainedResources.isNotEmpty() ||
                        result.uncertainStep != null || result.failure.outcomeUnknown)
                    fail(messageFor(result.failure))
                }
            }
        }
    }

    private fun matchingPrepared(checked: CloudflareInspectedChoice,
        scope: CloudflareRequestScope): CloudflareSetupJournalSnapshot? {
        scope.check()
        val match = journals.history().firstOrNull {
            val binding = it.prepared
            it.pending && binding != null && binding.accountId == checked.selection.account.id &&
                binding.zoneId == checked.selection.zone.id && binding.tunnelId == checked.choice.tunnel.id &&
                binding.publicOrigin == checked.choice.publicOrigin && binding.dnsRecordId == checked.dnsRecordId &&
                binding.configurationFingerprint == checked.configurationFingerprint
        }
        scope.check()
        return match
    }

    private fun readFailed(failure: Throwable) {
        if (failure is CloudflareFailure && failure.kind == CloudflareFailure.Kind.LOGIN_REQUIRED) {
            fail(R.string.rc_cloudflare_login_failed)
            return
        }
        reviewed = null
        browsingError = if (failure is CloudflareFailure && failure.kind == CloudflareFailure.Kind.INCOMPATIBLE)
            R.string.rc_cloudflare_connection_incompatible
        else if (failure is CloudflareFailure) messageFor(failure) else R.string.rc_cloudflare_setup_failed
        phase = Phase.CHOOSING
        refresh()
    }

    private fun <T> dispatch(ticket: Long, operation: (CloudflareRequestScope) -> T,
        admitted: () -> Boolean = { true }, onFailure: (Throwable) -> Unit = {
            fail(if (it is CloudflareFailure) messageFor(it) else R.string.rc_cloudflare_setup_failed)
        }, complete: (T) -> Unit) {
        val scope = CloudflareRequestScope()
        calls?.cancel()
        calls = scope
        try {
            worker.execute {
                val result = runCatching { scope.check(); operation(scope) }
                post {
                    if (generation != ticket || phase == Phase.CLOSED || calls !== scope || scope.cancelled || !admitted()) return@post
                    calls = null
                    result.fold(complete, onFailure)
                }
            }
        } catch (failure: RuntimeException) {
            if (calls === scope) calls = null
            scope.cancel()
            if (generation == ticket && phase != Phase.CLOSED && admitted()) onFailure(failure)
        }
    }

    private fun <T> observeManagement(operation: ManagementOperation, read: () -> T): T {
        val result = runCatching(read)
        val event = when (val error = result.exceptionOrNull()) {
            null -> NamedLogin.Management(operation, ManagementResult.OK)
            is CloudflareFailure -> NamedLogin.Management(operation, ManagementResult.FAILED, error.kind, error.status)
            else -> NamedLogin.Management(operation, ManagementResult.UNEXPECTED)
        }
        runCatching { record(event) }
        return result.getOrThrow()
    }

    private fun messageFor(failure: CloudflareFailure): Int = when (failure.kind) {
        CloudflareFailure.Kind.LOGIN_REQUIRED -> R.string.rc_cloudflare_login_failed
        CloudflareFailure.Kind.CAPABILITY_UNAVAILABLE, CloudflareFailure.Kind.PERMISSION -> R.string.rc_cloudflare_capability_denied
        else -> R.string.rc_cloudflare_setup_failed
    }

    private fun fail(message: Int) {
        if (phase == Phase.CLOSED) return
        // Confirmation must open its journal before it can start a remote operation.
        if (journal == null) remoteEffectsPossible = false
        generation++
        browserRequest = null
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
        val request = browserRequest
        if (request != null && phase == Phase.LOGIN && browserLaunch == BrowserLaunch.AUTOMATIC)
            launchBrowser(current, request)
        val ready = prepared
        if (ready != null && phase == Phase.READY && host === current) {
            prepared = null // One delivery, including callbacks which detach/reenter.
            val accepted = runCatching { current.prepared(ready, checkNotNull(journal)) }.getOrDefault(false)
            if (phase == Phase.CLOSED) return
            if (accepted) close() else fail(R.string.rc_cloudflare_setup_interrupted)
        }
    }

    private fun launchBrowser(current: Host, request: CloudflareAccountLogin.Event.OpenBrowser) {
        if (!request.attempt.canOpenBrowser()) return
        val previous = browserLaunch
        browserLaunch = BrowserLaunch.DISPATCHED
        val opened = runCatching { current.openBrowser(request.url) }.getOrDefault(false)
        if (!opened && phase == Phase.LOGIN && browserRequest === request) {
            if (host !== current) browserLaunch = previous
            else fail(R.string.rc_cloudflare_login_open_failed)
        }
    }

    private fun reopenBrowser() {
        val current = host ?: return
        val request = browserRequest ?: return
        if (phase != Phase.LOGIN || browserLaunch != BrowserLaunch.CAN_REOPEN) return
        launchBrowser(current, request)
        if (host === current && phase == Phase.LOGIN) refresh()
    }

    override fun close() {
        if (phase == Phase.CLOSED) return
        generation++ // Retire publication before cancelling owned work.
        phase = Phase.CLOSED
        browserRequest = null
        prepared = null
        catalogue = null
        reviewed = null
        selected = null
        page = null
        pageIds.clear()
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
            fun admitted() = live() && presentation == version && phase == shownPhase
            fun action(label: Int, available: Boolean = true, invoke: () -> Unit) {
                val button = style.button(owner.getString(label)) { if (admitted()) invoke() }
                style.bindButton(button, available)
                body.addView(button)
            }
            when (shownPhase) {
                Phase.INTRO -> { text(R.string.rc_cloudflare_sign_in_hint); enabled = true }
                Phase.LOGIN -> {
                    text(R.string.rc_cloudflare_signing_in)
                    enabled = browserLaunch == BrowserLaunch.CAN_REOPEN && browserRequest?.attempt?.canOpenBrowser() == true
                }
                Phase.CLEANING -> text(R.string.rc_cloudflare_setup_cleanup)
                Phase.LOADING -> text(R.string.rc_cloudflare_setup_preparing)
                Phase.CHOOSING, Phase.PAGE_LOADING, Phase.INSPECTING -> {
                    summary = R.string.rc_cloudflare_choose_connection
                    allow = R.string.rc_onboarding_continue
                    if (shownPhase != Phase.CHOOSING) deny = R.string.rc_browser_back
                    val value = catalogue ?: return
                    body.addView(style.text(owner.getString(R.string.rc_cloudflare_account_zone,
                        value.selection.account.name, value.selection.zone.name)))
                    val visiblePage = page
                    rows = listOf(NativeChoice("create", owner.getString(R.string.rc_cloudflare_create_connection) + "\n" + value.proposed.publicOrigin,
                        semantics = NativeChoiceSemantics.RADIO)) + visiblePage?.items.orEmpty().filter { it.remote }.map { item ->
                        // Metadata names/IDs identify candidates, not verified public origins.
                        NativeChoice(item.id, item.name + "\n" + item.id, semantics = NativeChoiceSemantics.RADIO)
                    }
                    choices = NativeSegmentedChoice(owner, style.settingsSelectionPalette,
                        style.appearance.settingsSelectors.segmented.choiceStyle, maxColumns = 1, fixedColumns = 1,
                        activateOnFocusNavigation = false).apply {
                        bind(rows, selectedKey())
                        onSelectionRequest = { id ->
                            if (!admitted() || !canChoose()) false
                            else { if (id == "create") selectCreate() else selectTunnel(id); true }
                        }
                        body.addView(this)
                    }
                    if (shownPhase == Phase.CHOOSING) action(R.string.rc_browser_reload) { browse() }
                    if (visiblePage != null) {
                        if (visiblePage.items.none { it.remote }) text(R.string.rc_cloudflare_page_empty)
                        if (!visiblePage.complete && visiblePage.next == null) text(R.string.rc_cloudflare_page_limit)
                        if (visiblePage.number > 1) action(R.string.rc_cloudflare_previous_page) { loadPage(visiblePage.number - 1) }
                        visiblePage.next?.let { next -> action(R.string.rc_cloudflare_next_page) { loadPage(next) } }
                    }
                    browsingError?.let(::text)
                    if (shownPhase != Phase.CHOOSING) text(R.string.rc_cloudflare_setup_preparing)
                    enabled = shownPhase == Phase.CHOOSING && selected != null
                }
                Phase.REVIEW -> {
                    val value = catalogue ?: return
                    val review = reviewed ?: return
                    val creating = review.selected == Selection.Create
                    val origin = if (creating) value.proposed.publicOrigin else checkNotNull(review.inspected).choice.publicOrigin
                    summary = R.string.rc_cloudflare_choose_connection
                    allow = if (creating) R.string.rc_cloudflare_create_connection else R.string.rc_cloudflare_use_connection
                    deny = R.string.rc_browser_back
                    body.addView(style.text(owner.getString(if (creating) R.string.rc_cloudflare_confirm_create else R.string.rc_cloudflare_confirm_use, origin)))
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
            dialog = NativePermissionDialog(owner, style.reverbTheme.controlTheme, null,
                owner.getString(R.string.app_name), owner.getString(summary),
                owner.getString(deny), owner.getString(allow), scopeBody = body,
                onDeny = { if (admitted()) {
                    if (phase == Phase.REVIEW || phase == Phase.PAGE_LOADING || phase == Phase.INSPECTING) back()
                    else this@PhoneCloudflareSetup.close()
                } },
                onAllow = {
                    if (admitted()) when (phase) {
                        Phase.INTRO -> beginLogin()
                        Phase.LOGIN -> reopenBrowser()
                        Phase.CHOOSING -> review()
                        Phase.REVIEW -> confirm()
                        Phase.FAILED -> this@PhoneCloudflareSetup.close()
                        else -> Unit
                    }
                }, onCancel = { if (admitted()) this@PhoneCloudflareSetup.close() }).also {
                it.setAllowEnabled(enabled)
                if (shownPhase == Phase.REVIEW) it.showAtEdge(NativeDialogEdge.BOTTOM) else it.show()
            }
        }

        override fun selectionChanged() {
            if (!live() || phase != Phase.CHOOSING) return
            choices?.bind(rows, selectedKey())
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

    private fun selectedKey() = when (val value = selected) {
        Selection.Create -> "create"
        is Selection.Existing -> value.tunnel.id
        null -> null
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
