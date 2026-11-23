package dev.aicore.app.phone.browser.cdp

import java.io.InputStream
import java.io.OutputStream

/** Poll only between bounded chunks, never one PackageManager/admission check per response byte. */
internal class CdpPipeInput(
    private val input: InputStream,
    private val checkActive: () -> Unit,
    private val childAlive: () -> Boolean,
    private val pause: () -> Unit = { Thread.sleep(5) },
) : InputStream() {
    private val buffer = ByteArray(4096)
    private var position = 0
    private var size = 0
    override fun read(): Int {
        if (position < size) return buffer[position++].toInt() and 255
        while (true) {
            checkActive()
            val available = input.available()
            if (available > 0) {
                size = input.read(buffer, 0, minOf(available, buffer.size))
                position = 0
                if (size < 0) return -1
                if (size > 0) return buffer[position++].toInt() and 255
            }
            if (!childAlive()) return -1
            pause()
        }
    }
}

/** Destroy before stream close: a writer can hold the output-stream monitor on a full pipe. */
internal fun closeOwnedCdpChild(child: Process) {
    if (child.isAlive) runCatching { child.destroyForcibly() }
    runCatching { child.outputStream.close() }
    runCatching { child.inputStream.close() }
    runCatching { child.errorStream.close() }
}


/** Short lock contains only state/marker updates, never admission IPC or pipe I/O. */
internal class CdpWriteGate {
    private var cancelled = false
    @Synchronized fun begin(onDispatch: () -> Unit) {
        check(!cancelled) { "CDP write cancelled" }
        onDispatch()
    }
    @Synchronized fun cancel() { cancelled = true }
}

/** Admission and the dispatch marker belong to the actual writer, after any scheduling delay. */
internal fun writeCdpPipeRequest(
    output: OutputStream, bytes: ByteArray, admitted: () -> Boolean,
    gate: CdpWriteGate = CdpWriteGate(), onDispatch: () -> Unit = {},
) {
    check(admitted()) { "CDP route no longer admitted" }
    gate.begin(onDispatch)
    output.write(bytes)
    output.flush()
}
