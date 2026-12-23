package dev.aicore.app.phone.mcp

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import app.smallthingz.mcp.android.v1.IAndroidMcpCallback
import app.smallthingz.mcp.android.v1.IAndroidMcpProvider
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** HOST_COMPONENT: actual AndroidMcpBinder.withProvider and generated AIDL proxy/stub dispatch.
 * The service is test-owned and bound through Context/Robolectric's public binding API.
 * No caller UID, app grant, opt-in, private field, or production timeout is changed.
 * This does not qualify cross-process Binder identity or provider-side grant persistence.
 * Compile against the actual generated v2 AIDL and the current production Kotlin module
 * (or its friend path). The dropped-ACK and UID-negative cases each use the real 5s timeout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class AndroidMcpBinderRevocationHostTest {
    private val admit: (() -> Unit) -> Unit = { send -> send() }

    @Before fun bindActualTransportClasses() {
        val production = java.nio.file.Path.of(checkNotNull(System.getProperty("control.providerConsent.classes")))
            .toRealPath()
        val aidl = java.nio.file.Path.of(checkNotNull(System.getProperty("control.providerConsent.aidlClasses")))
            .toRealPath()
        for (name in listOf(AndroidMcpBinder::class.java.name, AndroidMcpProtocol::class.java.name,
                javaClass.name, IAndroidMcpProvider::class.java.name, IAndroidMcpProvider.Stub::class.java.name,
                IAndroidMcpCallback::class.java.name, IAndroidMcpCallback.Stub::class.java.name)) {
            val relative = name.replace('.', '/') + ".class"
            val expected = (if (name.startsWith("app.smallthingz.mcp.android.v1.")) aidl else production)
                .resolve(relative)
            val type = Class.forName(name)
            val url = checkNotNull(type.getResource("/" + relative))
            assertEquals("file", url.protocol)
            assertEquals(expected, java.nio.file.Path.of(url.toURI()).toRealPath())
            type.getResourceAsStream("/" + relative).use { stream ->
                assertArrayEquals(java.nio.file.Files.readAllBytes(expected), checkNotNull(stream).readBytes())
            }
            println("ACTUAL_ORIGIN $name $url")
        }
    }

    @Test
    fun modernGrantAndConsentRequiredUseStateAndGetAccess() {
        for (granted in listOf(true, false)) Fixture().use { f ->
            f.provider.onState = { it.complete(AndroidMcpProtocol.OK, state(2, 1, granted), null) }
            f.provider.onAccess = { it.complete(
                if (granted) AndroidMcpProtocol.OK else AndroidMcpProtocol.CONSENT_REQUIRED, null, null) }
            assertEquals(granted, f.run { it.access(admit) })
            assertEquals(listOf(ACCESS_STATE_TRANSACTION, ACCESS_TRANSACTION), f.wire.transactions.toList())
        }
    }

    @Test
    fun positiveGetAccessCannotAuthorizeMalformedOrDeniedV2State() {
        for (malformed in listOf(false, true)) Fixture().use { f ->
            f.provider.onState = { it.complete(AndroidMcpProtocol.OK,
                if (malformed) "{}" else state(2, 2, false), null) }
            f.provider.onAccess = { it.complete(AndroidMcpProtocol.OK, null, null) }
            val failure = assertThrows(AndroidMcpException::class.java) { f.run { it.access(admit) } }
            assertEquals(if (malformed) "provider_protocol_error" else "provider_denied", failure.code)
            val expected = if (malformed) listOf(ACCESS_STATE_TRANSACTION)
                else listOf(ACCESS_STATE_TRANSACTION, ACCESS_TRANSACTION)
            assertEquals(expected, f.wire.transactions.toList())
        }
    }

    @Test
    fun exactObservedCutoffUsesTransactionsFourAndFiveAndKeepsNewerGrantInReply() = Fixture().use { f ->
        val cutoff = Long.MAX_VALUE - 1 // Above the exact-integer range of a floating-point number.
        f.provider.onState = { callback ->
            callback.complete(AndroidMcpProtocol.OK, state(cutoff, 0, true), null)
            callback.complete(AndroidMcpProtocol.OK, "not-json", null) // First completion must win.
        }
        f.provider.onRevoke = { supplied, callback ->
            assertEquals(cutoff.toString(), supplied)
            callback.complete(AndroidMcpProtocol.OK, state(Long.MAX_VALUE, cutoff, true), null)
            callback.complete(AndroidMcpProtocol.OK, state(Long.MAX_VALUE, Long.MAX_VALUE, false), null)
        }

        val result = f.run { client ->
            val observed = client.accessState(admit)
            assertEquals(cutoff, observed.revision)
            assertEquals(0L, observed.revokedThrough)
            assertTrue(observed.granted)
            client.revokeAccess(observed.revision, admit)
        }

        assertEquals(Long.MAX_VALUE, result.revision)
        assertEquals(cutoff, result.revokedThrough)
        assertTrue("A newer provider revision is not reported as revoked", result.granted)
        assertEquals(listOf(cutoff.toString()), f.provider.cutoffs.toList())
        assertEquals(listOf(ACCESS_STATE_TRANSACTION, REVOKE_TRANSACTION), f.wire.transactions.toList())
        assertEquals(1, f.provider.stateCalls.get())
        assertEquals(1, f.provider.revokeCalls.get())
    }

    @Test
    fun exactCutoffAcknowledgementReturnsRevokedState() = Fixture().use { f ->
        f.provider.onRevoke = { supplied, callback ->
            assertEquals("7", supplied)
            callback.complete(AndroidMcpProtocol.OK, state(7, 7, false), null)
        }
        val result = f.run { it.revokeAccess(7, admit) }
        assertEquals(AndroidMcpProtocol.AccessState(7, 7, false), result)
        assertEquals(listOf("7"), f.provider.cutoffs.toList())
        assertEquals(listOf(REVOKE_TRANSACTION), f.wire.transactions.toList())
    }

    @Test
    fun malformedAccessStateIsRejectedThroughBothGeneratedAidlMethods() {
        // Well-formed JSON, but an impossible cutoff; exercises the real protocol validator.
        val malformed = """{"revision":"7","revoked_through":"8","granted":false}"""
        for (mutation in listOf(false, true)) Fixture().use { f ->
            f.provider.onState = { it.complete(AndroidMcpProtocol.OK, malformed, null) }
            f.provider.onRevoke = { _, callback -> callback.complete(AndroidMcpProtocol.OK, malformed, null) }
            val failure = assertThrows(AndroidMcpException::class.java) {
                f.run { if (mutation) it.revokeAccess(7, admit) else it.accessState(admit) }
            }
            assertEquals("provider_protocol_error", failure.code)
            assertEquals(if (mutation) 1 else 0, f.provider.revokeCalls.get())
            assertEquals(if (mutation) 0 else 1, f.provider.stateCalls.get())
            assertEquals(listOf(if (mutation) REVOKE_TRANSACTION else ACCESS_STATE_TRANSACTION),
                f.wire.transactions.toList())
        }
    }

    @Test
    fun droppedRevokeAcknowledgementTimesOutAsUnknownWithoutRetry() = Fixture().use { f ->
        val acknowledgement = AtomicReference<IAndroidMcpCallback>()
        f.provider.onRevoke = { supplied, callback ->
            assertEquals("17", supplied)
            acknowledgement.set(callback) // Request reached the provider; ACK deliberately not sent.
        }
        val failure = assertThrows(AndroidMcpException::class.java) {
            f.run { it.revokeAccess(17, admit) }
        }
        assertEquals("provider_outcome_unknown", failure.code)
        assertEquals(1, f.provider.revokeCalls.get())
        assertEquals(listOf("17"), f.provider.cutoffs.toList())
        assertEquals(listOf(REVOKE_TRANSACTION), f.wire.transactions.toList())
        f.assertReleased()
        checkNotNull(acknowledgement.get()).complete(AndroidMcpProtocol.OK, state(17, 17, false), null)
        f.assertReleased() // A late ACK neither revives the binding nor repeats cleanup.
    }

    @Test
    fun callbackFromActualUidIsIgnoredWhenExpectedProviderUidDoesNotMatch() = Fixture().use { f ->
        val actualUid = Process.myUid()
        // Only the public expected-provider argument differs. Never spoof Binder's caller identity.
        val otherUid = if (actualUid == Process.SYSTEM_UID) Process.SHELL_UID else Process.SYSTEM_UID
        assertNotEquals(actualUid, otherUid)
        val callbackCalls = AtomicInteger()
        f.provider.onState = { callback ->
            assertEquals(actualUid, Binder.getCallingUid())
            callbackCalls.incrementAndGet()
            callback.complete(AndroidMcpProtocol.OK, state(3, 0, true), null)
        }
        val failure = assertThrows(AndroidMcpException::class.java) {
            f.run(otherUid) { it.accessState(admit) }
        }
        assertEquals("provider_unavailable", failure.code)
        assertEquals(1, callbackCalls.get())
        assertEquals(1, f.provider.stateCalls.get())
        assertEquals(0, f.provider.revokeCalls.get())
        assertEquals(listOf(ACCESS_STATE_TRANSACTION), f.wire.transactions.toList())
        // Removing the callback UID check makes the valid reply succeed and this assertion fail;
        // no disconnect, cancellation, or injected failure masks that negative control.
    }

    @Test
    fun deathAfterDispatchRejectsLateAckAndCannotReconnectTheSameBinding() = Fixture().use { f ->
        val acknowledgement = AtomicReference<IAndroidMcpCallback>()
        f.provider.onRevoke = { _, callback ->
            acknowledgement.set(callback)
            f.wire.die()
            checkNotNull(f.connection.get()).onServiceConnected(f.component, f.wire)
            callback.complete(AndroidMcpProtocol.OK, state(11, 11, false), null)
        }
        val failure = assertThrows(AndroidMcpException::class.java) {
            f.run { it.revokeAccess(11, admit) }
        }
        assertEquals("provider_outcome_unknown", failure.code)
        assertEquals(1, f.provider.revokeCalls.get())
        assertEquals(listOf(REVOKE_TRANSACTION), f.wire.transactions.toList())
        f.assertReleased()
        checkNotNull(acknowledgement.get()).complete(AndroidMcpProtocol.OK, state(11, 11, false), null)
        f.wire.die() // A death callback already queued before unlink is harmless.
        f.assertReleased()
    }

    @Test
    fun deathAfterSuccessfulAckStillMakesFinalMutationOutcomeUnknown() = Fixture().use { f ->
        f.provider.onRevoke = { _, callback ->
            callback.complete(AndroidMcpProtocol.OK, state(5, 5, false), null)
        }
        val failure = assertThrows(AndroidMcpException::class.java) {
            f.run { client ->
                val reply = client.revokeAccess(5, admit)
                assertEquals(AndroidMcpProtocol.AccessState(5, 5, false), reply)
                f.wire.die() // Between operation success and withProvider's lifecycle.finish().
                reply
            }
        }
        assertEquals("provider_outcome_unknown", failure.code)
        assertEquals(1, f.provider.revokeCalls.get())
        assertEquals(listOf(REVOKE_TRANSACTION), f.wire.transactions.toList())
    }

    private class Fixture : AutoCloseable {
        val app: Application = RuntimeEnvironment.getApplication()
        val component = ComponentName(app.packageName, "dev.aicore.app.phone.mcp.RevocationFixtureService")
        val provider = Provider()
        val wire = ServiceWire(provider)
        val connection = AtomicReference<ServiceConnection>()
        private val binds = AtomicInteger()
        private val unbinds = AtomicInteger()
        private val context = object : ContextWrapper(app) {
            override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
                assertEquals(AndroidMcpProtocol.DISCOVERY_ACTION, intent.action)
                assertEquals(component, intent.component)
                assertEquals(Context.BIND_AUTO_CREATE, flags)
                assertTrue(connection.compareAndSet(null, conn))
                binds.incrementAndGet()
                return super.bindService(intent, conn, flags)
            }

            override fun unbindService(conn: ServiceConnection) {
                assertSame(connection.get(), conn)
                unbinds.incrementAndGet()
                super.unbindService(conn)
            }
        }

        init {
            // Public shadow configuration supplies only the test-owned service boundary.
            shadowOf(app).setComponentNameAndServiceForBindService(component, wire)
            assertNull(wire.queryLocalInterface("app.smallthingz.mcp.android.v1.IAndroidMcpProvider"))
        }

        fun <T> run(providerUid: Int = Process.myUid(), operation: (AndroidMcpBinder) -> T): T {
            val task = FutureTask(Callable {
                assertNotSame(Looper.getMainLooper(), Looper.myLooper())
                AndroidMcpBinder.withProvider(context, component, providerUid, operation)
            })
            val worker = Thread(task, "AndroidMcpBinderRevocationHostTest-worker")
            worker.start()
            try {
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (System.nanoTime() < end) {
                    shadowOf(Looper.getMainLooper()).idle()
                    try {
                        return task.get(10, TimeUnit.MILLISECONDS)
                    } catch (_: TimeoutException) {
                        // Let the framework deliver bind/unbind callbacks; do not alter Binder timeouts.
                    } catch (failure: ExecutionException) {
                        throw checkNotNull(failure.cause)
                    }
                }
                throw AssertionError("Binder operation exceeded its production timeout and host allowance")
            } finally {
                if (!task.isDone) task.cancel(true)
                worker.join(2_000)
                assertFalse("Binder worker survived fixture cleanup", worker.isAlive)
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

        fun assertReleased() {
            assertEquals("Exactly one Context bind", 1, binds.get())
            assertEquals("Exactly one production unbind", 1, unbinds.get())
            assertEquals("One death link", 1, wire.links.get())
            assertEquals("One death unlink", 1, wire.unlinks.get())
            assertTrue(shadowOf(app).unboundServiceConnections.contains(checkNotNull(connection.get())))
        }

        override fun close() {
            try {
                assertReleased()
            } finally {
                // A failing cleanup assertion must not leak the test-owned connection into another case.
                // This public fallback is never counted as successful production cleanup.
                val conn = connection.get()
                if (conn != null && binds.get() == 1 && unbinds.get() == 0) app.unbindService(conn)
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
    }

    private class Provider : IAndroidMcpProvider.Stub() {
        var onAccess: (IAndroidMcpCallback) -> Unit = { error("Unexpected getAccess") }
        var onState: (IAndroidMcpCallback) -> Unit = { error("Unexpected getAccessState") }
        var onRevoke: (String, IAndroidMcpCallback) -> Unit = { _, _ -> error("Unexpected revokeAccess") }
        val stateCalls = AtomicInteger()
        val revokeCalls = AtomicInteger()
        val cutoffs = ConcurrentLinkedQueue<String>()

        override fun getAccess(callback: IAndroidMcpCallback) = onAccess(callback)
        override fun requestConsent(callback: IAndroidMcpCallback) { error("Unexpected consent UI request") }
        override fun rpc(message: String, callback: IAndroidMcpCallback) { error("Unexpected RPC") }
        override fun getAccessState(callback: IAndroidMcpCallback) {
            stateCalls.incrementAndGet()
            onState(callback)
        }
        override fun revokeAccess(throughRevision: String, callback: IAndroidMcpCallback) {
            revokeCalls.incrementAndGet()
            cutoffs.add(throughRevision)
            onRevoke(throughRevision, callback)
        }
    }

    /** No attached local interface: production asInterface must use the generated AIDL Proxy.
     * Forward real Parcels to the generated provider Stub. Death is a controlled public
     * IBinder.DeathRecipient event, not a host-process kill or a fabricated calling UID.
     */
    private class ServiceWire(private val provider: IAndroidMcpProvider.Stub) : Binder() {
        val transactions = ConcurrentLinkedQueue<Int>()
        val links = AtomicInteger()
        val unlinks = AtomicInteger()
        private val recipient = AtomicReference<IBinder.DeathRecipient>()

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            assertTrue("Unexpected access-control transaction",
                code == ACCESS_TRANSACTION || code == ACCESS_STATE_TRANSACTION || code == REVOKE_TRANSACTION)
            assertEquals(IBinder.FLAG_ONEWAY, flags)
            assertNull(reply)
            transactions.add(code)
            return provider.transact(code, data, reply, flags)
        }

        override fun linkToDeath(death: IBinder.DeathRecipient, flags: Int) {
            assertEquals(0, flags)
            assertTrue(recipient.compareAndSet(null, death))
            links.incrementAndGet()
        }

        override fun unlinkToDeath(death: IBinder.DeathRecipient, flags: Int): Boolean {
            assertEquals(0, flags)
            assertSame(recipient.get(), death)
            unlinks.incrementAndGet()
            return true
        }

        fun die() = checkNotNull(recipient.get()).binderDied()
    }

    companion object {
        private const val ACCESS_TRANSACTION = IBinder.FIRST_CALL_TRANSACTION
        private const val ACCESS_STATE_TRANSACTION = IBinder.FIRST_CALL_TRANSACTION + 3
        private const val REVOKE_TRANSACTION = IBinder.FIRST_CALL_TRANSACTION + 4
        private fun state(revision: Long, revokedThrough: Long, granted: Boolean): String =
            """{"revision":"$revision","revoked_through":"$revokedThrough","granted":$granted}"""
    }
}
