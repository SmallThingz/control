package dev.aicore.app.phone

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Bundle
import android.os.Looper
import android.os.UserManager
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import dev.aicore.app.R
import java.time.Duration
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.LooperMode

/** Actual store reads/writes, Apply sequencing and durable journal acknowledgement.
 * Private synthetic credentials flow through the ordinary stopped-listener settings transaction.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, shadows = [StoppedPhoneBridge::class])
@LooperMode(LooperMode.Mode.PAUSED)
class NamedSetupSettingsHostTest {
    private lateinit var context: Context
    private lateinit var preferences: SharedPreferences
    private lateinit var store: TunnelConfigStore
    private lateinit var journal: CloudflareSetupJournalStore
    private lateinit var prepared: CloudflarePreparedNamedSetup
    private val clientBearer = "b".repeat(64)
    private val ownerKey = "synthetic-owner-key-" + "x".repeat(32)
    private val token = "synthetic-connector-token"
    private val origin = "https://settings.example.invalid"
    private val connectorRecord get() = File(deviceStorage(context).noBackupFilesDir, "control-cloudflare")
    private val oauthRecord get() = File(deviceStorage(context).noBackupFilesDir, "control-cloudflare-oauth")
    private val recoveryMarker get() = File(deviceStorage(context).noBackupFilesDir, "control-settings-recovery")
    private val journalDirectory get() = File(context.noBackupFilesDir, "cloudflare-setup")

    @Before fun prepare() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        preferences = deviceStorage(context).getSharedPreferences("control.tunnel", Context.MODE_PRIVATE)
        assertFalse(connectorRecord.exists())
        assertFalse(oauthRecord.exists())
        assertFalse(journalDirectory.exists())
        assertFalse(pendingSettingsImport(context).exists())
        assertFalse(recoveryMarker.exists())
        assertTrue(preferences.edit().clear().commit())
        store = TunnelConfigStore(context)
        val operation = "20000000-0000-0000-0000-000000000002"
        val account = "a".repeat(32)
        val zone = "b".repeat(32)
        val tunnel = "30000000-0000-0000-0000-000000000003"
        val dns = "c".repeat(32)
        val resources = listOf(
            CloudflareSetupResource(operation, account, tunnel, null, null,
                CloudflareSetupResource.Kind.TUNNEL, CloudflareSetupResource.Provenance.ADOPTED),
            CloudflareSetupResource(operation, account, tunnel, zone, dns,
                CloudflareSetupResource.Kind.DNS_RECORD, CloudflareSetupResource.Provenance.ADOPTED),
        )
        val binding = CloudflareNamedBinding(account, tunnel, zone, dns, origin, operation, "d".repeat(64), resources)
        prepared = CloudflarePreparedNamedSetup(binding, CloudflareSecret.of(token))
        journal = CloudflareSetupJournalStore.open(context, UUID.fromString("10000000-0000-0000-0000-000000000001"))
        journal.record(CloudflareSetupEvent.Started(operation, account, zone, "settings.example.invalid"))
        resources.forEach { journal.record(CloudflareSetupEvent.Resource(it)) }
        journal.record(CloudflareSetupEvent.Prepared(binding))
        RememberedControllerStore(context).rotateLocalClientCredential("Test controller", ClientTokenRotation(clientBearer, null))
        persistMatching()
    }

    @After fun cleanup() {
        journal.close()
        shadowOf(context.getSystemService(UserManager::class.java)).setUserUnlocked(true)
        listOf(connectorRecord, oauthRecord, recoveryMarker, journalDirectory, pendingSettingsImport(context),
            File(deviceStorage(context).noBackupFilesDir, "control-native-controller"),
            File(connectorRecord.path + ".new"), File(connectorRecord.path + ".bak")).forEach {
            check(!it.exists() || it.deleteRecursively())
        }
        assertTrue(preferences.edit().clear().commit())
    }

    private fun persistMatching() {
        assertTrue(store.saveCloudflare(token))
        store.saveCloudflareOAuth(checkNotNull(CloudflareOAuthConfig.fromFields(origin, ownerKey)))
        assertTrue(preferences.edit().putString("provider", "CLOUDFLARE").putString("cloudflareMode", "NAMED").commit())
    }

    private fun acknowledge(readStore: TunnelConfigStore = store) {
        journal.acknowledgeCommitted(prepared.binding) { readStore.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer) }
    }

    private fun assertPending() {
        val durable = CloudflareSetupJournalStore.history(context).single()
        assertTrue(durable.pending)
        assertFalse(durable.committed)
    }

    @Implements(value = TunnelConfigStore::class, isInAndroidSdk = false)
    class NoPrivateBootstrap {
        @Implementation fun seedPrivateChatGpt() {}
    }

    @Implements(value = RootShell::class, isInAndroidSdk = false)
    class NoHostRoot {
        @Implementation fun executable(): String? = null
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h1600dp", shadows = [StoppedPhoneBridge::class, NoPrivateBootstrap::class, NoHostRoot::class])
    @Test fun preparedNamedThenTemporaryApplyPreservesPreviousConnection() =
        applyPreparedThroughSettings(R.string.rc_cloudflare_mode_quick, returnToNamed = false, missingClient = true)

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h1600dp", shadows = [StoppedPhoneBridge::class, NoPrivateBootstrap::class, NoHostRoot::class])
    @Test fun preparedNamedThenOtherProviderApplyPreservesPreviousConnection() =
        applyPreparedThroughSettings(R.string.rc_tunnel_chatgpt, returnToNamed = false)

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h1600dp", shadows = [StoppedPhoneBridge::class, NoPrivateBootstrap::class, NoHostRoot::class])
    @Test fun returningToNamedBeforeApplyCommitsPreparedReceipt() =
        applyPreparedThroughSettings(R.string.rc_cloudflare_mode_quick, returnToNamed = true)

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w480dp-h1600dp", shadows = [StoppedPhoneBridge::class, NoPrivateBootstrap::class, NoHostRoot::class])
    @Test fun localRotationCanApplyWhilePreparedNamedCredentialsRemainPending() =
        applyPreparedThroughSettings(R.string.rc_tunnel_local, returnToNamed = false)

    private fun applyPreparedThroughSettings(away: Int, returnToNamed: Boolean, missingClient: Boolean = false) {
        val oldConnector = "synthetic-previous-connector"
        val oldOAuth = checkNotNull(CloudflareOAuthConfig.fromFields("https://previous.example.invalid", ownerKey))
        assertTrue(store.saveCloudflare(oldConnector))
        store.saveCloudflareOAuth(oldOAuth)
        val previousOAuthBytes = oauthRecord.readBytes()
        val controllers = RememberedControllerStore(context)
        if (missingClient) ControlStorage(context).remove("control-native-controller")
        var expectedBearer = if (missingClient) null else clientBearer
        fun readBearer() = when (val read = controllers.readLocalClientCredential()) {
            is RememberedControllerRead.Ready -> read.value.bearer
            RememberedControllerRead.Missing -> null
            else -> error("Local client record unreadable")
        }
        assertTrue(readBearer() == expectedBearer)

        context.getSharedPreferences("rc.onboarding", Context.MODE_PRIVATE).edit().putBoolean("complete", true).commit()
        val controller = Robolectric.buildActivity(PhoneActivity::class.java)
        val activity = controller.get()
        controller.create(Bundle().apply { putBoolean(PhoneActivity.SETTINGS_OPEN, true) })
            .start().postCreate(null).resume().visible().windowFocusChanged(true)
        try {
            awaitSettings("stopped Named form") {
                viewAction(activity, R.string.rc_cloudflare_sign_in)?.isEnabled == true
            }
            clickSettings(activity, R.string.rc_cloudflare_sign_in)
            // Supply the remote worker's successful result at the real controller delivery boundary.
            // No browser login, token fetch, DNS call, or remote resource creation takes place.
            val setup = PhoneActivity::class.java.getDeclaredField("cloudflareSetup")
                .apply { isAccessible = true }.get(activity) as PhoneCloudflareSetup
            for ((name, value) in listOf("prepared" to prepared, "journal" to journal, "phase" to PhoneCloudflareSetup.Phase.READY)) {
                PhoneCloudflareSetup::class.java.getDeclaredField(name).apply { isAccessible = true }.set(setup, value)
            }
            PhoneCloudflareSetup::class.java.getDeclaredMethod("refresh").apply { isAccessible = true }.invoke(setup)
            assertSame(prepared, PhoneActivity::class.java.getDeclaredField("cloudflarePrepared")
                .apply { isAccessible = true }.get(activity))
            assertPending()
            clickSettings(activity, away)
            if (away == R.string.rc_tunnel_local) {
                clickSettings(activity, R.string.rc_client_token_regenerate)
                val draft = PhoneActivity::class.java.getDeclaredField("clientTokenDraft")
                    .apply { isAccessible = true }.get(activity) as ClientTokenDraft
                expectedBearer = checkNotNull(draft.rotation).bearer
                assertTrue(expectedBearer != clientBearer)
            }
            if (returnToNamed) clickSettings(activity, R.string.rc_cloudflare_mode_named)
            clickSettings(activity, R.string.rc_settings_apply)
            awaitSettings("Apply completed and returned Home") {
                viewAction(activity, R.string.rc_settings_title)?.isEnabled == true &&
                    viewAction(activity, R.string.rc_settings_apply) == null
            }
            val expectedProvider = when (away) {
                R.string.rc_tunnel_chatgpt -> TunnelProvider.CHATGPT
                R.string.rc_tunnel_local -> TunnelProvider.LOCAL
                else -> TunnelProvider.CLOUDFLARE
            }
            assertEquals(expectedProvider, PhoneTunnel.provider(context))
            assertEquals(if (away == R.string.rc_cloudflare_mode_quick && !returnToNamed) CloudflareConnectionMode.QUICK
                else CloudflareConnectionMode.NAMED, store.cloudflareMode())
            if (returnToNamed) {
                assertTrue(store.cloudflareTokenForExport() == token)
                assertEquals(origin, store.cloudflareOAuthForExport()?.config?.publicOrigin)
                assertTrue(CloudflareSetupJournalStore.history(context).single().committed)
            } else {
                assertTrue("Apply on another route overwrote the saved Named connector", store.cloudflareTokenForExport() == oldConnector)
                assertTrue("Saved Named origin, owner and generation must remain intact", previousOAuthBytes.contentEquals(oauthRecord.readBytes()))
                assertPending()
            }
            assertTrue("Local client credential did not match the applied route", readBearer() == expectedBearer)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun awaitSettings(label: String, ready: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            if (ready()) return
            Thread.sleep(10)
        }
        fail(label)
    }

    private fun viewAction(activity: PhoneActivity, label: Int): View? {
        val wanted = activity.getString(label)
        fun find(view: View): View? {
            if (!view.isShown) return null
            if (view.isClickable) {
                val node = view.createAccessibilityNodeInfo() ?: AccessibilityNodeInfo(view).also(view::onInitializeAccessibilityNodeInfo)
                if (node.text?.toString() == wanted || node.contentDescription?.toString() == wanted) return view
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        return find(activity.window.decorView)
    }

    private fun clickSettings(activity: PhoneActivity, label: Int) {
        val view = checkNotNull(viewAction(activity, label)) { activity.getString(label) }
        view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        val bounds = Rect()
        assertTrue("Visible action ${activity.getString(label)} at ${view.width}x${view.height}", view.getGlobalVisibleRect(bounds) && !bounds.isEmpty)
        assertNotNull(view.createAccessibilityNodeInfo())
        assertTrue(view.hasWindowFocus() && view.isEnabled)
        assertTrue(view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
    }

    @Test fun unchangedExistingConnectionAcknowledgesWithoutRewritingAndRepeatedApplyIsIdempotent() {
        val connector = connectorRecord.readBytes()
        val oauth = oauthRecord.readBytes()
        repeat(2) {
            assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
            assertTrue(CloudflareSetupJournalStore.history(context).single().committed)
            assertArrayEquals(connector, connectorRecord.readBytes())
            assertArrayEquals(oauth, oauthRecord.readBytes())
        }
    }

    @Test fun successfullyAbsentLegacyModeAcknowledgesWithoutMaterializingAPreference() {
        assertTrue(preferences.edit().remove("cloudflareMode").commit())
        assertTrue(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertTrue(journal.snapshot()!!.committed)
        assertFalse(preferences.contains("cloudflareMode"))
    }

    @Test fun groupedRotationCommitsBothSecretsAndGenerationOrRestoresAllThree() {
        val controllers = RememberedControllerStore(context)
        fun local() = (controllers.readLocalClientCredential() as RememberedControllerRead.Ready).value
        fun stored() = checkNotNull(TunnelConfigStore(context).cloudflareOAuthForExport())
        val previous = stored()
        val profileBefore = local().profile.id
        val connectorBefore = connectorRecord.readBytes()
        val pair = CloudflareFallbackCredentials.generate()
        val oauth = checkNotNull(CloudflareOAuthConfig.fromFields(origin, pair.ownerKey))
        val rotation = ClientTokenRotation(pair.clientBearer, profileBefore)
        assertEquals(clientBearer, local().bearer)
        assertEquals(previous.generation, stored().generation)

        // The history validation runs after both credential writes in the actual transaction.
        fun apply(history: Int? = null) = persistPhoneSettings(context, theme = null, provider = null,
            chatGpt = null, cloudflare = token, integrations = emptyMap(), clientTokenRotation = rotation,
            cloudflareOAuth = oauth, historyLimit = history)
        assertThrows(IllegalArgumentException::class.java) { apply(-1) }
        assertEquals(clientBearer, local().bearer)
        assertEquals(profileBefore, local().profile.id)
        assertEquals(previous.config.ownerKey, stored().config.ownerKey)
        assertEquals(previous.generation, stored().generation)
        assertEquals(previous.fallbackClientId, stored().fallbackClientId)
        assertArrayEquals(connectorBefore, connectorRecord.readBytes())
        assertFalse(pendingSettingsImport(context).exists())

        apply()
        assertEquals(pair.clientBearer, local().bearer)
        assertNotEquals(profileBefore, local().profile.id)
        assertEquals(pair.ownerKey, stored().config.ownerKey)
        assertEquals(origin, stored().config.publicOrigin)
        assertArrayEquals(connectorBefore, connectorRecord.readBytes())
        val committedGeneration = stored().generation
        val committedClientId = stored().fallbackClientId
        assertNotEquals(previous.fallbackClientId, committedClientId)
        assertNotEquals(previous.generation, committedGeneration)
        assertTrue(store.confirmsPreparedNamedSetup(prepared, pair.ownerKey, pair.clientBearer))
        assertFalse(store.confirmsPreparedNamedSetup(prepared, pair.ownerKey, clientBearer))

        persistPhoneSettings(context, theme = null, provider = null, chatGpt = null, cloudflare = token,
            integrations = emptyMap(), clientTokenRotation = null, cloudflareOAuth = oauth)
        assertEquals(committedGeneration, stored().generation)
        assertEquals(committedClientId, stored().fallbackClientId)
        assertEquals(pair.clientBearer, local().bearer)
        assertArrayEquals(connectorBefore, connectorRecord.readBytes())
    }

    @Test fun unknownWrongTypeAndQuickModesCannotUsePresentationFallbackAsProof() {
        for (mode in listOf("unknown", "named", "QUICK")) {
            assertTrue(preferences.edit().putString("cloudflareMode", mode).commit())
            assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        }
        assertTrue(preferences.edit().putInt("cloudflareMode", 1).commit())
        assertEquals(CloudflareConnectionMode.NAMED, store.cloudflareMode())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
    }

    @Test fun providerMustBeExplicitlyStoredCloudflare() {
        for (provider in listOf(null, "CHATGPT", "unknown")) {
            assertTrue(preferences.edit().putString("provider", provider).commit())
            assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        }
        assertTrue(preferences.edit().putInt("provider", 1).commit())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
    }

    @Test fun eachCredentialMismatchLeavesReceiptPending() {
        assertTrue(store.saveCloudflare("different-synthetic-connector"))
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        persistMatching()
        store.saveCloudflareOAuth(checkNotNull(CloudflareOAuthConfig.fromFields("https://other.example.invalid", ownerKey)))
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        persistMatching()
        assertFalse(store.confirmsPreparedNamedSetup(prepared, "z".repeat(40), clientBearer))
        store.saveCloudflareOAuth(checkNotNull(CloudflareOAuthConfig.fromFields(origin, "z".repeat(40))))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
    }

    @Test fun missingMalformedAndCoercedCredentialRecordsCannotAcknowledge() {
        val valid = oauthRecord.readBytes()
        assertTrue(oauthRecord.delete())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        oauthRecord.writeText("not a record")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        for ((field, value) in listOf("schema" to "1", "schema" to 1.5, "ownerKey" to 123, "generation" to "invalid")) {
            oauthRecord.writeText(JSONObject(valid.toString(Charsets.UTF_8)).put(field, value).toString())
            assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        }
        oauthRecord.writeBytes(valid)
        assertTrue(connectorRecord.delete())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        connectorRecord.writeText("invalid token with spaces")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
    }

    @Test fun lockedUnavailableAndThrowingPreferenceReadsCannotAcknowledge() {
        val manager = context.getSystemService(UserManager::class.java)
        shadowOf(manager).setUserUnlocked(false)
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        shadowOf(manager).setUserUnlocked(true)
        val unavailable = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = if (name == Context.USER_SERVICE) null else super.getSystemService(name)
        }
        assertFalse(TunnelConfigStore(unavailable).confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        val throwingDevice = object : ContextWrapper(deviceStorage(context)) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = throw IOException("synthetic read failure")
        }
        val throwing = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun createDeviceProtectedStorageContext(): Context = throwingDevice
        }
        val throwingStore = TunnelConfigStore(throwing)
        assertEquals(CloudflareConnectionMode.NAMED, throwingStore.cloudflareMode())
        assertFalse(throwingStore.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge(throwingStore) }))
        assertPending()
    }

    @Test fun pendingImportOrRecoveryMarkerPreventsJoiningPartiallyAppliedRecords() {
        val pending = pendingSettingsImport(context)
        assertTrue(pending.mkdir())
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        File(pending, "rollback").writeText("pending")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertPending()
        assertTrue(pending.deleteRecursively())
        recoveryMarker.writeText("CLOUDFLARE")
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertTrue(recoveryMarker.delete())
        assertTrue(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
    }

    @Test fun failedActualCredentialWriteSkipsReadbackAndAcknowledgement() {
        val blocked = File(connectorRecord.path + ".new")
        assertTrue(blocked.mkdir())
        val original = connectorRecord.readBytes()
        var acknowledged = false
        assertFalse(applyPhoneSettingsAndAcknowledge(commit = {
            check(store.saveCloudflare("replacement-synthetic-token"))
        }, acknowledge = { acknowledged = true; acknowledge() }))
        assertFalse(acknowledged)
        assertArrayEquals(original, connectorRecord.readBytes())
        assertPending()
    }

    @Test fun successfulActualCredentialWriteIsReadBeforeAcknowledgement() {
        assertTrue(store.saveCloudflare("previous-synthetic-token"))
        assertFalse(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {
            check(store.saveCloudflare(token))
        }, acknowledge = { acknowledge() }))
        assertEquals(token, store.cloudflareTokenForExport())
        assertTrue(journal.snapshot()!!.committed)
    }

    @Test fun failedJournalWriteDoesNotUndoSuccessfulSaveAndCanBeRetried() {
        val blocked = File(journalDirectory, "journal.new")
        assertTrue(blocked.mkdir())
        File(blocked, "keep-directory").writeText("synthetic write failure")
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = { persistMatching() }, acknowledge = { acknowledge() }))
        assertTrue(store.confirmsPreparedNamedSetup(prepared, ownerKey, clientBearer))
        assertPending()
        assertTrue(blocked.deleteRecursively())
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = {}, acknowledge = { acknowledge() }))
        assertTrue(journal.snapshot()!!.committed)
    }

    @Test fun ordinarySaveNeedsNoSetupReceipt() {
        var committed = false
        assertTrue(applyPhoneSettingsAndAcknowledge(commit = { committed = true }))
        assertTrue(committed)
        assertFalse(applyPhoneSettingsAndAcknowledge(commit = { throw IOException("synthetic commit failure") }))
        assertPending()
    }
}
