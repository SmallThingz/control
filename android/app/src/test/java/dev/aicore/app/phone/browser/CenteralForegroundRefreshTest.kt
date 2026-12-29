package dev.aicore.app.phone.browser

import org.junit.Assert.*
import org.junit.Test

class CenteralForegroundRefreshTest {
    private class Fixture {
        val queued=linkedSetOf<Runnable>()
        val delays=mutableListOf<Long>()
        var eligible=false
        var busy=false
        var refreshes=0
        var attempts=0
        val engine=CenteralForegroundRefresh(
            { task,delay -> check(queued.add(task));delays+=delay },
            { queued.remove(it) },
        )
        fun resume()=engine.resume({eligible}){attempts++;if(!busy)refreshes++}
        fun fire():Runnable {
            val next=queued.single()
            queued.remove(next)
            next.run()
            return next
        }
    }

    @Test fun oneDelayedRefreshOnlyForOptedInUnlockedForegroundAndBusySkips() {
        val f=Fixture()
        f.resume()
        assertTrue(f.queued.isEmpty());assertNull(f.engine.ticket())
        f.eligible=true
        f.engine.reconcile();f.engine.reconcile();f.resume()
        assertEquals(1,f.queued.size)
        assertEquals(listOf(300_000L),f.delays)
        val ticket=f.engine.ticket()!!
        f.fire()
        assertEquals(1,f.refreshes);assertEquals(1,f.queued.size)
        assertTrue(f.engine.current(ticket))
        f.busy=true
        f.fire()
        assertEquals(2,f.attempts);assertEquals(1,f.refreshes)
        assertEquals(1,f.queued.size)
        f.eligible=false
        f.fire()
        assertEquals(2,f.attempts)
        assertTrue(f.queued.isEmpty());assertNull(f.engine.ticket())
    }

    @Test fun pauseRetiresQueuedWorkerTicketAndStaleCallbackCannotDispatchReplacement() {
        val f=Fixture();f.eligible=true;f.resume()
        val old=f.engine.ticket()!!
        val obsolete=f.queued.single()
        f.engine.pause();f.engine.pause()
        assertTrue(f.queued.isEmpty());assertFalse(f.engine.current(old))
        obsolete.run() // delivery already dequeued when removeCallbacks happened
        assertEquals(0,f.attempts)
        f.resume()
        val next=f.engine.ticket()!!
        assertNotEquals(old,next)
        obsolete.run()
        assertEquals(0,f.attempts);assertEquals(1,f.queued.size)
        f.fire()
        assertEquals(1,f.attempts);assertEquals(1,f.queued.size)
        f.engine.pause()
        f.eligible=true;f.engine.reconcile()
        assertTrue(f.queued.isEmpty());assertFalse(f.engine.current(next))
    }
}
