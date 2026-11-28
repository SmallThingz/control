package dev.aicore.app.phone

import android.Manifest
import android.app.Application
import android.app.Instrumentation
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.Process
import android.provider.DocumentsContract
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Candidate-only derivative of the retained real-provider fixture.
 * Uses the actual candidate helper; metadata binds base plus both source SHAs.
 * Original 9155 causal negative and 8274 signal-null failure remain immutable.
 * No Activity, UiAutomation, adoption, or production-package interaction.
 */
class DocumentsOpenCancellationInstrumentation : Instrumentation() {
    private lateinit var selection: Bundle
    private var cleaned = false
    private var reaped = false
    private var providerPid = -1
    private val controlUri = Uri.parse("content://${CancellationDocumentsProvider.AUTHORITY}")

    override fun onCreate(arguments: Bundle?) {
        selection = Bundle(requireNotNull(arguments))
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val done = CountDownLatch(1)
        val watchdog = Thread({
            if (!done.await(90, TimeUnit.SECONDS)) {
                System.err.println("WATCHDOG_TIMEOUT no qualification")
                Runtime.getRuntime().halt(124)
            }
        }, "documents-fixture-watchdog").apply { isDaemon = true; start() }
        val result = Bundle()
        var passed = false
        try {
            verifyIdentity()
            exercise(selection.getString("case") == "candidate-open")
            passed = true
        } catch (failure: Throwable) {
            result.putString("failure_class", failure.javaClass.name)
            result.putString("failure_message", failure.message)
            result.putString("failure_trace", failure.stackTraceToString())
            result.putInt("suppressed_failures", failure.suppressed.size)
        } finally {
            done.countDown(); watchdog.join(1_000)
            check(!watchdog.isAlive) { "Fixture watchdog failed to retire" }
            result.putBoolean("passed", passed)
            result.putBoolean("provider_cleaned", cleaned)
            result.putBoolean("workers_reaped", reaped)
            result.putInt("client_uid", Process.myUid())
            result.putInt("client_pid", Process.myPid())
            result.putInt("provider_pid", providerPid)
            result.putString("scope", "REGISTERED_DOCUMENTS_OPEN_APP_UID; not production Activity/provider deadlines")
            finish(if (passed && cleaned && reaped) -1 else 0, result)
        }
    }

    private fun verifyIdentity() {
        check(selection.keySet() == setOf("case", "apk_sha256", "nonce"))
        val case = selection.getString("case")
        check(case == "candidate-open")
        val expected = requireNotNull(selection.getString("apk_sha256"))
        check(expected.matches(Regex("[0-9a-f]{64}")))
        check(requireNotNull(selection.getString("nonce")).matches(Regex("[0-9a-f]{32}")))
        check(Build.VERSION.SDK_INT == 36 && Process.is64Bit())
        val ctx = targetContext
        val pkg = CancellationDocumentsProvider.PACKAGE
        check(ctx.packageName == pkg && context.packageName == pkg)
        check(Application.getProcessName() == pkg)
        val app = ctx.packageManager.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
        check(app.uid == Process.myUid() && app.uid >= 10_000)
        check(app.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0)
        check(app.splitSourceDirs.isNullOrEmpty())
        val info = ctx.packageManager.getInstrumentationInfo(componentName, 0)
        check(info.packageName == pkg && info.targetPackage == pkg && info.name == javaClass.name)
        check(app.metaData.getString("fixture.arm") == case!!.substringBefore('-'))
        check(app.metaData.getString("fixture.base_source") == "8274a2feb2da7d95ded1ec6bebdc29eba5bb3047")
        check(app.metaData.getString("fixture.archive_sha256") == "40ebb7b1b26952b03f2e06a7d0c39b4f7c8c532855b42084e5351f917aff21f2")
        check(app.metaData.getString("fixture.exports_sha256") == "16e7f9a714570d5dcbbfaef998881400aa1d7ca163738f800792ef5ea3f738cf")
        val digest = MessageDigest.getInstance("SHA-256")
        File(app.sourceDir).inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        check(actual == expected) { "Installed APK hash differs from frozen artifact" }
        val provider = requireNotNull(ctx.packageManager.resolveContentProvider(CancellationDocumentsProvider.AUTHORITY, 0))
        check(provider.packageName == pkg && provider.applicationInfo.uid == app.uid)
        check(provider.name == CancellationDocumentsProvider::class.java.name && provider.processName == "$pkg:documents")
        check(provider.exported && provider.grantUriPermissions)
        check(provider.readPermission == Manifest.permission.MANAGE_DOCUMENTS && provider.writePermission == Manifest.permission.MANAGE_DOCUMENTS)
        event("IDENTITY case=$case apk=$actual SDK36 appUID=${app.uid} clientPID=${Process.myPid()} exact self-target/provider manifest")
    }

    private fun exercise(candidate: Boolean) {
        var began = false
        val transfer = newIdleSerialWorker(); val cancellation = newIdleSerialWorker(); val closing = newIdleSerialWorker()
        val signal = CancellationSignal()
        val owner = if (candidate) ControlImportRead(signal::cancel, cancellation, closing) else null
        val firstThread = AtomicReference<Thread>()
        val aClose = CloseEvidence(); val bClose = CloseEvidence()
        var first: Future<Int>? = null
        var next: Future<Pair<Int, Thread>>? = null
        var primary: Throwable? = null
        try {
            val initial = call("begin"); began = true
            providerPid = initial.getInt("pid")
            verifyProvider(initial)
            check(!initial.getBoolean("entered") && initial.getInt("active") == 0)
            first = transfer.submit<Int> {
                firstThread.set(Thread.currentThread())
                readControlImportFile(open = {
                    if (owner == null) aClose.wrap(requireNotNull(targetContext.contentResolver.openInputStream(document("a"))))
                    else owner.open {
                        aClose.wrap(openControlImportDocument(targetContext.contentResolver, document("a"), signal))
                    }
                }, discard = { _: Int -> error("No committed draft expected from opening A") }) { it.read() }
            }
            val opened = awaitState { it.getBoolean("entered") }
            check(!opened.getBoolean("exited") && opened.getInt("active") == 1)
            check(!opened.getBoolean("fallback") && !opened.getBoolean("timeout") && opened.getInt("callbacks") == 0)
            if (candidate) check(opened.getBoolean("signalProvided"))
            check(!first.isDone)
            event("OPEN_DOCUMENT_ENTERED providerPID=$providerPid appUID=${Process.myUid()} Ablocked=true")
            next = transfer.submit<Pair<Int, Thread>> {
                readControlImportFile(open = { bClose.wrap(requireNotNull(targetContext.contentResolver.openInputStream(document("b")))) },
                    discard = { _: Int -> error("B must complete normally") }) { it.read() } to Thread.currentThread()
            }
            check(!next.isDone)
            owner?.cancel()
            val b = try { next.get(5, TimeUnit.SECONDS) } catch (_: TimeoutException) { null }
            val observed = call("status"); verifyProvider(observed)
            check(!observed.getBoolean("fallback") && !observed.getBoolean("timeout")) { "Fallback/deadline cannot qualify cancellation" }
            event("BEFORE_RELEASE candidate=$candidate Bprogress=${b != null} callbacks=${observed.getInt("callbacks")} fallback=false timeout=false")
            check(b != null) { "REGISTERED_PROVIDER_FIFO: B must progress before explicit provider release" }
            check(b.first == 42 && b.second === firstThread.get())
            try { first.get(5, TimeUnit.SECONDS); error("A must terminate by provider-open cancellation") }
            catch (terminal: ExecutionException) {
                check(terminal.cause is OperationCanceledException || terminal.cause is IOException) { "Unexpected A failure: ${terminal.cause}" }
                event("A_CANCELLED ${terminal.cause!!.javaClass.name}")
            }
            check(observed.getInt("callbacks") == 1 && observed.getBoolean("exited") && observed.getInt("active") == 0)
            check(observed.getInt("aAllocated") == 0 && observed.getInt("bAllocated") == 1)
            check(aClose.count.get() == 0)
            bClose.requireSuccess()
            event("CANDIDATE_OPEN PASS sameFIFO=true callback=1 Aallocated=0 BcloseOnce=true BEFORE_FALLBACK")
        } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            var cleanup: Throwable? = null
            fun release(action: () -> Unit) {
                try { action() } catch (t: Throwable) { if (cleanup == null) cleanup = t else cleanup!!.addSuppressed(t) }
            }
            if (began) release { call("release") }
            if (!candidate && next != null) release {
                check(requireNotNull(first).get(5, TimeUnit.SECONDS) == -1)
                val b = next.get(5, TimeUnit.SECONDS)
                check(b.first == 42 && b.second === firstThread.get())
                aClose.requireSuccess(); bClose.requireSuccess()
                val state = call("status"); verifyProvider(state)
                check(state.getBoolean("fallback") && !state.getBoolean("timeout") && state.getInt("callbacks") == 0)
                check(state.getInt("aAllocated") == 1 && state.getInt("bAllocated") == 1)
                event("PARENT_AFTER_RELEASE A_EOF=true BsameFIFO=true callbacks=0 closeSuccess=true")
            }
            release { owner?.cancel() }
            release { stop(transfer, cancellation, closing); reaped = true; event("WORKERS_REAPED 3") }
            if (began) release { check(call("cleanup").getBoolean("cleaned")); cleaned = true; event("PROVIDER_OWN_FILES_REMOVED") }
            cleanup?.let { if (primary != null) primary.addSuppressed(it) else throw it }
        }
    }

    private fun document(id: String) = DocumentsContract.buildDocumentUri(CancellationDocumentsProvider.AUTHORITY, id)
    private fun call(method: String) = requireNotNull(targetContext.contentResolver.call(controlUri, "fixture.$method", selection.getString("nonce"), null))
    private fun verifyProvider(state: Bundle) {
        check(state.getInt("uid") == Process.myUid() && state.getInt("pid") != Process.myPid())
        check(state.getInt("pid") == providerPid)
        check(state.getString("process") == "${CancellationDocumentsProvider.PACKAGE}:documents")
        check(state.getString("token") == selection.getString("nonce"))
    }
    private fun awaitState(predicate: (Bundle) -> Boolean): Bundle {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val state = call("status"); verifyProvider(state)
            if (predicate(state)) return state
            Thread.sleep(10)
        }
        error("Provider did not acknowledge openDocument entry")
    }
    private fun event(text: String) { sendStatus(0, Bundle().apply { putString("stream", "$text\n") }) }
    private fun stop(vararg workers: ExecutorService) {
        workers.forEach { it.shutdownNow() }
        var stopped = true
        workers.forEach { if (!it.awaitTermination(5, TimeUnit.SECONDS)) stopped = false }
        check(stopped) { "Fixture worker failed to terminate" }
    }
    private class CloseEvidence {
        val count = AtomicInteger()
        private val finished = CountDownLatch(1)
        private val failure = AtomicReference<Throwable>()
        fun wrap(input: InputStream) = object : FilterInputStream(input) {
            override fun close() {
                count.incrementAndGet()
                try { super.close() } catch (t: Throwable) { failure.set(t); throw t }
                finally { finished.countDown() }
            }
        }
        fun requireSuccess() { check(finished.await(5, TimeUnit.SECONDS) && count.get() == 1 && failure.get() == null) }
    }
}
