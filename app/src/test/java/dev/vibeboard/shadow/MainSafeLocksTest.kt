// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The main thread never waits for the stray-join decoder's locks ([MainSafeLocks]); other threads behave as before. */
class MainSafeLocksTest {
    private val outer = ReentrantLock()
    private val inner = ReentrantLock()
    private var busy = 0

    private fun holdOnAnotherThread(l: ReentrantLock): () -> Unit {
        val held = CountDownLatch(1); val release = CountDownLatch(1)
        val t = thread { l.lock(); try { held.countDown(); release.await() } finally { l.unlock() } }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        return { release.countDown(); t.join() }
    }

    private fun main(): String? = MainSafeLocks.run(outer, inner, true, { busy++ }, { "m" }) { it + "!" }

    @Test fun freeLocksGiveTheResultOnEitherThread() {
        assertEquals("m!", main())
        assertEquals("m!", MainSafeLocks.run(outer, inner, false, { busy++ }, { "m" }) { it + "!" })
        assertEquals(0, busy)
        assertTrue(!outer.isLocked && !inner.isLocked)
    }

    @Test fun mainThreadDropsAtOnceWhenTheJoinLockIsBusy() {
        val release = holdOnAnotherThread(outer)
        val t0 = System.nanoTime()
        val r = main()
        val ms = (System.nanoTime() - t0) / 1_000_000
        release()
        assertNull(r)
        assertEquals(1, busy)
        assertTrue(ms < 200, "took $ms ms")
        assertEquals("m!", main())   // free again
    }

    @Test fun mainThreadDropsWhenTheLiveLockIsBusyAndReleasesTheJoinLock() {
        val release = holdOnAnotherThread(inner)
        val t0 = System.nanoTime()
        val r = main()
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertNull(r)
        assertEquals(1, busy)
        assertTrue(ms < 200, "took $ms ms")
        assertTrue(!outer.isLocked)
        release()
    }

    @Test fun otherThreadsStillWait() {
        val release = holdOnAnotherThread(outer)
        var got: String? = null
        val t = thread { got = MainSafeLocks.run(outer, inner, false, { busy++ }, { "m" }) { it + "!" } }
        Thread.sleep(100)
        assertNull(got)   // still waiting
        release(); t.join(5000)
        assertEquals("m!", got)
        assertEquals(0, busy)
    }
}
