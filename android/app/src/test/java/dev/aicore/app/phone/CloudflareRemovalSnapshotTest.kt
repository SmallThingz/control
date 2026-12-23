package dev.aicore.app.phone

import org.junit.Assert.*
import org.junit.Test

class CloudflareRemovalSnapshotTest {
    private fun records(connector: String = "synthetic-connector", oauth: String = "synthetic-generation-1") =
        mapOf("control-cloudflare" to connector.toByteArray(), "control-cloudflare-oauth" to oauth.toByteArray())

    @Test fun confirmationRejectsEitherRecordChangingAndCannotReplay() {
        for (changed in listOf(records(connector = "replacement"), records(oauth = "synthetic-generation-2"))) {
            val snapshot = CloudflareRemovalSnapshot(records())
            assertFalse(snapshot.consume(changed))
            assertFalse(snapshot.consume(records()))
        }
    }

    @Test fun cancellationAndSuccessfulConsumptionAreBothTerminal() {
        val cancelled = CloudflareRemovalSnapshot(records())
        cancelled.close()
        assertFalse(cancelled.consume(records()))
        val confirmed = CloudflareRemovalSnapshot(records())
        assertTrue(confirmed.consume(records()))
        assertFalse(confirmed.consume(records()))
    }

    @Test fun absentIsNotEmptyAndCallerCannotMutateCapturedIdentity() {
        val original: Map<String, ByteArray?> = mapOf("control-cloudflare" to null,
            "control-cloudflare-oauth" to "synthetic-generation".toByteArray())
        val snapshot = CloudflareRemovalSnapshot(original)
        original.getValue("control-cloudflare-oauth")!!.fill(0)
        assertTrue(snapshot.consume(mapOf("control-cloudflare" to null,
            "control-cloudflare-oauth" to "synthetic-generation".toByteArray())))
        assertFalse(CloudflareRemovalSnapshot(mapOf("record" to null))
            .consume(mapOf("record" to byteArrayOf())))
    }
}
