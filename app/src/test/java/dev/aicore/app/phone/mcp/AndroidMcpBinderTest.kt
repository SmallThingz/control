package dev.aicore.app.phone.mcp

import java.util.concurrent.CompletableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMcpBinderTest {
    private val admit: (() -> Unit) -> Unit = { send -> send() }

    @Test
    fun transportFailureAfterMutationLeavesOutcomeUnknown() {
        var mutations = 0
        val reply = CompletableFuture<String>()
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = true) {
                mutations++
                throw SecurityException()
            }
        }

        assertEquals("provider_outcome_unknown", failure.code)
        assertEquals(1, mutations)
        assertTrue(reply.isCancelled)
    }

    @Test
    fun failureBeforeDispatchLeavesProviderUnavailable() {
        var sent = false
        val reply = CompletableFuture<String>()
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpBinder.dispatchAndAwait(reply, { throw SecurityException() }, unknownAfterDispatch = true) {
                sent = true
            }
        }

        assertEquals("provider_unavailable", failure.code)
        assertFalse(sent)
        assertTrue(reply.isCancelled)
    }

    @Test
    fun interruptedWaitAfterMutationLeavesOutcomeUnknown() {
        var mutations = 0
        val reply = CompletableFuture<String>()
        try {
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = true) {
                    mutations++
                    Thread.currentThread().interrupt()
                }
            }

            assertEquals("provider_outcome_unknown", failure.code)
            assertEquals(1, mutations)
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(reply.isCancelled)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun accessOrDiscoveryTransportFailureLeavesProviderUnavailable() {
        val reply = CompletableFuture<String>()
        val failure = assertThrows(AndroidMcpException::class.java) {
            AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = false) {
                throw SecurityException()
            }
        }

        assertEquals("provider_unavailable", failure.code)
        assertTrue(reply.isCancelled)
    }

    @Test
    fun callbackReturnsReply() {
        val reply = CompletableFuture<String>()
        val result = AndroidMcpBinder.dispatchAndAwait(reply, admit, unknownAfterDispatch = true) {
            reply.complete("reply")
        }

        assertEquals("reply", result)
    }
}
