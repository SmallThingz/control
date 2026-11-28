package dev.aicore.app.phone

import android.app.Application
import android.database.Cursor
import android.database.MatrixCursor
import android.os.Binder
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Real manifest-registered provider. Its documents and control calls belong only
 * to this disposable app UID. Control messages use ordinary ContentResolver.call;
 * no production owner fields, fake resolver, files-as-messages or permission grants.
 */
class CancellationDocumentsProvider : DocumentsProvider() {
    private val lock = Any()
    @Volatile private var session: Session? = null

    override fun onCreate(): Boolean {
        check(requireNotNull(context).packageName == PACKAGE)
        check(Process.myUid() >= 10_000)
        check(Application.getProcessName() == "$PACKAGE:documents")
        return true
    }

    private fun sameUid() { check(Binder.getCallingUid() == Process.myUid()) { "Fixture permits its own app UID only" } }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        sameUid()
        // DocumentsProvider requires delegation before implementing non-platform methods.
        super.call(method, arg, extras)?.let { return it }
        check(method in setOf("fixture.begin", "fixture.status", "fixture.release", "fixture.cleanup"))
        check(arg != null && arg.matches(Regex("[0-9a-f]{32}")))
        synchronized(lock) {
            if (method == "fixture.begin") {
                check(session == null) { "Provider already has a session" }
                val dir = File(requireNotNull(context).cacheDir, "documents-$arg")
                check(!dir.exists() && dir.mkdir())
                try {
                    File(dir, "a.bin").writeBytes(byteArrayOf())
                    File(dir, "b.bin").writeBytes(byteArrayOf(42))
                    session = Session(arg, dir)
                } catch (failure: Throwable) {
                    File(dir, "a.bin").delete(); File(dir, "b.bin").delete(); dir.delete()
                    throw failure
                }
            }
            val state = requireNotNull(session)
            check(state.token == arg)
            if (method == "fixture.release") { state.fallback.set(true); state.gate.countDown() }
            val result = snapshot(state)
            if (method == "fixture.cleanup") {
                check(state.active.get() == 0 && (!state.entered.get() || state.exited.get()))
                check(File(state.dir, "a.bin").delete())
                check(File(state.dir, "b.bin").delete())
                check(state.dir.delete())
                session = null
                result.putBoolean("cleaned", true)
            }
            return result
        }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        sameUid()
        check(mode == "r" && documentId in setOf("a", "b"))
        val state = requireNotNull(session)
        state.active.incrementAndGet()
        try {
            if (documentId == "a") {
                check(!state.entered.get()) { "A may open once" }
                state.signalProvided.set(signal != null)
                signal?.setOnCancelListener { state.callbacks.incrementAndGet(); state.gate.countDown() }
                state.entered.set(true)
                try {
                    if (!state.gate.await(30, TimeUnit.SECONDS)) {
                        state.timeout.set(true)
                        throw FileNotFoundException("Fixture fallback deadline; never a passing cancellation")
                    }
                    signal?.throwIfCanceled()
                    check(state.fallback.get()) { "A can return only after explicit fallback release" }
                    state.aAllocated.incrementAndGet()
                    return ParcelFileDescriptor.open(File(state.dir, "a.bin"), ParcelFileDescriptor.MODE_READ_ONLY)
                } finally { state.exited.set(true) }
            }
            signal?.throwIfCanceled()
            check(state.bAllocated.incrementAndGet() == 1)
            return ParcelFileDescriptor.open(File(state.dir, "b.bin"), ParcelFileDescriptor.MODE_READ_ONLY)
        } finally { state.active.decrementAndGet() }
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        sameUid()
        return MatrixCursor(projection ?: arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS))
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        sameUid(); check(documentId in setOf("a", "b"))
        val columns = projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_FLAGS)
        return MatrixCursor(columns).apply {
            addRow(columns.map<String, Any?> { column -> when (column) {
                Document.COLUMN_DOCUMENT_ID -> documentId
                Document.COLUMN_DISPLAY_NAME -> "$documentId.bin"
                Document.COLUMN_MIME_TYPE -> "application/octet-stream"
                Document.COLUMN_SIZE -> if (documentId == "a") 0L else 1L
                Document.COLUMN_FLAGS -> 0
                else -> null
            } }.toTypedArray())
        }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        sameUid()
        return MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID))
    }

    private fun snapshot(state: Session) = Bundle().apply {
        putInt("uid", Process.myUid()); putInt("pid", Process.myPid())
        putString("process", Application.getProcessName()); putString("token", state.token)
        putBoolean("entered", state.entered.get()); putBoolean("exited", state.exited.get())
        putBoolean("signalProvided", state.signalProvided.get())
        putInt("callbacks", state.callbacks.get()); putBoolean("fallback", state.fallback.get())
        putBoolean("timeout", state.timeout.get()); putInt("active", state.active.get())
        putInt("aAllocated", state.aAllocated.get()); putInt("bAllocated", state.bAllocated.get())
    }

    private class Session(val token: String, val dir: File) {
        val gate = CountDownLatch(1)
        val entered = AtomicBoolean(); val exited = AtomicBoolean(); val signalProvided = AtomicBoolean()
        val fallback = AtomicBoolean(); val timeout = AtomicBoolean()
        val callbacks = AtomicInteger(); val active = AtomicInteger()
        val aAllocated = AtomicInteger(); val bAllocated = AtomicInteger()
    }

    companion object {
        const val PACKAGE = "app.smallthingz.control.fixture.docopen8274"
        const val AUTHORITY = "$PACKAGE.documents"
    }
}
