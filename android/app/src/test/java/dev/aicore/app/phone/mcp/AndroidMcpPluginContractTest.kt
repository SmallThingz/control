package dev.aicore.app.phone.mcp

import java.util.concurrent.atomic.AtomicBoolean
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
