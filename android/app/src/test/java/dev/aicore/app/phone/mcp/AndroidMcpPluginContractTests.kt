package dev.aicore.app.phone.mcp

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the production inactive partition with the real opt-in/route registry.
 * The supplied authorized list represents the client's completed provider-access checks;
 * these JVM tests do not simulate PackageManager, Binder, consent UI, or wire serialization.
 */
class AndroidMcpPluginContractTest {
    @Test fun legacyMetadataConstructorsKeepMissingDescriptionsEmpty() {
        val registry = Registry()
        val provider = provider("legacy", enabled = true)
        val authorized = registry.authorize(provider)

        assertEquals("", AndroidMcpProvider(provider.id, provider.packageName, provider.label, true).description)
        assertEquals("", AndroidMcpIntegration(provider.id, provider.label, authorized.route.identity).description)
        assertEquals("", AndroidMcpAuthorizedProvider(provider.id, provider.label, authorized.route).description)
    }

    @Test fun localOptInIsNotEnoughToExcludeAnInstalledProviderFromInactiveDiscovery() {
        val registry = Registry()
        val granted = provider("granted", enabled = true, description = "Available tools")
        val denied = provider("denied", enabled = true, description = "Connection needs approval")
        val disabled = provider("disabled", enabled = false, description = "https://example.com/ is data")
        val active = registry.authorize(granted)
        registry.optIn(denied)
        val writesBeforeDiscovery = registry.writes

        val inactive = inactiveAndroidMcpProviders(
            listOf(disabled, granted, denied), listOf(active), registry.state::isCurrent, { true },
        )

        assertRows(listOf(disabled, denied), inactive)
        assertTrue(registry.state.isEnabled(denied.id, identity(denied)))
        assertFalse(registry.state.isEnabled(disabled.id, identity(disabled)))
        assertNull(registry.state.capture(disabled.id))
        assertEquals(writesBeforeDiscovery, registry.writes)
        assertTrue(inactive.none { it.id == active.id })
    }

    @Test fun revokedAuthorizationReturnsFreshInstalledMetadataWithoutRevivingItsRoute() {
        val registry = Registry()
        val provider = provider("revoked", enabled = true, description = "Old metadata")
        val authorized = registry.authorize(provider)
        assertTrue(registry.state.disable(provider.id))
        val current = provider.copy(enabled = false, label = "Current label", description = "Current description")
        val writesBeforeDiscovery = registry.writes

        val inactive = inactiveAndroidMcpProviders(
            listOf(current), listOf(authorized), registry.state::isCurrent, { true },
        )

        assertRows(listOf(current), inactive)
        assertEquals(writesBeforeDiscovery, registry.writes)
        assertNull(registry.state.lookup(provider.id, authorized.routeRef))
        var dispatched = false
        val failure = assertThrows(AndroidMcpException::class.java) {
            registry.state.dispatch(authorized.route) { dispatched = true }
        }
        assertEquals("provider_disabled", failure.code)
        assertFalse(dispatched)
    }

    @Test fun reenabledProviderNeedsItsNewRouteEvenWhenTheInstallationIsUnchanged() {
        val registry = Registry()
        val provider = provider("reenabled", enabled = true)
        val retired = registry.authorize(provider)
        assertTrue(registry.state.disable(provider.id))
        val current = registry.authorize(provider)
        assertNotEquals(retired.routeRef, current.routeRef)

        assertRows(listOf(provider), inactiveAndroidMcpProviders(
            listOf(provider), listOf(retired), registry.state::isCurrent, { true },
        ))
        assertTrue(inactiveAndroidMcpProviders(
            listOf(provider), listOf(current), registry.state::isCurrent, { true },
        ).isEmpty())
        assertNull(registry.state.lookup(provider.id, retired.routeRef))
    }

    @Test fun installationAwarePredicateOverridesAStillCurrentLocalRegistryRoute() {
        val registry = Registry()
        val old = provider("replaced", enabled = true)
        val authorized = registry.authorize(old)
        val replacement = old.copy(enabled = false, description = "Metadata from a different installation")
        val installedIdentity = identity(old) + ":replacement"
        // The registry alone does not know PackageManager's installation identity.
        assertTrue(registry.state.isCurrent(authorized.route))

        val inactive = inactiveAndroidMcpProviders(
            listOf(replacement), listOf(authorized),
            isCurrent = { route -> registry.state.isCurrent(route) && route.identity == installedIdentity },
            isAllowed = { true },
        )

        assertRows(listOf(replacement), inactive)
    }

    @Test fun removedProvidersAreNotReintroducedByAnOlderAuthorizedSnapshot() {
        val registry = Registry()
        val removed = provider("removed", enabled = true)
        val remaining = provider("remaining", enabled = false)
        val oldAuthorization = registry.authorize(removed)

        val inactive = inactiveAndroidMcpProviders(
            listOf(remaining), listOf(oldAuthorization), registry.state::isCurrent, { true },
        )

        assertRows(listOf(remaining), inactive)
        assertTrue(inactive.none { it.id == removed.id })
    }

    @Test fun rejectedAdmissionDoesNotProbeRoutesOrReturnMetadata() {
        val registry = Registry()
        val provider = provider("admission", enabled = true)
        val authorized = registry.authorize(provider)
        var probed = false

        val failure = assertThrows(AndroidMcpException::class.java) {
            inactiveAndroidMcpProviders(
                listOf(provider), listOf(authorized),
                isCurrent = { probed = true; registry.state.isCurrent(it) },
                isAllowed = { false },
            )
        }

        assertEquals("provider_forbidden", failure.code)
        assertFalse(probed)
        assertTrue(registry.state.isCurrent(authorized.route))
    }

    @Test fun admissionLostDuringClassificationRejectsTheWholeResult() {
        val registry = Registry()
        val provider = provider("active", enabled = true)
        val disabled = provider("disabled", enabled = false)
        val authorized = registry.authorize(provider)
        val allowed = AtomicBoolean(true)
        val writesBeforeDiscovery = registry.writes

        val failure = assertThrows(AndroidMcpException::class.java) {
            inactiveAndroidMcpProviders(
                listOf(provider, disabled), listOf(authorized),
                isCurrent = { route -> allowed.set(false); registry.state.isCurrent(route) },
                isAllowed = allowed::get,
            )
        }

        assertEquals("provider_forbidden", failure.code)
        assertEquals(writesBeforeDiscovery, registry.writes)
        assertNull(registry.state.capture(disabled.id))
    }

    @Test fun forbiddenRouteCheckIsNotDowngradedToAnInactiveRow() {
        val registry = Registry()
        val provider = provider("forbidden", enabled = true)
        val authorized = registry.authorize(provider)
        val denial = AndroidMcpException("provider_forbidden")

        val failure = assertThrows(AndroidMcpException::class.java) {
            inactiveAndroidMcpProviders(
                listOf(provider), listOf(authorized), isCurrent = { throw denial }, isAllowed = { true },
            )
        }

        assertSame(denial, failure)
    }

    @Test fun cancelledConnectionRequestCannotEnableOrHideAnInactiveProvider() {
        val registry = Registry()
        val provider = provider("pending", enabled = false)
        val pending = registry.state.beginEnable(provider.id, identity(provider))

        assertRows(listOf(provider), inactiveAndroidMcpProviders(
            listOf(provider), emptyList(), registry.state::isCurrent, { true },
        ))
        assertEquals(0, registry.writes)
        assertNull(registry.state.capture(provider.id))
        registry.state.cancelEnable(pending)
        val failure = assertThrows(AndroidMcpException::class.java) { registry.state.completeEnable(pending) }
        assertEquals("provider_disabled", failure.code)
        assertEquals(0, registry.writes)
        assertFalse(registry.state.isEnabled(provider.id, identity(provider)))
        assertNull(registry.state.capture(provider.id))
    }

    @Test fun settingsWithdrawalInvalidatesOnlyTheAffectedProviderBeforePublication() {
        val registry = Registry()
        val withdrawn = provider("withdrawn", enabled = true)
        val retained = provider("retained", enabled = true)
        val former = registry.authorize(withdrawn)
        val current = registry.authorize(retained)
        registry.state.withSettingsOptInTransaction {
            registry.saved.remove(withdrawn.id)
            registry.state.settingsOptInsChanged(setOf(withdrawn.id))
        }
        val installed = withdrawn.copy(enabled = false)

        assertRows(listOf(installed), inactiveAndroidMcpProviders(
            listOf(installed, retained), listOf(former, current), registry.state::isCurrent, { true },
        ))
        assertNull(registry.state.lookup(withdrawn.id, former.routeRef))
        assertSame(current.route, registry.state.lookup(retained.id, current.routeRef))
    }

    @Test fun cachedAuthorizationFromAnEarlierClientLifetimeCannotSuppressInactiveMetadata() {
        val saved = mutableMapOf<String, String>()
        val provider = provider("restart", enabled = true)
        val firstClient = Registry(saved)
        val old = firstClient.authorize(provider)
        val restartedClient = Registry(saved, initialReference = 100)
        assertTrue(restartedClient.state.isEnabled(provider.id, identity(provider)))

        assertRows(listOf(provider), inactiveAndroidMcpProviders(
            listOf(provider), listOf(old), restartedClient.state::isCurrent, { true },
        ))
        val newRoute = requireNotNull(restartedClient.state.capture(provider.id))
        assertNotEquals(old.routeRef, newRoute.reference)
        assertNull(restartedClient.state.lookup(provider.id, old.routeRef))
    }

    private fun assertRows(expected: List<AndroidMcpProvider>, actual: List<AndroidMcpProvider>) {
        assertEquals(expected.size, actual.size)
        assertEquals(expected.associateBy { it.id }, actual.associateBy { it.id })
    }

    private fun provider(name: String, enabled: Boolean, description: String = "") = AndroidMcpProvider(
        id = "example.$name/example.$name.McpService",
        packageName = "example.$name",
        label = "Provider $name",
        enabled = enabled,
        description = description,
    )

    private fun identity(provider: AndroidMcpProvider) = "uid:installation:signer:${provider.id}"

    private inner class Registry(
        val saved: MutableMap<String, String> = mutableMapOf(),
        initialReference: Int = 0,
    ) {
        var writes = 0
            private set
        private var reference = initialReference
        val state = AndroidMcpState(
            load = saved::get,
            save = { id, value ->
                writes++
                if (value == null) saved.remove(id) else saved[id] = value
                true
            },
            newReference = { (++reference).toString(16).padStart(32, '0') },
        )

        fun optIn(provider: AndroidMcpProvider) {
            assertTrue(state.completeEnable(state.beginEnable(provider.id, identity(provider))))
        }

        fun authorize(provider: AndroidMcpProvider): AndroidMcpAuthorizedProvider {
            optIn(provider)
            return AndroidMcpAuthorizedProvider(provider.id, provider.label,
                requireNotNull(state.capture(provider.id)), provider.description)
        }
    }
}

/** Tests the production remote query loop, not Android binding or PackageManager behavior. */
class AndroidMcpPluginQueryBudgetTest {
    @Test fun activeQueryReturnsWithoutStartingBlockedThirtyThirdProvider() {
        val registry = Registry()
        val providers = (1..33).map(::provider)
        val authorized = providers.associate { it.id to registry.authorize(it) }
        val blocked = BlockingAccess()
        val queried = mutableListOf<String>()

        withQuery({
            queryRemoteAndroidMcpProviders(providers, { true }) { provider ->
                queried.add(provider.id)
                if (provider == providers.last()) blocked.await()
                authorized.getValue(provider.id).takeIf { registry.state.isCurrent(it.route) }
            }
        }) { result ->
            assertEquals(providers.take(32).map { it.id }, result.get(5, TimeUnit.SECONDS).map { it.id })
            assertEquals(providers.take(32).map { it.id }, queried)
            assertFalse(blocked.entered())
        }
    }

    @Test fun activeQueryCountsAuthorizedResultsRatherThanDeniedInstallations() {
        val registry = Registry()
        val denied = (1..3).map(::provider)
        val granted = (4..35).map(::provider)
        val tail = provider(36)
        // All are locally opted in; only the granted rows represent successful provider access checks.
        denied.forEach(registry::authorize)
        val authorized = granted.associate { it.id to registry.authorize(it) }
        val blocked = BlockingAccess()
        val queried = mutableListOf<String>()

        withQuery({
            queryRemoteAndroidMcpProviders(denied + granted + tail, { true }) { provider ->
                queried.add(provider.id)
                if (provider == tail) blocked.await()
                authorized[provider.id]?.takeIf { registry.state.isCurrent(it.route) }
            }
        }) { result ->
            assertEquals(granted.map { it.id }, result.get(5, TimeUnit.SECONDS).map { it.id })
            assertEquals((denied + granted).map { it.id }, queried)
            assertFalse(blocked.entered())
        }
    }

    @Test fun inactiveQueryReturnsWithoutStartingBlockedThirtyThirdProvider() {
        val registry = Registry()
        val providers = (1..33).map(::provider)
        // Local opt-in with denied access must still count as an inactive result.
        providers.forEach(registry::authorize)
        val blocked = BlockingAccess()

        withQuery({
            queryRemoteAndroidMcpProviders(providers, { true }) { provider ->
                if (provider == providers.last()) blocked.await()
                inactiveAndroidMcpProviders(listOf(provider), emptyList(), registry.state::isCurrent, { true })
                    .singleOrNull()
            }
        }) { result ->
            assertEquals(providers.take(32), result.get(5, TimeUnit.SECONDS))
            assertFalse(blocked.entered())
        }
    }

    @Test fun inactiveQueryDoesNotMistakeUnqueriedAuthorizedProvidersForInactive() {
        val registry = Registry()
        val granted = (1..33).map(::provider)
        val denied = (34..65).map(::provider)
        val tail = provider(66)
        val authorized = granted.associate { it.id to registry.authorize(it) }
        denied.forEach(registry::authorize)
        val queried = mutableListOf<String>()
        val blocked = BlockingAccess()

        withQuery({
            queryRemoteAndroidMcpProviders(granted + denied + tail, { true }) { provider ->
                queried.add(provider.id)
                if (provider == tail) blocked.await()
                inactiveAndroidMcpProviders(listOf(provider), listOfNotNull(authorized[provider.id]),
                    registry.state::isCurrent, { true }).singleOrNull()
            }
        }) { result ->
            assertEquals(denied, result.get(5, TimeUnit.SECONDS))
            assertEquals((granted + denied).map { it.id }, queried)
            assertFalse(blocked.entered())
        }
    }

    @Test fun inactiveQueryMustWaitForAccessClassificationBeforeCountingItsLastResult() {
        val registry = Registry()
        val inactive = (1..31).map { provider(it).copy(enabled = false) }
        val pending = provider(32)
        registry.authorize(pending)
        val blocked = BlockingAccess()

        withQuery({
            queryRemoteAndroidMcpProviders(inactive + pending, { true }) { provider ->
                if (provider == pending) blocked.await()
                // A denied access response is available only after the pending provider is released.
                inactiveAndroidMcpProviders(listOf(provider), emptyList(), registry.state::isCurrent, { true })
                    .singleOrNull()
            }
        }) { result ->
            assertTrue("The access check must run before the provider can be classified", blocked.awaitEntry())
            assertFalse("No inactive result may be invented while access is pending", result.isDone)
            blocked.release()
            assertEquals(inactive + pending, result.get(5, TimeUnit.SECONDS))
        }
    }

    @Test fun providersExcludedByClassificationDoNotConsumeOutputSlots() {
        val unavailable = (1..40).map(::provider)
        val eligible = (41..72).map(::provider)
        val queried = mutableListOf<String>()

        val result = queryRemoteAndroidMcpProviders(unavailable + eligible, { true }) { provider ->
            queried.add(provider.id)
            provider.takeIf { it in eligible }
        }

        assertEquals(eligible, result)
        assertEquals((unavailable + eligible).map { it.id }, queried)
    }

    @Test fun admissionRejectionDoesNotInspectEvenTheFirstInstallation() {
        var inspected = false
        val installed = Iterable<AndroidMcpProvider> {
            inspected = true
            listOf(provider(1)).iterator()
        }

        val failure = assertThrows(AndroidMcpException::class.java) {
            queryRemoteAndroidMcpProviders(installed, { false }) { it }
        }

        assertEquals("provider_forbidden", failure.code)
        assertFalse(inspected)
    }

    @Test fun admissionLossDuringThirtySecondClassificationRejectsTheEntireResult() {
        val providers = (1..33).map(::provider)
        val allowed = AtomicBoolean(true)
        val queried = mutableListOf<String>()

        val failure = assertThrows(AndroidMcpException::class.java) {
            queryRemoteAndroidMcpProviders(providers, allowed::get) { provider ->
                queried.add(provider.id)
                if (provider == providers[31]) allowed.set(false)
                provider
            }
        }

        assertEquals("provider_forbidden", failure.code)
        assertEquals(providers.take(32).map { it.id }, queried)
    }

    @Test fun classificationFailureIsNotSilentlySkippedToFillTheBudget() {
        val denied = AndroidMcpException("provider_forbidden")
        val failure = assertThrows(AndroidMcpException::class.java) {
            queryRemoteAndroidMcpProviders(listOf(provider(1)), { true }) { throw denied }
        }
        assertSame(denied, failure)
    }

    @Test fun freshSnapshotDropsProviderRemovedDuringALaterProvidersAccessCheck() {
        val registry = Registry()
        val first = provider(1)
        val later = provider(2)
        val authorized = listOf(first, later).associate { it.id to registry.authorize(it) }
        val installed = authorized.mapValues { it.value.route.identity }.toMutableMap()

        val selected = queryRemoteAndroidMcpProviders(listOf(first, later), { true }) { provider ->
            if (provider == later) installed.remove(first.id)
            authorized.getValue(provider.id)
        }
        // Package removal has not changed the local opt-in/route registry.
        assertTrue(registry.state.isCurrent(authorized.getValue(first.id).route))
        val published = currentAndroidMcpAuthorizedProviders(
            selected, installed.toMap(), registry.state::isCurrent, { true },
        )

        assertEquals(listOf(authorized.getValue(later.id)), published)
    }

    @Test fun freshSnapshotRejectsReplacementIdentityWithoutIntroducingNewInstallations() {
        val registry = Registry()
        val replaced = registry.authorize(provider(1))
        val retained = registry.authorize(provider(2))
        val newlyInstalled = provider(3)
        val installed = mapOf(
            replaced.id to replaced.route.identity + ":replacement",
            retained.id to retained.route.identity,
            newlyInstalled.id to "not-checked",
        )
        assertTrue(registry.state.isCurrent(replaced.route))

        val published = currentAndroidMcpAuthorizedProviders(
            listOf(replaced, retained), installed, registry.state::isCurrent, { true },
        )

        assertEquals(listOf(retained), published)
        assertSame(retained.route, published.single().route)
    }

    @Test fun freshSnapshotCannotReadmitARouteRevokedAfterTheSnapshot() {
        val registry = Registry()
        val revoked = registry.authorize(provider(1))
        val retained = registry.authorize(provider(2))
        val installed = listOf(revoked, retained).associate { it.id to it.route.identity }
        assertTrue(registry.state.disable(revoked.id))
        val newGeneration = registry.authorize(provider(1))

        val published = currentAndroidMcpAuthorizedProviders(
            listOf(revoked, retained), installed, registry.state::isCurrent, { true },
        )

        assertEquals(listOf(retained), published)
        assertTrue(registry.state.isCurrent(newGeneration.route))
        assertFalse(registry.state.isCurrent(revoked.route))
    }

    @Test fun admissionLossDuringSnapshotRouteChecksRejectsPublication() {
        val registry = Registry()
        val authorized = registry.authorize(provider(1))
        val allowed = AtomicBoolean(true)

        val failure = assertThrows(AndroidMcpException::class.java) {
            currentAndroidMcpAuthorizedProviders(
                listOf(authorized), mapOf(authorized.id to authorized.route.identity),
                isCurrent = { route -> allowed.set(false); registry.state.isCurrent(route) },
                isAllowed = allowed::get,
            )
        }

        assertEquals("provider_forbidden", failure.code)
    }

    private fun provider(index: Int) = AndroidMcpProvider(
        id = "example.p$index/example.p$index.McpService",
        packageName = "example.p$index",
        label = "Provider $index",
        enabled = true,
        description = "Provider metadata $index",
    )

    private class Registry {
        private val saved = mutableMapOf<String, String>()
        private var reference = 0
        val state = AndroidMcpState(
            load = saved::get,
            save = { id, identity ->
                if (identity == null) saved.remove(id) else saved[id] = identity
                true
            },
            newReference = { (++reference).toString(16).padStart(32, '0') },
        )

        fun authorize(provider: AndroidMcpProvider): AndroidMcpAuthorizedProvider {
            val identity = "installed:${provider.id}"
            check(state.completeEnable(state.beginEnable(provider.id, identity)))
            return AndroidMcpAuthorizedProvider(provider.id, provider.label,
                requireNotNull(state.capture(provider.id)), provider.description)
        }
    }

    private class BlockingAccess {
        private val entered = CountDownLatch(1)
        private val release = CountDownLatch(1)
        fun await() {
            entered.countDown()
            release.await()
        }
        fun entered(): Boolean = entered.count == 0L
        fun awaitEntry(): Boolean = entered.await(5, TimeUnit.SECONDS)
        fun release() = release.countDown()
    }

    private fun <T> withQuery(query: () -> T, check: (Future<T>) -> Unit) {
        val executor = Executors.newSingleThreadExecutor { task -> Thread(task).apply { isDaemon = true } }
        try {
            check(executor.submit(Callable(query)))
        } finally {
            executor.shutdownNow()
            assertTrue("Query worker must exit", executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}

class AndroidMcpProtocolTest {
    @Test fun requestUsesThePinnedMcpRevisionAndExplicitClientMetadata() {
        val params = AndroidMcpProtocol.callParams("get_tweak_status", JSONObject())
        val request = JSONObject(AndroidMcpProtocol.request("tools/call", "fixture-1", "0.1.0", params))
        assertEquals("2.0", request.getString("jsonrpc"))
        assertEquals("fixture-1", request.getString("id"))
        assertEquals("tools/call", request.getString("method"))
        assertEquals("get_tweak_status", request.getJSONObject("params").getString("name"))
        val meta = request.getJSONObject("params").getJSONObject("_meta")
        assertEquals("2026-07-28", meta.getString("io.modelcontextprotocol/protocolVersion"))
        assertEquals(0, meta.getJSONObject("io.modelcontextprotocol/clientCapabilities").length())
        assertEquals("control", meta.getJSONObject("io.modelcontextprotocol/clientInfo").getString("name"))
    }

    @Test fun injectorStatusFixturePreservesToolContentWithoutProviderMetadata() {
        val tweaks = JSONArray()
            .put(JSONObject().put("id", "screen_timeout_seconds").put("value", 30).put("management_state", "active"))
            .put(JSONObject().put("id", "touch_haptics").put("value", JSONObject.NULL)
                .put("management_state", "unavailable"))
        val structured = JSONObject().put("tweaks", tweaks)
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", structured.toString()))
        val providerResult = JSONObject()
            .put("resultType", "complete")
            .put("content", content)
            .put("structuredContent", structured)
            .put("isError", false)
            .put("_meta", JSONObject().put("extra", "not in the bridge result"))

        val call = AndroidMcpProtocol.callResult(AndroidMcpProtocol.response(reply(providerResult), "fixture-1"))
        assertEquals("complete", call.getString("resultType"))
        assertEquals(30, call.getJSONObject("structuredContent").getJSONArray("tweaks").getJSONObject(0).getInt("value"))
        assertFalse(call.getBoolean("isError"))
        assertFalse(call.has("_meta"))
    }

    @Test fun acceptsAnyStructuredJsonInACompleteResult() {
        val structured = JSONArray().put(true)
        val providerResult = JSONObject().put("resultType", "complete")
            .put("content", JSONArray()).put("structuredContent", structured)
        val call = AndroidMcpProtocol.callResult(AndroidMcpProtocol.response(reply(providerResult), "fixture-1"))
        assertEquals("complete", call.getString("resultType"))
        assertEquals(true, call.getJSONArray("structuredContent").getBoolean(0))
    }

    @Test fun rejectsUnexpectedIdsAndUnsupportedResultPatterns() {
        val wrongId = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(reply(JSONObject().put("resultType", "complete")), "different-id")
        }
        val missingResultType = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(reply(JSONObject()), "fixture-1")
        }
        val unsupported = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(reply(JSONObject().put("resultType", "input_required")), "fixture-1")
        }
        assertEquals("provider_protocol_error", wrongId.code)
        assertEquals("provider_protocol_error", missingResultType.code)
        assertEquals("provider_protocol_error", unsupported.code)
    }

    @Test fun discoveryAndToolListsRequireCacheHints() {
        val discovery = JSONObject()
            .put("supportedVersions", JSONArray().put("2026-07-28"))
            .put("capabilities", JSONObject().put("tools", JSONObject()))
        val missingTtl = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.requireToolsCapability(discovery.put("cacheScope", "private"))
        }
        assertEquals("provider_protocol_error", missingTtl.code)
        AndroidMcpProtocol.requireToolsCapability(discovery.put("ttlMs", 0))

        val tools = JSONArray().put(JSONObject().put("name", "get_tweak_status")
            .put("inputSchema", JSONObject().put("type", "object")))
        val list = JSONObject().put("tools", tools).put("ttlMs", 0)
        val missingScope = assertThrows(AndroidMcpException::class.java) { AndroidMcpProtocol.toolsResult(list) }
        assertEquals("provider_protocol_error", missingScope.code)

        list.put("cacheScope", "private")
        val fractionalTtl = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.toolsResult(list.put("ttlMs", 1.25))
        }
        assertEquals("provider_protocol_error", fractionalTtl.code)

        val result = AndroidMcpProtocol.toolsResult(list.put("ttlMs", -1).put("nextCursor", "next"))
        assertEquals("get_tweak_status", result.getJSONArray("tools").getJSONObject(0).getString("name"))
        assertEquals("next", result.getString("nextCursor"))
        assertFalse(result.has("ttlMs"))
        assertFalse(result.has("cacheScope"))
    }

    @Test fun toolListsAllowAbsentCursorOrOneTo4096Utf8Bytes() {
        val list = JSONObject().put("tools", JSONArray()).put("ttlMs", 0).put("cacheScope", "private")
        assertFalse(AndroidMcpProtocol.toolsResult(list).has("nextCursor"))

        for (cursor in listOf("x", "x".repeat(4096), "é".repeat(2048),
            "界".repeat(1365) + "a", "😀".repeat(1024))) {
            val result = AndroidMcpProtocol.toolsResult(list.put("nextCursor", cursor))
            assertEquals(cursor, result.getString("nextCursor"))
            assertEquals(0, result.getJSONArray("tools").length())
        }
    }

    @Test fun toolListsRejectEmptyOrOversizedCursorAsProviderProtocolError() {
        val list = JSONObject().put("tools", JSONArray()).put("ttlMs", 0).put("cacheScope", "private")
        for (cursor in listOf("", "x".repeat(4097), "é".repeat(2048) + "a",
            "界".repeat(1365) + "é", "😀".repeat(1024) + "a")) {
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.toolsResult(list.put("nextCursor", cursor))
            }
            assertEquals("provider_protocol_error", failure.code)
        }
    }

    @Test fun jsonRpcErrorsRequireIntegerCodes() {
        for (code in listOf("-32602", "-32602.000", "-3.2602e4")) {
            val signedInteger = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.response(errorReply(code), "fixture-1")
            }
            assertEquals("provider_rejected", signedInteger.code)
        }

        for (code in listOf("-32602.25", "-32602.00000000000000001", "\"-32602\"")) {
            val malformed = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpProtocol.response(errorReply(code), "fixture-1")
            }
            assertEquals("provider_protocol_error", malformed.code)
        }
    }

    @Test fun exactErrorCodeSurvivesAndroidDoubleRoundingAndDecoys() {
        val fraction = "-32602.00000000000000001"
        assertEquals(-32602.0, fraction.toDouble(), 0.0)

        fun replyWithCode(code: String, nestedCode: String): String = """
            {"jsonrpc":"2.0","id":"fixture-1","other":{"error":{"code":$nestedCode}},
             "error":{"data":{"code":$nestedCode},"message":"quoted \"code\": -32602","co\u0064e":$code}}
        """.trimIndent()

        val malformed = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(replyWithCode(fraction, "-32602"), "fixture-1")
        }
        assertEquals("provider_protocol_error", malformed.code)

        val rejected = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(replyWithCode("-32602", fraction), "fixture-1")
        }
        assertEquals("provider_rejected", rejected.code)
    }

    @Test fun deeplyNestedReplyIsRejectedBeforeDecoding() {
        val nesting = "[".repeat(100) + "0" + "]".repeat(100)
        val body = """{"jsonrpc":"2.0","id":"fixture-1","result":{"resultType":"complete","nested":$nesting}}"""
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.response(body, "fixture-1")
        }
        assertEquals("provider_protocol_error", failure.code)
    }

    @Test fun messageCapAppliesToUtf8Bytes() {
        val args = JSONObject().put("text", "é".repeat(33_000))
        val params = AndroidMcpProtocol.callParams("get_tweak_status", args)
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpProtocol.request("tools/call", "fixture-1", "0.1.0", params)
        }
        assertEquals("invalid_request", failure.code)
    }

    private fun errorReply(code: String): String =
        """{"jsonrpc":"2.0","id":"fixture-1","error":{"code":$code,"message":"Test error"}}"""

    private fun reply(result: JSONObject): String = JSONObject()
        .put("jsonrpc", "2.0").put("id", "fixture-1").put("result", result).toString()
}
