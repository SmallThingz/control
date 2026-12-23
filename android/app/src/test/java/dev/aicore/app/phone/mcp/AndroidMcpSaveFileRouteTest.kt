package dev.aicore.app.phone.mcp

import dev.aicore.app.phone.PhoneIntegrationFileAdmission
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpSaveFileRouteTest {
    private val provider = "app.provider/app.provider.Service"
    private var references = 0
    private val optIns = mutableMapOf(provider to "original-install")
    private val state = AndroidMcpState(optIns::get, { id, identity ->
        if (identity == null) optIns.remove(id) else optIns[id] = identity
        true
    }, { "route-${++references}" })
    private var grant = AndroidMcpGrantVersion(1, 0)
    private val route = requireNotNull(state.authorizedRoute(requireNotNull(state.capture(provider)), grant))
    private var providerGranted = true
    private var fileGranted = true
    private var admitted = true

    private fun checkUri() {
        if (!fileGranted) throw AndroidMcpException("provider_denied")
    }

    private fun save(copy: (PhoneIntegrationFileAdmission) -> JSONObject) =
        saveAuthorizedAndroidMcpFile(state, route, { admitted }, {
            assertFalse(Thread.holdsLock(state))
            if (!providerGranted) throw AndroidMcpException("provider_denied")
            grant
        }, ::checkUri, copy)

    @Test fun oneDeniedUriDoesNotRevokeAccessToAnotherFileOrLeakARevokedReceipt() {
        fileGranted = false
        val failure = assertThrows(AndroidMcpException::class.java) { save { checkUri(); JSONObject() } }
        assertEquals("provider_denied", failure.code)
        assertSame(route, state.lookup(provider, route.reference))
        fileGranted = true
        val receipt = save { admission ->
            admission.checkAccess()
            admission.publish { assertTrue(Thread.holdsLock(state)) }
            JSONObject().put("path", "first-file")
        }
        assertTrue(receipt.reportAllowed())
        fileGranted = false
        assertFalse(receipt.reportAllowed())
        assertSame(route, state.lookup(provider, route.reference))
        fileGranted = true
        providerGranted = false
        assertFalse(receipt.reportAllowed())
        assertNull(state.lookup(provider, route.reference))
    }

    @Test fun reissuingAProviderGrantCannotReviveItsPreviousFileRoute() {
        val receipt = save { JSONObject() }
        grant = AndroidMcpGrantVersion(2, 1)
        assertFalse(receipt.reportAllowed())
        assertNull(state.lookup(provider, route.reference))
        val current = requireNotNull(state.authorizedRoute(requireNotNull(state.capture(provider)), grant))
        assertNotEquals(route.reference, current.reference)
        assertNull(state.authorizedRoute(route, grant))
        assertFalse(receipt.reportAllowed())
        assertSame(current, state.lookup(provider, current.reference))
    }

    @Test fun grantChangeDuringCopyAndLocalDisableBeforePublicationBlockTheLink() {
        val failure = assertThrows(AndroidMcpException::class.java) {
            save { admission ->
                grant = AndroidMcpGrantVersion(2, 1)
                admission.checkAccess()
                error("Replacement grant must not reach publication")
            }
        }
        assertEquals("provider_denied", failure.code)
        val current = requireNotNull(state.authorizedRoute(requireNotNull(state.capture(provider)), grant))
        val stopped = assertThrows(AndroidMcpException::class.java) {
            saveAuthorizedAndroidMcpFile(state, current, { true }, { grant }, ::checkUri) { admission ->
                state.disable(provider)
                admission.publish { error("Disabled route must not create a link") }
                JSONObject()
            }
        }
        assertEquals("provider_disabled", stopped.code)
    }

    @Test fun freshDiscoveryRotatesOnlyWhenTheProviderGrantHasChanged() {
        assertSame(route, state.authorizedRoute(route, grant))
        val next = AndroidMcpGrantVersion(2, 1)
        val current = requireNotNull(state.authorizedRoute(route, next))
        assertNotEquals(route.reference, current.reference)
        assertNull(state.authorizedRoute(route, grant))
        assertSame(current, state.authorizedRoute(current, next))
    }
}
