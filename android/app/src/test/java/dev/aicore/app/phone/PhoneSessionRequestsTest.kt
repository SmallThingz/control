package dev.aicore.app.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSessionRequestsTest {
    private val activity = Any()
    private val ownership = PhoneSessionOwnership<Any>().apply {
        check(attach(activity))
        check(transferTo(Any()))
    }
    private val transportQueue = ArrayDeque<() -> Unit>()
    private val ownerQueue = ArrayDeque<() -> Unit>()
    private val terminalReceipts = mutableListOf<String>()
    private var shellStarts = 0
    private var claimAttempts = 0
    private var shellCompletion: ((String) -> Unit)? = null
    private val requests = PhoneSessionRequests(
        queueTransport = { transportQueue.addLast(it) },
        queueOwner = { ownerQueue.addLast(it) },
        active = { ownership.isActive },
        admitted = { ownership.presentation != null || ownership.service != null },
        admissionLost = { throw AssertionError("The fixture has a promoted service") },
    )

    @Test fun stopWhileClaimReplyIsDelayedPreventsShellDispatch() {
        requestClaim()
        transportQueue.removeFirst().invoke()
        assertEquals(1, claimAttempts)
        assertEquals(1, ownerQueue.size)
        assertEquals(0, shellStarts)

        assertTrue(ownership.revoke())
        ownerQueue.removeFirst().invoke()

        assertEquals(0, shellStarts)
        assertTrue(transportQueue.isEmpty())
        assertTrue(terminalReceipts.isEmpty())
    }

    @Test fun shellCompletionAcrossActivityDetachProducesOneTerminalReceipt() {
        requestClaim()
        transportQueue.removeFirst().invoke()
        ownerQueue.removeFirst().invoke()
        assertEquals(1, shellStarts)

        assertTrue(ownership.detach(activity))
        val finish = requireNotNull(shellCompletion)
        finish("completed")
        finish("completed")
        assertEquals(1, transportQueue.size)
        transportQueue.removeFirst().invoke()
        ownerQueue.removeFirst().invoke()

        assertEquals(listOf("completed"), terminalReceipts)
        assertEquals(1, claimAttempts)
        assertEquals(1, shellStarts)
        assertTrue(transportQueue.isEmpty())
    }

    private fun requestClaim() {
        requests.submit({
            claimAttempts++
            "granted"
        }) { claim ->
            assertEquals("granted", claim.getOrThrow())
            shellStarts++
            shellCompletion = requests.finishOnce { outcome ->
                requests.submit({ terminalReceipts += outcome }) { it.getOrThrow() }
            }
        }
    }
}
