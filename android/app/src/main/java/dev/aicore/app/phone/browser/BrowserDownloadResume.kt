package dev.aicore.app.phone.browser

import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import okhttp3.Response

// The resumable route is bounded separately from ordinary one-shot downloads.
// A future manager can explicitly offer a different storage policy.
internal const val BROWSER_PARTIAL_LIMIT = 8L * 1024 * 1024 * 1024
internal const val BROWSER_PARTIAL_CHECKPOINT = 4L * 1024 * 1024
internal const val BROWSER_PARTIAL_COUNT_LIMIT = 8
internal const val BROWSER_PARTIAL_TOTAL_LIMIT = 16L * 1024 * 1024 * 1024

internal fun browserDownloadFingerprint(uri: URI): String =
    MessageDigest.getInstance("SHA-256").digest(uri.toASCIIString().toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

private val fingerprintPattern = Regex("[0-9a-f]{64}")
private val rangePattern = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")

// Only bounded strong opaque-token ETags are admitted. Weak/absent or
// other legal-but-unusual ETags are restart-only. The conservative alphabet
// excludes raw URLs, cookie/header syntax and control characters from storage.
internal fun strongBrowserDownloadValidator(value: String?): String? =
    value?.takeIf { it.length in 2..512 && it.first() == '"' && it.last() == '"' &&
        it.substring(1, it.length - 1).all { ch -> ch in 'a'..'z' || ch in 'A'..'Z' ||
            ch in '0'..'9' || ch in "._-" } }

internal data class BrowserPartialReceipt(
    val job: String,
    val mediaId: Long,
    val originalHash: String,
    val effectiveHash: String,
    val validator: String,
    val total: Long,
    val committed: Long,
    val name: String,
    val mime: String,
) {
    init {
        require(runCatching { UUID.fromString(job).toString() == job }.getOrDefault(false))
        require(mediaId >= 0 && fingerprintPattern.matches(originalHash) && fingerprintPattern.matches(effectiveHash))
        require(strongBrowserDownloadValidator(validator) == validator && total in 1..BROWSER_PARTIAL_LIMIT)
        require(committed in 0..total)
        require(name.isNotBlank() && name.toByteArray(Charsets.UTF_8).size <= 255 && browserDownloadName(null, name) == name)
        require(mime.length <= 128 && Regex("[a-z0-9!#$%&'+.^_`|~-]+/[a-z0-9!#$%&'+.^_`|~-]+").matches(mime))
    }

    val pendingName get() = "control-download-$job.part"
    fun admits(request: BrowserDownloadRequest) = originalHash == browserDownloadFingerprint(request.url)
    fun matchesEffective(uri: URI) = effectiveHash == browserDownloadFingerprint(uri)
    fun advanced(bytes: Long): BrowserPartialReceipt {
        require(bytes in committed..total)
        return copy(committed = bytes)
    }
}

/** The initial foreground notification must use the same owned checkpoint
 * as the dashboard, even while no network callback has occurred yet. */
internal data class BrowserDownloadNotificationProgress(val copied: Long, val total: Long) {
    val percent: Int get() = if (total > 0) (100 * copied.toDouble() / total).toInt().coerceIn(0, 100) else 0
    fun indeterminate(stopping: Boolean): Boolean = total <= 0 || stopping

    companion object {
        fun initial(receipt: BrowserPartialReceipt?): BrowserDownloadNotificationProgress =
            BrowserDownloadNotificationProgress(receipt?.committed ?: 0L, receipt?.total ?: -1L)
    }
}

internal class BrowserDownloadRestartRequired : IOException()
internal class BrowserDownloadPaused : IOException()

// A resumed response can append only after proving exact entity and a
// contiguous remaining range. A different redirect, HTTP200/416, malformed/duplicate
// range, weak validator or encoded representation requires explicit restart.
internal fun BrowserPartialReceipt.validateResume(uri: URI, response: Response): Long {
    if (!matchesEffective(uri) || committed >= total || response.code != 206 ||
        response.headers.values("ETag").singleOrNull() != validator ||
        response.headers.values("Content-Encoding").let { it.isNotEmpty() && it.singleOrNull()?.equals("identity", true) != true }) {
        throw BrowserDownloadRestartRequired()
    }
    val range = response.headers.values("Content-Range").singleOrNull()?.let(rangePattern::matchEntire)
        ?: throw BrowserDownloadRestartRequired()
    val (start, end, length) = range.destructured
    val last = end.toLongOrNull() ?: throw BrowserDownloadRestartRequired()
    if (start.toLongOrNull() != committed || last !in committed until total ||
        length.toLongOrNull() != total || response.body.contentLength() != last - committed + 1 ||
        response.headers.values("Content-Length").let { it.isNotEmpty() &&
            it.singleOrNull()?.toLongOrNull() != last - committed + 1 }) {
        throw BrowserDownloadRestartRequired()
    }
    return last + 1
}

internal data class BrowserPartialAdmission(val validator: String, val total: Long)

internal fun browserPartialAdmission(response: Response): BrowserPartialAdmission? {
    if (response.code != 200 || response.headers.values("Content-Range").isNotEmpty() ||
        response.headers.values("Content-Encoding").let { it.isNotEmpty() && it.singleOrNull()?.equals("identity", true) != true }) return null
    val validator = strongBrowserDownloadValidator(response.headers.values("ETag").singleOrNull()) ?: return null
    val total = response.body.contentLength()
    if (response.headers.values("Content-Length").let { it.isNotEmpty() && it.singleOrNull()?.toLongOrNull() != total })
        return null
    return BrowserPartialAdmission(validator, total).takeIf { total in 1..BROWSER_PARTIAL_LIMIT }
}

// Provider admission is a separate boundary: a MediaStore pending item must
// prove the exact generated job name/row owner and use a seekable descriptor.
// No SAF provider is assumed to support this interface.
internal enum class BrowserPartialPresence { OWNED, NOT_VISIBLE, UNCERTAIN }

internal interface BrowserOwnedPartial {
    val job: String
    val mediaId: Long
    // Verify the receipt against the current pending destination and exact
    // seekable descriptor. A crash tail beyond committed may be truncated
    // only after ownership proof; missing bytes must fail closed.
    fun presence(receipt: BrowserPartialReceipt): BrowserPartialPresence
    fun openAt(receipt: BrowserPartialReceipt): BrowserPartialWriter
    fun publish(receipt: BrowserPartialReceipt)
    fun discard(receipt: BrowserPartialReceipt): Boolean
}

internal interface BrowserPartialWriter : AutoCloseable {
    val output: OutputStream
    fun sync()
}

internal interface BrowserPartialJournal {
    fun admits(total: Long): Boolean
    fun contains(receipt: BrowserPartialReceipt): Boolean
    fun checkpoint(receipt: BrowserPartialReceipt)
    fun remove(receipt: BrowserPartialReceipt)
}

internal enum class BrowserPartialState { COMPLETE, PAUSED, INTERRUPTED, RESTART_REQUIRED, RESTART_ONLY, CANCELLED, STORAGE_UNCERTAIN, BUSY }
internal class BrowserPartialStorageUncertain : IOException()

internal data class BrowserPartialResult(val state: BrowserPartialState, val receipt: BrowserPartialReceipt?,
    val absentOnly: Boolean = false, val segmentComplete: Boolean = false)

/** Bound a single explicit resume even for hostile tiny successful ranges.
 * Normal capped transfers keep going while making meaningful byte progress. */
internal class BrowserResumeBudget(
    private val windowSegments: Int = 128,
    private val minWindowBytes: Long = 1024L * 1024,
    private val maxSegments: Int = 8192,
) {
    init { require(windowSegments > 0 && minWindowBytes > 0 && maxSegments >= windowSegments) }
    private var totalSegments = 0
    private var segments = 0
    private var bytes = 0L

    fun continueAfter(advanced: Long): Boolean {
        require(advanced in 1..BROWSER_PARTIAL_LIMIT)
        totalSegments++
        segments++
        bytes += advanced
        if (totalSegments >= maxSegments) return false
        if (segments < windowSegments) return true
        if (bytes < minWindowBytes) return false
        segments = 0
        bytes = 0
        return true
    }
}

/** Failure to admit a foreground service occurs before any transfer worker
 * touches storage or the network. A previously admitted partial remains
 * exactly resumable; only a fresh job needs a fresh restart. */
internal fun browserDownloadStartFailureSettlement(receipt: BrowserPartialReceipt?): BrowserPartialResult =
    BrowserPartialResult(if (receipt == null) BrowserPartialState.RESTART_ONLY else BrowserPartialState.INTERRUPTED,
        receipt)

/** Service retirement before this queued attempt ever obtained a worker
 * is not an explicit Cancel. Preserve a fresh request for Restart and an
 * existing receipt for Resume. Even an explicit cancel cannot erase an
 * owned receipt until the separate discard actually succeeds. */
internal fun browserQueuedRetirementSettlement(receipt: BrowserPartialReceipt?,
    explicitlyCancelled: Boolean): BrowserPartialResult =
    if (receipt == null && explicitlyCancelled) BrowserPartialResult(BrowserPartialState.CANCELLED, null)
    else browserDownloadStartFailureSettlement(receipt)

/** A null settlement admits a fresh queue attempt. The partial discard and
 * dashboard action are asynchronous, so capacity may disappear after the user
 * explicitly chose Restart. Once the old receipt is retired, keep the request
 * restartable rather than settling it as cancelled and losing the source. */
internal fun browserDiscardRestartSettlement(outcome: BrowserPartialResult, restart: Boolean,
    requestAvailable: Boolean, queueHasCapacity: Boolean): BrowserPartialResult? {
    if (!restart || !requestAvailable || outcome.state != BrowserPartialState.CANCELLED || outcome.receipt != null)
        return outcome
    if (queueHasCapacity) return null
    return BrowserPartialResult(BrowserPartialState.RESTART_ONLY, null)
}

internal object BrowserPartialTransferGate {
    private val active = java.util.concurrent.atomic.AtomicBoolean(false)
    fun enter(): AutoCloseable? {
        if (!active.compareAndSet(false, true)) return null
        val released = java.util.concurrent.atomic.AtomicBoolean(false)
        return AutoCloseable { if (released.compareAndSet(false, true)) active.set(false) }
    }
}

internal fun discardBrowserPartial(receipt: BrowserPartialReceipt, target: BrowserOwnedPartial,
    journal: BrowserPartialJournal, absentOnly: Boolean = false): BrowserPartialResult = try {
    if (target.job != receipt.job || target.mediaId != receipt.mediaId || !journal.contains(receipt))
        BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, receipt)
    else {
        val cleared = when (target.presence(receipt)) {
            BrowserPartialPresence.OWNED -> !absentOnly && target.discard(receipt)
            // A successful empty provider query proves no accessible exact
            // partial, not physical deletion. Retire only the private receipt,
            // never delete/reuse a hidden or replacement URI.
            BrowserPartialPresence.NOT_VISIBLE -> target.presence(receipt) == BrowserPartialPresence.NOT_VISIBLE
            BrowserPartialPresence.UNCERTAIN -> false
        }
        if (!cleared) BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, receipt)
        else {
            journal.remove(receipt)
            BrowserPartialResult(BrowserPartialState.CANCELLED, null)
        }
    }
} catch (_: Exception) { BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, receipt) }

// The caller must establish the receipt in a durable journal before writes.
// Never append before exact network validation. Only successfully synced
// bytes advance the journal; a crash tail is not evidence of progress.
internal fun copyBrowserPartial(
    response: Response, initial: BrowserPartialReceipt, target: BrowserOwnedPartial,
    journal: BrowserPartialJournal, cancellation: BrowserDownloadCancellation,
    progress: (Long, Long) -> Unit,
    endExclusive: Long = initial.total,
    scratch: ByteArray? = null,
): BrowserPartialResult {
    require(endExclusive in initial.committed + 1..initial.total)
    if (target.job != initial.job || target.mediaId != initial.mediaId ||
        !runCatching { journal.contains(initial) }.getOrDefault(false))
        return BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, initial)
    var receipt = initial
    var publicationStarted = false
    try {
        cancellation.check()
        target.openAt(receipt).use { writer ->
            var copied = receipt.committed
            fun checkpoint() {
                if (copied > receipt.committed && copied < receipt.total) {
                    try {
                        writer.sync()
                        val next = receipt.advanced(copied)
                        journal.checkpoint(next)
                        receipt = next
                    } catch (_: Exception) { throw BrowserPartialStorageUncertain() }
                }
            }
            try {
                response.body.byteStream().use { input ->
                    // Each resume attempt owns one scratch buffer, even if
                    // the server returns many separately verified ranges.
                    val buffer = scratch ?: ByteArray(DEFAULT_BUFFER_SIZE)
                    require(buffer.isNotEmpty())
                    progress(copied, receipt.total)
                    while (true) {
                        cancellation.check()
                        val n = input.read(buffer)
                        cancellation.check()
                        if (n < 0) break
                        if (n == 0) continue
                        if (n.toLong() > endExclusive - copied)
                            throw BrowserDownloadRestartRequired()
                        writer.output.write(buffer, 0, n)
                        copied += n
                        if (copied - receipt.committed >= BROWSER_PARTIAL_CHECKPOINT) checkpoint()
                        progress(copied, receipt.total)
                    }
                    if (copied != endExclusive)
                        throw BrowserDownloadFailure(BrowserDownloadFailure.Reason.INCOMPLETE)
                    if (copied == receipt.total) {
                        writer.sync()
                        // Keep the last incomplete checkpoint until publication.
                        // A crash at full length must not infer completion from size.
                    } else {
                        // A server can cap the range, even below one normal
                        // checkpoint interval. Commit this whole segment before
                        // using its new offset in another request.
                        checkpoint()
                    }
                }
            } catch (failure: IOException) {
                // A successful earlier write is known even if the next
                // write/read fails; uncommitted tail is truncated on resume.
                if (!cancellation.cancelled && failure !is BrowserDownloadRestartRequired &&
                    failure !is BrowserPartialStorageUncertain)
                    checkpoint()
                throw failure
            }
        }
        if (endExclusive < receipt.total)
            return BrowserPartialResult(BrowserPartialState.INTERRUPTED, receipt, segmentComplete = true)
        cancellation.beginCommit()
        publicationStarted = true
        val complete = receipt.advanced(receipt.total)
        target.publish(complete)
        journal.remove(receipt)
        return BrowserPartialResult(BrowserPartialState.COMPLETE, null)
    } catch (_: BrowserDownloadPaused) {
        return BrowserPartialResult(BrowserPartialState.PAUSED, receipt)
    } catch (_: BrowserDownloadCancelled) {
        return discardBrowserPartial(receipt, target, journal)
    } catch (_: BrowserPartialStorageUncertain) {
        return BrowserPartialResult(BrowserPartialState.STORAGE_UNCERTAIN, receipt)
    } catch (_: BrowserDownloadRestartRequired) {
        return BrowserPartialResult(BrowserPartialState.RESTART_REQUIRED, receipt)
    } catch (_: Exception) {
        // A failed publication may have made the item visible. Never delete
        // or resume it automatically under a stale pending receipt.
        if (!publicationStarted && cancellation.cancelled) return discardBrowserPartial(receipt, target, journal)
        return BrowserPartialResult(when {
            publicationStarted -> BrowserPartialState.STORAGE_UNCERTAIN
            cancellation.paused -> BrowserPartialState.PAUSED
            else -> BrowserPartialState.INTERRUPTED
        }, receipt)
    }
}
