package dev.aicore.app.phone

import android.os.SystemClock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class PhoneBinaryTransferReceiptTest {
    @Test fun liveDownloadReceiptMatchesAndRetainsExactSnapshot() = download("allowed")
    @Test fun revokedDownloadReceiptIsUnknownAndRetiresSnapshot() = download("revoked")
    @Test fun failedPermissionObservationStillDeliversUnknownAndRetiresSnapshot() = download("throws")
    @Test fun activeOnlySnapshotMonitorRetiresOnAuthorityLossWithoutOrdinaryPoll() = download("watch")

    private fun download(finalAuthority: String) {
        val context = RuntimeEnvironment.getApplication()
        val id = UUID.randomUUID().toString().replace("-", "").repeat(2)
        val auth = AtomicReference("allowed")
        val monitoredRevocation = CountDownLatch(1)
        val data = byteArrayOf(0, 1, -1, 13, 10, -128)
        val hash = MessageDigest.getInstance("SHA-256").digest(data)
        val sha = hash.joinToString("") { "%02x".format(it) }
        val ready = CompletableFuture<PhoneBinaryTransfer?>()
        val cancelPending = PhoneBinaryTransfer.enqueue(context,
            JSONObject().put("kind", "download").put("id", id),
            SystemClock.elapsedRealtime() + 10_000L, "android", 10001,
            allowed = {
                when (auth.get()) {
                    "allowed" -> true
                    "throws" -> throw SecurityException("synthetic authority observation failed")
                    else -> { monitoredRevocation.countDown(); false }
                }
            }, ready = { ready.complete(it) })
        var transfer: PhoneBinaryTransfer? = null
        val releaseMaintenance = CountDownLatch(1)
        val snapshot = File(File(context.filesDir, ".control-file-transfers"), id)
        try {
            val active = requireNotNull(ready.get(2, SECONDS))
            transfer = active
            val channel = active.helperRequest.getJSONObject("channel")
            Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), channel.getInt("port")).use { socket ->
                socket.soTimeout = 2_000
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                output.write(channel.getString("key").toByteArray(Charsets.US_ASCII))
                output.flush()
                assertEquals(1, input.readUnsignedByte())
                output.writeInt(data.size)
                output.write(data)
                output.writeInt(0)
                output.write(hash)
                output.flush()
                // Server closes the admitted loopback connection only after
                // publishing the validated snapshot or failing the transfer.
                assertEquals(-1, input.read())
            }
            assertTrue(snapshot.isFile)
            assertTrue(snapshot.readBytes().contentEquals(data))
            // Actual production maintenance is a single FIFO executor.
            // Hold it only for the revoked/failed observation cases so the
            // receipt proves immediate logical retirement before disk unlink.
            val maintenance = if (finalAuthority != "allowed" && finalAuthority != "watch") {
                val field = PhoneBinaryTransfer::class.java.getDeclaredField("maintenance").apply { isAccessible = true }
                (field.get(null) as ScheduledThreadPoolExecutor).also { executor ->
                    val entered = CountDownLatch(1)
                    executor.execute {
                        entered.countDown()
                        releaseMaintenance.await(5, SECONDS)
                    }
                    assertTrue(entered.await(2, SECONDS))
                }
            } else null
            if (finalAuthority != "watch") auth.set(finalAuthority)
            val report = JSONObject().put("status", "ok").put("transfer_id", id)
                .put("sha256", sha).put("bytes", data.size.toLong())
            val delivered = CompletableFuture<ShellResult>()
            val deliveries = AtomicInteger()
            active.finish(ShellResult("completed", report)) {
                deliveries.incrementAndGet()
                delivered.complete(it)
            }
            val result = delivered.get(2, SECONDS)
            assertEquals(1, deliveries.get())
            if (finalAuthority == "allowed" || finalAuthority == "watch") {
                assertEquals("completed", result.outcome)
                assertEquals(sha, result.report?.getString("sha256"))
                assertTrue(snapshot.readBytes().contentEquals(data))
                if (finalAuthority == "watch") {
                    val field = PhoneBinaryTransfer::class.java.getDeclaredField("maintenance").apply { isAccessible = true }
                    val executor = field.get(null) as ScheduledThreadPoolExecutor
                    auth.set("revoked")
                    // Actual active-only monitor checks this exact snapshot;
                    // no access attempt, manual revoke, or ordinary poll.
                    assertTrue(monitoredRevocation.await(7, SECONDS))
                    executor.submit(Runnable {}).get(2, SECONDS)
                    executor.submit(Runnable {}).get(2, SECONDS)
                    assertFalse(snapshot.exists())
                    auth.set("allowed")
                    assertFalse(PhoneBinaryTransfer.isSnapshotAuthorized(id, "android", 10001))
                }
            } else {
                assertEquals("unknown", result.outcome)
                assertEquals(null, result.report)
                assertTrue(snapshot.exists()) // physical cleanup is intentionally queued
                auth.set("allowed")
                assertFalse(PhoneBinaryTransfer.isSnapshotAuthorized(id, "android", 10001))
                releaseMaintenance.countDown()
                // A sentinel behind the already-enqueued exact cleanup is a
                // bounded deterministic barrier, not a sleep or guessed delay.
                requireNotNull(maintenance).submit(Runnable {}).get(2, SECONDS)
                assertFalse(snapshot.exists())
            }
        } finally {
            releaseMaintenance.countDown()
            cancelPending()
            transfer?.cancel()
            PhoneBinaryTransfer.retireSnapshot(id)
        }
    }
}
