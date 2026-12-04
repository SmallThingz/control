package dev.aicore.app.phone

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.aicore.app.phone.TunnelIncidentLog.NamedLogin
import dev.aicore.app.phone.TunnelIncidentLog.NamedLogin.CertificateResult
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** An attended account login, independent of Activity foreground/pause and listener ownership.
 * Keep this owner across the external browser visit. Explicit wizard cancellation/disposal
 * calls cancel(); an Activity pause alone does not. No persistent callback/session restoration:
 * process death requires another login, never trust a leftover certificate or saved browser URL.
 *
 * Callbacks are delivered on main. Ready exposes no credential; the current wizard calls
 * takeSession() once and owns close() plus cancellation of its subsequent HTTP request scopes.
 */
internal class CloudflareAccountLogin private constructor(
    private val launch: (Long, (Long, CloudflareLoginProcess.Event) -> Unit) -> CloudflareLoginProcess.Child,
    private val post: (() -> Unit) -> Unit,
    private val record: (NamedLogin) -> Unit,
) {
    constructor(context: Context) : this(
        launch = { ticket, callback -> CloudflareLoginProcess.launch(context.applicationContext, ticket, callback) },
        post = { work -> check(Handler(Looper.getMainLooper()).post(work)) },
        record = { event -> TunnelIncidentLog.namedLogin(context.applicationContext, event) },
    )

    enum class Failure { BUSY, CANCELLED, CLIENT_UNAVAILABLE, PROCESS_FAILED, INVALID_CERTIFICATE, UNSUPPORTED_REGION }
    sealed class Event {
        abstract val attempt: Attempt
        class OpenBrowser(override val attempt: Attempt, val url: String) : Event()
        class Ready(override val attempt: Attempt) : Event()
        class Failed(override val attempt: Attempt, val reason: Failure,
            val processFailure: CloudflareLoginProcess.Failure? = null) : Event()
        class Cleaning(override val attempt: Attempt) : Event()
        // No data-class rendering of browser transfer capabilities or private credential state.
    }

    private val published = AtomicReference<Attempt?>()

    /** Main-safe: hashing, private directory creation and process launch happen on worker.
     * A replacement is not admitted while the prior child/streams/private files need cleanup.
     */
    fun begin(ticket: Long, onEvent: (Long, Event) -> Unit): Attempt {
        val attempt = Attempt(ticket, onEvent)
        if (!active.compareAndSet(null, attempt)) {
            attempt.fail(Failure.BUSY)
            attempt.finish()
        } else {
            // A new admitted login supersedes an unclaimed result/queued Ready from
            // this owner. A previously taken session belongs to its caller instead.
            published.getAndSet(null)?.cancel()
            try { worker.execute { start(attempt) } }
            catch (_: Exception) {
                active.compareAndSet(attempt, null)
                attempt.fail(Failure.CLIENT_UNAVAILABLE)
                attempt.finish()
            }
        }
        return attempt
    }

    inner class Attempt internal constructor(val ticket: Long, private val onEvent: (Long, Event) -> Unit) {
        private val lock = Any()
        private val cancelled = AtomicBoolean()
        @Volatile internal var child: CloudflareLoginProcess.Child? = null
        @Volatile internal var exitCode: Int? = null
        @Volatile internal var cleanupStarted = false
        internal var parsed = false
        internal var childReported = false
        internal var cleaningNotified = false
        internal var cleanupWake = 0L
        private var failure: Failure? = null
        private var processFailure: CloudflareLoginProcess.Failure? = null
        private var completed = false
        private var deliveredTerminal = false
        private var session: CloudflareCertificateSession? = null

        val isCancelled: Boolean get() = cancelled.get()
        fun cancel() {
            cancelled.set(true)
            synchronized(lock) {
                failure = Failure.CANCELLED
                session?.close(); session = null
            }
            child?.cancel()
            if (active.get() === this) worker.execute { cleanup(this) }
        }

        /** Only the still-current wizard should call this after its Ready callback. */
        fun takeSession(): CloudflareCertificateSession? = synchronized(lock) {
            if (!completed || cancelled.get() || failure != null) return@synchronized null
            session.also { session = null }
        }

        internal fun fail(reason: Failure, processReason: CloudflareLoginProcess.Failure? = null) = synchronized(lock) {
            if (failure == null) { failure = reason; processFailure = processReason }
        }
        internal fun failed(): Boolean = synchronized(lock) { failure != null || cancelled.get() }
        internal fun canOpenBrowser(): Boolean = synchronized(lock) {
            failure == null && !cancelled.get() && !completed && exitCode == null && !cleanupStarted &&
                active.get() === this && child?.isAlive == true
        }
        internal fun accept(value: CloudflareCertificateSession): Boolean = synchronized(lock) {
            if (failed()) {
                value.close()
                return@synchronized false
            }
            session = value
            true
        }
        internal fun emit(event: Event) {
            try {
                post {
                    val admitted = when (event) {
                        is Event.OpenBrowser -> canOpenBrowser()
                        is Event.Cleaning -> synchronized(lock) { !completed }
                        else -> true
                    }
                    // Child callbacks hold their own event lock. Never invoke UI or
                    // child.cancel while holding ours: UI may cancel during Failed.
                    if (admitted) try { onEvent(ticket, event) } catch (_: Exception) { cancel() }
                }
            } catch (_: Exception) { cancel() }
        }
        internal fun finish() {
            synchronized(lock) { completed = true }
            try {
                post {
                    val event = synchronized(lock) {
                        if (deliveredTerminal) return@post
                        deliveredTerminal = true
                        val reason = failure
                        if (reason != null) Event.Failed(this, reason, processFailure)
                            else Event.Ready(this)
                    }
                    try { onEvent(ticket, event) }
                    catch (_: Exception) { synchronized(lock) { session?.close(); session = null } }
                }
            } catch (_: Exception) { synchronized(lock) { session?.close(); session = null } }
        }
    }

    private fun start(attempt: Attempt) {
        if (active.get() !== attempt) return
        if (attempt.failed()) { cleanup(attempt); return }
        try {
            attempt.child = launch(attempt.ticket) { ticket, event ->
                // Failed may precede launch return; mark the captured owner immediately.
                if (event is CloudflareLoginProcess.Event.Failed) {
                    attempt.fail(Failure.PROCESS_FAILED, event.reason)
                    // This callback runs before the child is killed on the failure path.
                    runCatching { record(NamedLogin.ProcessFailure(event.reason)) }
                }
                worker.execute {
                    if (active.get() !== attempt || ticket != attempt.ticket || attempt.child !== event.child) return@execute
                    when (event) {
                        is CloudflareLoginProcess.Event.OpenBrowser ->
                            if (!attempt.failed()) attempt.emit(Event.OpenBrowser(attempt, event.url))
                        is CloudflareLoginProcess.Event.Failed -> cleanup(attempt)
                        is CloudflareLoginProcess.Event.Exited -> {
                            attempt.exitCode = event.exitCode
                            if (event.exitCode != 0) attempt.fail(Failure.PROCESS_FAILED)
                            cleanup(attempt)
                        }
                    }
                }
            }
            if (attempt.failed()) cleanup(attempt)
        } catch (_: Throwable) {
            // Process contract retains/returns every spawned child, including monitor failure.
            attempt.fail(Failure.CLIENT_UNAVAILABLE)
            cleanup(attempt)
        }
    }

    private fun cleanup(attempt: Attempt) {
        if (active.get() !== attempt) return
        val child = attempt.child
        val drainNonzeroExit = attempt.exitCode?.let { it != 0 } == true && !attempt.isCancelled
        if (attempt.failed() && !drainNonzeroExit) child?.cancel()
        if (child != null && attempt.exitCode == null && !attempt.failed()) return
        attempt.cleanupStarted = true
        if (child != null && !child.reap(2000, drainNonzeroExit)) { retryCleanup(attempt); return }
        if (child != null && !attempt.childReported) {
            attempt.childReported = true
            child.reapedExitCode()?.let { code ->
                val terminal = if (drainNonzeroExit && !attempt.isCancelled) child.reapedTerminalError() else null
                runCatching { record(NamedLogin.ChildExit(code, terminal)) }
            }
        }
        if (child != null && !attempt.parsed && !attempt.failed()) {
            attempt.parsed = true
            val result = try {
                val bytes = child.readCertificate()
                try {
                    if (attempt.accept(CloudflareCertificateSession.parse(bytes))) CertificateResult.ACCEPTED_IN_MEMORY
                    else CertificateResult.CANCELLED
                }
                finally { bytes.fill(0) }
            } catch (failure: CloudflareLoginProcess.CertificateReadException) {
                attempt.fail(Failure.INVALID_CERTIFICATE)
                failure.result
            } catch (failure: CloudflareFailure) {
                if (failure.kind == CloudflareFailure.Kind.UNSUPPORTED_REGION) {
                    attempt.fail(Failure.UNSUPPORTED_REGION)
                    CertificateResult.UNSUPPORTED_REGION
                } else {
                    attempt.fail(Failure.INVALID_CERTIFICATE)
                    CertificateResult.INVALID
                }
            } catch (_: Exception) {
                attempt.fail(Failure.INVALID_CERTIFICATE)
                CertificateResult.INVALID
            }
            runCatching { record(NamedLogin.Certificate(result)) }
        }
        // No Ready or replacement admission until ALL owned resources are gone.
        if (child != null && !child.cleanup()) { retryCleanup(attempt); return }
        attempt.child = null
        attempt.cleanupWake++
        published.set(attempt)
        active.compareAndSet(attempt, null)
        attempt.finish()
    }

    private fun retryCleanup(attempt: Attempt) {
        if (!attempt.cleaningNotified) {
            attempt.cleaningNotified = true
            attempt.emit(Event.Cleaning(attempt))
        }
        val wake = ++attempt.cleanupWake
        worker.schedule({
            if (active.get() === attempt && attempt.cleanupWake == wake) cleanup(attempt)
        }, 2, TimeUnit.SECONDS)
    }

    companion object {
        // A reopened wizard has a new facade while its predecessor may still be reaping.
        // Admission and the cleanup worker share that process lifetime. Ready stays facade-local.
        private val active = AtomicReference<Attempt?>()
        private val worker = PhoneTunnelScheduler(stopped = { active.get() == null })

        /** Actual facade, real Child receipts, queued delivery; no duplicated lifecycle model. */
        internal fun controlled(
            launch: (Long, (Long, CloudflareLoginProcess.Event) -> Unit) -> CloudflareLoginProcess.Child,
            post: (() -> Unit) -> Unit,
            record: (NamedLogin) -> Unit = {},
        ) = CloudflareAccountLogin(launch, post, record)
    }
}
