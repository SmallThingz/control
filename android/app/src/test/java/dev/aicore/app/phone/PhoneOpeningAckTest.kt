package dev.aicore.app.phone

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PhoneOpeningAckTest {
    private class Fixture {
        val worker = ArrayDeque<() -> Unit>()
        val delayed = ArrayDeque<() -> Unit>()
        var authorized = true
        var attempts = 0
        var captures = 0
        var result: Result<Int>? = null

        fun start(post: (Int) -> Int) {
            val requests = PhoneSessionRequests(worker::addLast, { it() }, { true }, { true }, { error("admission") })
            PhoneOpeningAckRecovery().submit(requests, { post(++attempts) },
                { captures++; { authorized } }, { delay, callback ->
                    assertEquals(46_000L, delay)
                    delayed.addLast(callback)
                }, { result = it })
            worker.removeFirst()()
        }

        fun retry() {
            delayed.removeFirst()()
            worker.removeFirst()()
        }
    }

    @Test fun lostAckWaitsForNativeExpiryAndHonorsLiveConflict() {
        val f = Fixture()
        f.start {
            when (it) {
                1 -> throw PhoneOpeningAckLost(IOException())
                2 -> throw PhoneHttpFailure(409)
                else -> 42
            }
        }
        assertEquals(1, f.attempts)
        f.retry()
        assertNull(f.result)
        f.retry()
        assertEquals(42, f.result!!.getOrThrow())
        assertEquals(1, f.captures)
    }

    @Test fun withdrawalBeforeWorkerDispatchSuppressesNewPost() {
        val f = Fixture()
        f.start { throw PhoneOpeningAckLost(IOException()) }
        f.delayed.removeFirst()()
        f.authorized = false
        f.worker.removeFirst()()
        assertEquals(1, f.attempts)
        assertTrue(f.result!!.exceptionOrNull() is PhoneOpeningWithdrawn)
    }

    @Test fun prolongedOutageRecoversUnderOriginalOwnerWithOneTimer() {
        val f = Fixture()
        f.start { if (it <= 12) throw PhoneOpeningAckLost(IOException()) else 42 }
        repeat(12) {
            assertEquals(1, f.delayed.size)
            f.retry()
        }
        assertTrue(f.delayed.isEmpty())
        assertEquals(13, f.attempts)
        assertEquals(1, f.captures)
        assertEquals(42, f.result!!.getOrThrow())
    }

    @Test fun cleanupReleasesOnlyTheExactOwnerAndNeverRestoresFromTheCallback() {
        val old = Any()
        var owned: Any? = old
        var timer: (() -> Unit)? = null
        fun release(retired: Boolean) = releaseWithdrawnOpening(old, retired, { owned }, { delay, task ->
            assertEquals(46_000L, delay)
            timer = task
        }) { owned = null }
        release(false)
        assertSame(old, owned)
        val successor = Any()
        owned = successor
        timer!!()
        assertSame(successor, owned)
        owned = old
        release(false)
        timer!!()
        assertNull(owned)
        owned = old
        release(true)
        assertNull(owned)
    }

    @Test fun initialConflictAndUnmarkedIoCannotAuthorizeAnotherPost() {
        for (failure in listOf(PhoneHttpFailure(409), IOException())) {
            val f = Fixture()
            f.start { throw failure }
            assertSame(failure, f.result!!.exceptionOrNull())
            assertTrue(f.delayed.isEmpty())
        }
    }
}
