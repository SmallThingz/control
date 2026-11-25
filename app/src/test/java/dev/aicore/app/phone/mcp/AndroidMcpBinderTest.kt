package dev.aicore.app.phone.mcp

import android.os.IBinder
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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

    @Test
    fun deathInsideAdmissionPreventsSend() {
        val service = FakeBinder()
        val lifecycle = connect(service)
        val reply = CompletableFuture<String>()
        var sent = false
        try {
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpBinder.dispatchAndAwait(reply, { send ->
                    service.die()
                    send()
                }, unknownAfterDispatch = true, lifecycle = lifecycle) {
                    sent = true
                }
            }
            assertEquals("provider_unavailable", failure.code)
            assertFalse(sent)
            assertTrue(reply.isCancelled)
        } finally {
            lifecycle.close()
        }
        assertEquals(1, service.unlinks.get())
    }

    @Test(timeout = 10_000)
    fun deathCancelsPendingRequestsAndRejectsLateCallbacks() {
        val service = FakeBinder()
        val lifecycle = connect(service)
        val sent = CountDownLatch(2)
        val mutationReply = CompletableFuture<String>()
        val readReply = CompletableFuture<String>()
        try {
            Worker {
                assertThrows(AndroidMcpException::class.java) {
                    AndroidMcpBinder.dispatchAndAwait(mutationReply, admit, true, lifecycle) {
                        sent.countDown()
                    }
                }
            }.use { mutation ->
                Worker {
                    assertThrows(AndroidMcpException::class.java) {
                        AndroidMcpBinder.dispatchAndAwait(readReply, admit, false, lifecycle) {
                            sent.countDown()
                        }
                    }
                }.use { read ->
                    awaitLatch(sent)
                    service.die()
                    assertEquals("provider_outcome_unknown", mutation.await().code)
                    assertEquals("provider_unavailable", read.await().code)
                    assertTrue(mutationReply.isCancelled)
                    assertTrue(readReply.isCancelled)
                    assertFalse(lifecycle.complete(mutationReply, "late mutation"))
                    assertFalse(lifecycle.complete(readReply, "late read"))
                }
            }
        } finally {
            lifecycle.close()
        }
        assertEquals(1, service.unlinks.get())
    }

    @Test
    fun deathAfterCallbackBeforeReturnRejectsReply() {
        for (mutation in listOf(false, true)) {
            val service = FakeBinder()
            val lifecycle = connect(service)
            val reply = CompletableFuture<String>()
            try {
                val failure = assertThrows(AndroidMcpException::class.java) {
                    AndroidMcpBinder.dispatchAndAwait(reply, admit, mutation, lifecycle) {
                        assertTrue(lifecycle.complete(reply, "success"))
                        service.die()
                    }
                }
                assertEquals(failureCode(mutation), failure.code)
                assertFalse(lifecycle.complete(reply, "late"))
            } finally {
                lifecycle.close()
            }
            assertEquals(1, service.unlinks.get())
        }
    }

    @Test
    fun finishAfterDeathRemembersEarlierMutationAcrossSuccessfulReads() {
        for (mutation in listOf(false, true)) {
            val service = FakeBinder()
            val lifecycle = connect(service)
            try {
                for (unknownAfterDispatch in listOf(mutation, false)) {
                    val reply = CompletableFuture<String>()
                    assertEquals("success", AndroidMcpBinder.dispatchAndAwait(
                        reply, admit, unknownAfterDispatch, lifecycle,
                    ) {
                        assertTrue(lifecycle.complete(reply, "success"))
                    })
                }
                service.die()
                val failure = assertThrows(AndroidMcpException::class.java) { lifecycle.finish() }
                assertEquals(failureCode(mutation), failure.code)
            } finally {
                lifecycle.close()
            }
            assertEquals(1, service.unlinks.get())
        }
    }

    @Test(timeout = 10_000)
    fun closeDuringLinkRegistrationUnlinksOnReturnExactlyOnce() {
        val enteredLink = CountDownLatch(1)
        val releaseLink = CountDownLatch(1)
        val service = FakeBinder {
            enteredLink.countDown()
            awaitLatch(releaseLink)
        }
        val lifecycle = AndroidMcpBinder.BindingLifecycle()
        lifecycle.connected(service.binder)
        try {
            Worker {
                assertThrows(AndroidMcpException::class.java) { lifecycle.awaitService() }
            }.use { connecting ->
                try {
                    awaitLatch(enteredLink)
                    Worker { lifecycle.close() }.use { closing -> closing.await() }
                    assertEquals(0, service.unlinks.get())
                    releaseLink.countDown()
                    assertEquals("provider_unavailable", connecting.await().code)
                    assertEquals(1, service.unlinks.get())
                    service.die()
                    lifecycle.close()
                    assertEquals(1, service.unlinks.get())
                } finally {
                    releaseLink.countDown()
                }
            }
        } finally {
            releaseLink.countDown()
            lifecycle.close()
        }
    }

    @Test
    fun successfulFinishIsTerminalAndFreshBindingIsIndependent() {
        val service = FakeBinder()
        val lifecycle = connect(service)
        val reply = CompletableFuture<String>()
        val unrelated = CompletableFuture<String>()
        try {
            assertFalse(lifecycle.complete(reply, "unregistered"))
            assertEquals("success", AndroidMcpBinder.dispatchAndAwait(reply, admit, true, lifecycle) {
                assertFalse(lifecycle.complete(unrelated, "unregistered"))
                assertTrue(lifecycle.complete(reply, "success"))
                assertFalse(lifecycle.complete(reply, "duplicate"))
            })
            lifecycle.finish()
            lifecycle.close()
            lifecycle.close()
            assertEquals(1, service.unlinks.get())
            assertFalse(lifecycle.complete(unrelated, "late"))
            assertFalse(unrelated.isDone)

            val rejected = CompletableFuture<String>()
            var sent = false
            val failure = assertThrows(AndroidMcpException::class.java) {
                AndroidMcpBinder.dispatchAndAwait(rejected, admit, true, lifecycle) { sent = true }
            }
            assertEquals("provider_unavailable", failure.code)
            assertFalse(sent)
            assertTrue(rejected.isCancelled)

            val freshService = FakeBinder()
            lifecycle.connected(freshService.binder)
            assertEquals("provider_unavailable", assertThrows(AndroidMcpException::class.java) {
                lifecycle.awaitService()
            }.code)
            assertEquals(0, freshService.links.get())
            val fresh = connect(freshService)
            try {
                val freshReply = CompletableFuture<String>()
                assertEquals("fresh", AndroidMcpBinder.dispatchAndAwait(freshReply, admit, false, fresh) {
                    service.die()
                    assertTrue(fresh.complete(freshReply, "fresh"))
                })
                fresh.finish()
            } finally {
                fresh.close()
            }
            assertEquals(1, freshService.unlinks.get())
        } finally {
            lifecycle.close()
        }
        assertEquals(1, service.unlinks.get())
    }

    private fun connect(service: FakeBinder): AndroidMcpBinder.BindingLifecycle {
        val lifecycle = AndroidMcpBinder.BindingLifecycle()
        lifecycle.connected(service.binder)
        assertSame(service.binder, lifecycle.awaitService())
        assertEquals(1, service.links.get())
        return lifecycle
    }

    private fun failureCode(mutation: Boolean) =
        if (mutation) "provider_outcome_unknown" else "provider_unavailable"

    private fun awaitLatch(latch: CountDownLatch) {
        assertTrue("Timed out waiting for lifecycle coordination", latch.await(2, TimeUnit.SECONDS))
    }

    private class Worker<T>(action: () -> T) : AutoCloseable {
        private val task = FutureTask(Callable { action() })
        private val thread = Thread(task, "AndroidMcpBinderTest-worker").apply {
            isDaemon = true
            start()
        }

        fun await(): T = task.get(2, TimeUnit.SECONDS)

        override fun close() {
            task.cancel(true)
            thread.join(2_000)
            assertFalse("Lifecycle worker did not terminate", thread.isAlive)
        }
    }

    private class FakeBinder(private val onLink: () -> Unit = {}) {
        val links = AtomicInteger()
        val unlinks = AtomicInteger()
        private val recipient = AtomicReference<IBinder.DeathRecipient>()
        val binder = Proxy.newProxyInstance(
            IBinder::class.java.classLoader,
            arrayOf(IBinder::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "linkToDeath" -> {
                    assertEquals(0, arguments!![1] as Int)
                    assertTrue(recipient.compareAndSet(null, arguments[0] as IBinder.DeathRecipient))
                    links.incrementAndGet()
                    onLink()
                    null
                }
                "unlinkToDeath" -> {
                    assertSame(recipient.get(), arguments!![0])
                    assertEquals(0, arguments[1] as Int)
                    unlinks.incrementAndGet()
                    true
                }
                "equals" -> proxy === arguments?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FakeBinder"
                else -> error("Unexpected binder method: ${method.name}")
            }
        } as IBinder

        // Retain the captured recipient to model a death callback queued before unlink.
        fun die() = checkNotNull(recipient.get()).binderDied()
    }
}
