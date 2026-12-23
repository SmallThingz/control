package dev.aicore.app.phone

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Runs against Android SQLite, also exercised by the focused native-SQLite host runner. */
open class PhoneTopicsTest {
    private lateinit var directory: File
    private lateinit var file: File
    private var now = 1000.0

    @Before fun setupTopics() {
        directory = Files.createTempDirectory("control-topics-").toFile()
        file = File(directory, "topics.sqlite3")
        now = 1000.0
    }

    @After fun cleanupTopics() { directory.deleteRecursively() }

    private fun call(action: String, actor: String = "a", vararg fields: Pair<String, Any?>): JSONObject =
        PhoneTopics(file) { now }.use { it.dispatch(actor, PhoneTopics.json("action" to action, *fields)) }
    private fun create(name: String = "phone", ttl: Long? = null): JSONObject = if (ttl == null)
        call("create", "a", "topic" to name) else call("create", "a", "topic" to name, "ttl_seconds" to ttl)
    private fun send(request: String = "m1", body: String = "hello", actor: String = "a", topic: String = "phone") =
        call("send", actor, "topic" to topic, "request_id" to request, "text" to body)
    private fun claim(request: String = "c1", actor: String = "a", topic: String = "phone", seconds: Long? = null): JSONObject {
        val fields = mutableListOf<Pair<String, Any?>>("topic" to topic, "request_id" to request)
        seconds?.let { fields += "lease_seconds" to it }
        return call("claim", actor, *fields.toTypedArray())
    }
    private fun raw(action: (SQLiteDatabase) -> Unit) = PhoneTopicsDatabase.open(file, wal = true).use(action)
    private fun fails(action: () -> Unit) {
        try { action(); fail("Expected rejection") } catch (_: IllegalArgumentException) { }
    }

    @Test fun retryAckAndRestartKeepPendingDelivery() {
        create()
        call("subscribe", "b", "topic" to "phone")
        send()
        val first = call("inbox", "b")
        send("m2", "new")
        assertEquals(first.toString(), call("inbox", "b").toString())
        assertFalse(call("ack", "other", "batch_id" to first.getString("batch_id")).getBoolean("acknowledged"))
        assertTrue(call("ack", "b", "batch_id" to first.getString("batch_id")).getBoolean("acknowledged"))
        assertEquals("new", call("inbox", "b").getJSONArray("messages").getJSONObject(0).getString("text"))
        assertEquals(0, call("inbox").getJSONArray("messages").length())
        assertFalse(call("ack", "b", "batch_id" to first.getString("batch_id")).getBoolean("acknowledged"))
    }

    @Test fun idempotentSendRejectsConflictingContentAndTopic() {
        create(); create("second")
        val first = send()
        assertEquals(first.getLong("message_id"), send().getLong("message_id"))
        assertTrue(send().getBoolean("duplicate"))
        fails { send(body = "changed") }
        fails { send(topic = "second") }
        assertEquals(1, call("read", "a", "topic" to "phone").getJSONArray("messages").length())
    }

    @Test fun expiryDropsMessagesSubscriptionsBatchesAndReceipts() {
        create(ttl = 60)
        call("configure", "a", "ttl_seconds" to 60L)
        call("subscribe", "b", "topic" to "phone")
        send(); claim(); call("inbox", "b")
        now += 60
        assertEquals(1, call("gc").getInt("expired_topics"))
        raw { db ->
            for (table in listOf("topics", "messages", "subscriptions", "batches", "delivery_items", "leases", "receipts"))
                assertEquals(table, 0L, db.topicRows("SELECT COUNT(*) AS n FROM $table").single()["n"])
        }
    }

    @Test fun readsDoNotRefreshAndMessagesDoRefreshActivity() {
        create(ttl = 60)
        now += 40
        call("read", "a", "topic" to "phone")
        now += 20
        fails { send() }
        create(ttl = 60)
        now += 40
        send()
        now += 30
        val topic = call("list").getJSONArray("topics").getJSONObject(0)
        assertEquals(1100.0, topic.getDouble("last_message_at"), 0.0)
        assertEquals(1100.0, topic.getDouble("last_activity"), 0.0)
    }

    @Test fun effectiveTtlIsNumericForInheritedAndExplicitValues() {
        create()
        create("override", 120)
        fun assertTtls(inherited: Long) {
            val topics = call("list").getJSONArray("topics")
            assertEquals(2, topics.length())
            for (index in 0 until topics.length()) {
                val topic = topics.getJSONObject(index)
                val ttl = topic.get("effective_ttl_seconds")
                assertTrue("effective_ttl_seconds must be a JSON number for ${topic.getString("name")}", ttl is Number)
                assertEquals(if (topic.getString("name") == "phone") inherited else 120L, (ttl as Number).toLong())
            }
        }
        assertTtls(86400)
        call("configure", "a", "ttl_seconds" to 180L)
        assertTtls(180)
    }

    @Test fun historyPagingAndUnsubscribePreserveOptIn() {
        create(); send(); send("m2")
        call("subscribe", "b", "topic" to "phone")
        assertEquals(0, call("inbox", "b").getJSONArray("messages").length())
        call("unsubscribe", "b", "topic" to "phone")
        call("subscribe", "b", "topic" to "phone", "from_start" to true)
        assertEquals(2, call("inbox", "b").getJSONArray("messages").length())
        val page = call("read", "b", "topic" to "phone", "limit" to 1L)
        assertEquals(1, page.getJSONArray("messages").length())
        assertEquals(1, call("read", "b", "topic" to "phone", "after" to page.getLong("next_after")).getJSONArray("messages").length())
        call("unsubscribe", "b", "topic" to "phone")
        assertEquals(0, call("inbox", "b").getJSONArray("messages").length())
        create("second")
        val names = call("list", "a", "limit" to 1L)
        assertEquals("phone", names.getString("next_after"))
        assertEquals("second", call("list", "a", "after" to "phone").getJSONArray("topics").getJSONObject(0).getString("name"))
    }

    @Test fun deliveryBudgetEventuallyDeliversAllUnicodeMessages() {
        create(); call("subscribe", "b", "topic" to "phone")
        repeat(26) { send("m$it", "界".repeat(2000)) }
        val seen = mutableSetOf<Long>()
        while (true) {
            val batch = call("inbox", "b")
            val messages = batch.getJSONArray("messages")
            if (messages.length() == 0) break
            assertEquals(1, messages.length())
            repeat(messages.length()) { assertTrue(seen.add(messages.getJSONObject(it).getLong("id"))) }
            call("ack", "b", "batch_id" to batch.getString("batch_id"))
        }
        assertEquals(26, seen.size)
    }

    @Test fun concurrentClaimFirstWinsAndReleaseIsFenced() {
        create()
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val contenders = listOf("a", "b").map { actor -> pool.submit<JSONObject> {
                PhoneTopics(file) { now }.use { bus ->
                    ready.countDown(); assertTrue(start.await(5, TimeUnit.SECONDS))
                    bus.dispatch(actor, PhoneTopics.json("action" to "claim", "topic" to "phone", "request_id" to "race"))
                }
            } }
            assertTrue(ready.await(5, TimeUnit.SECONDS)); start.countDown()
            val results = contenders.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it.getBoolean("acquired") })
            val winner = if (results[0].getBoolean("acquired")) "a" else "b"
            val token = results.first { it.getBoolean("acquired") }.getString("token")
            fails { call("release", if (winner == "a") "b" else "a", "topic" to "phone", "token" to token) }
            fails { call("renew", winner, "topic" to "phone", "token" to "wrong") }
            assertTrue(call("release", winner, "topic" to "phone", "token" to token).getBoolean("released"))
        } finally { start.countDown(); pool.shutdownNow() }
    }

    @Test fun allAliasesUseUniformSixtySecondLimits() {
        for (name in listOf("phone", "resource/control-phone-rpc", "custom/ui", "other")) {
            create(name)
            val first = claim(topic = name, request = name)
            assertEquals(now + 60, first.getDouble("expires_at"), 0.0)
            assertEquals(now + 300, first.getDouble("lease_deadline"), 0.0)
            fails { claim(topic = name, request = "too-long-$name", seconds = 61) }
            fails { call("renew", "a", "topic" to name, "token" to first.getString("token"), "lease_seconds" to 61L) }
        }
    }

    @Test fun fiveSecondLeaseExpiresAtBoundary() {
        create()
        claim(seconds = 5)
        now += 5
        assertTrue(claim(actor = "b").getBoolean("acquired"))
    }

    @Test fun renewalsKeepOriginalStartAndFiveMinuteDeadline() {
        create()
        val lease = claim()
        val token = lease.getString("token")
        for (time in listOf(1050.0, 1100.0, 1150.0, 1200.0, 1250.0, 1290.0)) {
            now = time
            val renewed = call("renew", "a", "topic" to "phone", "token" to token)
            assertEquals(minOf(time + 60, 1300.0), renewed.getDouble("expires_at"), 0.0)
            assertEquals(1300.0, renewed.getDouble("lease_deadline"), 0.0)
        }
        now = 1300.0
        fails { call("renew", "a", "topic" to "phone", "token" to token) }
        assertTrue(claim(request = "next", actor = "b").getBoolean("acquired"))
    }

    @Test fun replayReportsCurrentOwnershipWithoutReacquiring() {
        create()
        val first = claim()
        now += 30
        call("renew", "a", "topic" to "phone", "token" to first.getString("token"))
        val replay = claim()
        assertTrue(replay.getBoolean("replayed_receipt"))
        assertTrue(replay.getBoolean("acquired"))
        assertEquals(1090.0, replay.getDouble("expires_at"), 0.0)
        now = 1090.0
        claim("other", "b")
        val ended = claim()
        assertFalse(ended.getBoolean("acquired"))
        assertTrue(ended.getBoolean("original_acquired"))
        assertFalse(ended.has("token"))
        assertFalse(ended.has("lease_deadline"))
        assertEquals("b", ended.getJSONObject("current_owner").getString("actor"))
    }

    @Test fun deniedReceiptNeverClaimsAfterOwnerExpires() {
        create(); claim()
        assertFalse(claim("denied", "b").getBoolean("acquired"))
        now += 60
        val denied = claim("denied", "b")
        assertFalse(denied.getBoolean("acquired"))
        assertFalse(denied.getBoolean("original_acquired"))
        assertTrue(denied.isNull("current_owner"))
        assertTrue(claim("fresh", "b").getBoolean("acquired"))
    }

    @Test fun legacyReceiptAndLongHoldMigrateWithoutRestarting() {
        val id = create("custom/ui").getString("id")
        claim(topic = "custom/ui")
        raw { db ->
            db.execSQL("UPDATE leases SET expires=4600")
            db.topicWrite("UPDATE receipts SET fingerprint=?", "[\"claim\", \"$id\", 300]")
        }
        now += 200
        val retry = claim(topic = "custom/ui")
        assertTrue(retry.getBoolean("acquired"))
        assertEquals(1300.0, retry.getDouble("expires_at"), 0.0)
        assertEquals(1300.0, retry.getDouble("lease_deadline"), 0.0)
        now = 1300.0
        assertFalse(claim(topic = "custom/ui").getBoolean("acquired"))
    }

    @Test fun failedValidationStillClampsAndExpiresLegacyHolds() {
        create(); claim()
        raw { it.execSQL("UPDATE leases SET expires=4600") }
        now += 100
        fails { claim(request = "invalid", seconds = 3600) }
        raw { assertEquals(1300.0, it.topicRows("SELECT expires FROM leases").single()["expires"]) }
        now = 1300.0
        fails { call("unknown") }
        raw { assertEquals(0L, it.topicRows("SELECT COUNT(*) AS n FROM leases").single()["n"]) }
    }

    @Test fun legacyMigrationNeverExtendsShortLease() {
        create(); claim(seconds = 5)
        call("list")
        raw { assertEquals(1005.0, it.topicRows("SELECT expires FROM leases").single()["expires"]) }
    }

    @Test fun requestGcRollsBackWhileLeaseHousekeepingCommits() {
        create(ttl = 60); create("other"); claim(topic = "other")
        now += 60
        fails { call("create", "a", "topic" to "INVALID") }
        raw {
            assertEquals(2L, it.topicRows("SELECT COUNT(*) AS n FROM topics").single()["n"])
            assertEquals(0L, it.topicRows("SELECT COUNT(*) AS n FROM leases").single()["n"])
        }
        assertEquals(1, call("gc").getInt("expired_topics"))
    }

    @Test fun partialBatchExpiryKeepsLiveMessages() {
        create(ttl = 60); create("other", 120)
        for (name in listOf("phone", "other")) call("subscribe", "b", "topic" to name)
        send(); send("m2", topic = "other")
        val first = call("inbox", "b")
        now += 60
        val remaining = call("inbox", "b")
        assertEquals(first.getString("batch_id"), remaining.getString("batch_id"))
        assertEquals(1, remaining.getJSONArray("messages").length())
        assertEquals("other", remaining.getJSONArray("messages").getJSONObject(0).getString("topic"))
    }

    @Test fun strictJsonTypesUnicodeAndUnknownFields() {
        create()
        for (input in listOf("{'action':'list'}", "{action:'list'}", "{\"action\":\"list\",}", "{\"action\":\"list\"} false", "/*x*/{}", "[]"))
            assertTrue(input, JSONObject(PhoneTopics.dispatch(file, "a", input)).has("error"))
        for (value in listOf(true, 1.0, "1", JSONObject.NULL)) fails { call("list", "a", "limit" to value) }
        fails { call("list", "a", "extra" to 1L) }
        fails { send(body = "\u0085\u00a0") }
        send(body = "😀".repeat(2000))
        fails { send("too-long", "😀".repeat(2001)) }
        assertEquals("😀".repeat(2000), call("read", "a", "topic" to "phone").getJSONArray("messages").getJSONObject(0).getString("text"))
    }

    @Test fun adapterChecksUtf8BytesBeforeOpeningDatabase() {
        val unopened = File(directory, "missing/other.sqlite3")
        val oversized = "{\"text\":\"" + "界".repeat(11000) + "\"}"
        val error = JSONObject(PhoneTopics.dispatch(unopened, "a", oversized))
        assertEquals("Request exceeds 32 KiB", error.getString("error"))
        assertFalse(unopened.parentFile!!.exists())
    }

    @Test fun symlinkAndCorruptionFailWithoutDeletingOriginal() {
        create()
        val link = File(directory, "link.sqlite3")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        assertTrue(JSONObject(PhoneTopics.dispatch(link, "a", "{\"action\":\"list\"}")).has("error"))
        val broken = File(directory, "broken.sqlite3").apply { writeText("not a SQLite database") }
        val before = broken.readBytes()
        assertTrue(JSONObject(PhoneTopics.dispatch(broken, "a", "{\"action\":\"list\"}")).has("error"))
        assertArrayEquals(before, broken.readBytes())
        assertEquals(1, call("list").getJSONArray("topics").length())
    }

    @Test fun synchronousAppApiBindsActorAndExportsItsActualDatabase() {
        val context = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir(): File = directory
        }
        PhoneAppTools.initialize(context)
        assertEquals("Messaging is unavailable.", JSONObject(PhoneAppTools.dispatchTopics("wrong", "{}")).getString("error"))
        assertFalse(file.exists())
        val actor = "a".repeat(64)
        val created = JSONObject(PhoneAppTools.dispatchTopics(actor, "{\"action\":\"create\",\"topic\":\"app/topic\"}"))
        assertEquals("app/topic", created.getString("name"))
        val result = JSONObject(PhoneAppTools.dispatchTopics(actor, "{\"action\":\"send\",\"topic\":\"app/topic\",\"request_id\":\"app-send\",\"text\":\"😀 界\"}"))
        assertFalse(result.getBoolean("duplicate"))
        val snapshot = File(directory, "app-snapshot.sqlite3")
        PhoneAppTools.snapshotTopics(file, snapshot)
        PhoneAppTools.validateTopics(snapshot)
        PhoneTopicsDatabase.open(snapshot, readonly = true).use {
            val message = it.topicRows("SELECT actor,text FROM messages").single()
            assertEquals(actor, message["actor"])
            assertEquals("😀 界", message["text"])
        }
    }

    @Test fun adapterRejectsDeepNestingAndReleasesFailedRequestConnections() {
        create()
        val nested = "{\"action\":\"list\",\"limit\":" + "[".repeat(1000) + "0" + "]".repeat(1000) + "}"
        assertTrue(JSONObject(PhoneTopics.dispatch(file, "a", nested)).has("error"))
        repeat(8) {
            assertTrue(JSONObject(PhoneTopics.dispatch(file, "a", "{\"action\":\"send\",\"topic\":\"phone\"}")).has("error"))
        }
        assertEquals(1, call("list").getJSONArray("topics").length())
        raw { db ->
            db.beginTransactionNonExclusive()
            db.endTransaction()
        }
    }
}
