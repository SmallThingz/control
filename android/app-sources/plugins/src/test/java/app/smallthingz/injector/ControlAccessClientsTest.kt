package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Test

class ControlAccessClientsTest {
    @Test fun approvedRowsRequireTheSameCurrentUidPackageAndSigner() {
        val saved = ControlAccess.Caller(12345, "app.example.client", "old-signer")
        val grant = ControlAccess.Client(saved, "Saved name", ControlAccess.Scope.MANAGE)
        fun rows(current: ControlAccess.Caller?) = ControlAccess.activeClients(listOf(grant), { uid ->
            assertEquals(saved.uid, uid)
            current
        }) { caller ->
            assertEquals(saved, caller)
            "Current name"
        }

        assertEquals(listOf(grant.copy(label = "Current name")), rows(saved))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(signer = "new-signer")))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(packageName = "app.example.other")))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(uid = 12346)))
        assertEquals(emptyList<ControlAccess.Client>(), rows(saved.copy(firstInstallTime = 1000L)))
        assertEquals(emptyList<ControlAccess.Client>(), rows(null))
    }
}
