package dev.aicore.app.phone.mcp

import java.util.concurrent.CompletableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

/** Exercises the production completion boundary with the real Binder dispatch/await helper. */
class AndroidMcpPostCallAdmissionTest {
    @Test fun successfulMutationThenLostFinalAdmissionHasUnknownOutcomeWithoutReplay() {
        for (admissionFailure in finalAdmissionFailures()) {
            val reply = CompletableFuture<String>()
            var mutations = 0
            var finalChecks = 0

            val failure = assertThrows(AndroidMcpException::class.java) {
                completeAndroidMcpRouteOperation(
                    unknownOnFinalAdmissionFailure = true,
                    operation = {
                        AndroidMcpBinder.dispatchAndAwait(reply, { send -> send() }, unknownAfterDispatch = true) {
                            mutations++
                            reply.complete("mutation completed")
                        }
                    },
                    finalAdmission = { finalChecks++; throw admissionFailure },
                )
            }

            assertEquals("provider_outcome_unknown", failure.code)
            assertEquals("The mutation must execute exactly once", 1, mutations)
            assertEquals(1, finalChecks)
        }
    }

    @Test fun readOnlyCompletionPreservesTheExactFinalAdmissionFailure() {
        for (admissionFailure in finalAdmissionFailures()) {
            val reply = CompletableFuture<String>()
            var reads = 0
            var finalChecks = 0

            val failure = assertThrows(Exception::class.java) {
                completeAndroidMcpRouteOperation(
                    unknownOnFinalAdmissionFailure = false,
                    operation = {
                        AndroidMcpBinder.dispatchAndAwait(reply, { send -> send() }, unknownAfterDispatch = false) {
                            reads++
                            reply.complete("tools list")
                        }
                    },
                    finalAdmission = { finalChecks++; throw admissionFailure },
                )
            }

            assertSame(admissionFailure, failure)
            assertEquals(1, reads)
            assertEquals(1, finalChecks)
        }
    }

    @Test fun operationFailuresAreNotReclassifiedAndSkipFinalAdmission() {
        val failures = finalAdmissionFailures() + listOf(
            AndroidMcpException("provider_denied"),
            AndroidMcpException("provider_protocol_error"),
            AndroidMcpException("provider_rejected"),
            AndroidMcpException("provider_outcome_unknown"),
        )
        for (mutating in listOf(false, true)) for (operationFailure in failures) {
            var operations = 0
            var finalChecks = 0

            val failure = assertThrows(Exception::class.java) {
                completeAndroidMcpRouteOperation(
                    unknownOnFinalAdmissionFailure = mutating,
                    operation = { operations++; throw operationFailure },
                    finalAdmission = { finalChecks++ },
                )
            }

            assertSame(operationFailure, failure)
            assertEquals(1, operations)
            assertEquals(0, finalChecks)
        }
    }

    @Test fun toolsCallAdmissionFailureBeforeDispatchDoesNotSendOrBecomeUnknown() {
        val denied = AndroidMcpException("provider_changed")
        val reply = CompletableFuture<String>()
        var mutations = 0
        var finalChecks = 0

        val failure = assertThrows(AndroidMcpException::class.java) {
            completeAndroidMcpRouteOperation(
                unknownOnFinalAdmissionFailure = true,
                operation = {
                    AndroidMcpBinder.dispatchAndAwait(reply, { throw denied }, unknownAfterDispatch = true) {
                        mutations++
                        reply.complete("must not execute")
                    }
                },
                finalAdmission = { finalChecks++ },
            )
        }

        assertSame(denied, failure)
        assertEquals(0, mutations)
        assertEquals(0, finalChecks)
    }

    @Test fun successfulCompletionReturnsOriginalReplyAndRunsBothStagesOnce() {
        for (mutating in listOf(false, true)) {
            val originalReply = Any()
            var operations = 0
            var finalChecks = 0

            val result = completeAndroidMcpRouteOperation(
                unknownOnFinalAdmissionFailure = mutating,
                operation = { operations++; originalReply },
                finalAdmission = { finalChecks++ },
            )

            assertSame(originalReply, result)
            assertEquals(1, operations)
            assertEquals(1, finalChecks)
        }
    }

    private fun finalAdmissionFailures(): List<Exception> = listOf(
        AndroidMcpException("provider_changed"),
        AndroidMcpException("provider_unavailable"),
        AndroidMcpException("provider_disabled"),
        AndroidMcpException("provider_forbidden"),
        RuntimeException("Final verification failed"),
        SecurityException("Final verification denied"),
    )
}
