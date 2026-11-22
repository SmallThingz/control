package dev.aicore.app.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class PhoneMcpProviderRequestTest {
    @Test fun catalogAndApprovalUseComponentIdentityWithoutAnAuthorizedRoute() {
        val id = "example.provider/example.provider.Service"
        assertSame(PhoneMcpProviderRequest.Discover,
            PhoneMcpProviderRequest.parse(JSONObject().put("op", "discover")))
        val approval = JSONObject().put("op", "request_enable").put("provider", id)
        assertEquals(PhoneMcpProviderRequest.RequestEnable(id), PhoneMcpProviderRequest.parse(approval))
        assertThrows(IllegalArgumentException::class.java) {
            PhoneMcpProviderRequest.parse(approval.put("route_ref", "0".repeat(32)))
        }
    }

    @Test fun approvalDoesNotAcceptAnEmbeddedDecision() {
        val approval = JSONObject().put("op", "request_enable")
            .put("provider", "example.provider/example.provider.Service").put("decision", "accept")
        assertThrows(IllegalArgumentException::class.java) { PhoneMcpProviderRequest.parse(approval) }
    }
}
