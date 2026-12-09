// SPDX-License-Identifier: GPL-3.0-only
package com.android.inputmethod.latin

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The native traverse session of a dictionary must never be used by two threads at once (SIGSEGV in getSuggestions after a slow commit). */
class TraverseSessionPoolTest {
    private class Fake(val id: Int) {
        val users = AtomicInteger()
        @Volatile var closed = false
    }

    private fun pool(created: AtomicInteger = AtomicInteger()) =
        TraverseSessionPool({ Fake(created.incrementAndGet()) }, { it.closed = true })

    @Test
    fun twoOverlappingCallsOfTheSameIdGetDifferentSessions() {
        val p = pool()
        val a = p.acquire(0)
        val b = p.acquire(0) // the main thread's recompute while the suggestion thread still works
        assertNotSame(a, b)
        p.release(0, a); p.release(0, b)
    }

    @Test
    fun aReleasedSessionIsReusedAndSessionsAreNotMultipliedBySequentialCalls() {
        val p = pool()
        val a = p.acquire(0); p.release(0, a)
        val b = p.acquire(0)
        assertSame(a, b)
        p.release(0, b)
        repeat(100) { val s = p.acquire(0); p.release(0, s) }
        assertEquals(1, p.sessionCount())
    }

    @Test
    fun differentIdsDoNotShareSessions() {
        val p = pool()
        val a = p.acquire(0); p.release(0, a)
        val b = p.acquire(1)
        assertNotSame(a, b)
    }

    @Test
    fun closeAllClosesSessionsInUseAndFreeAndTheyAreNotHandedOutAgain() {
        val p = pool()
        val inUse = p.acquire(0)
        val idle = p.acquire(0); p.release(0, idle)
        p.closeAll()
        assertTrue(inUse.closed); assertTrue(idle.closed)
        p.release(0, inUse) // returned after the close
        val next = p.acquire(0)
        assertFalse(next.closed)
        assertNotSame(inUse, next); assertNotSame(idle, next)
    }

    @Test
    fun manyThreadsNeverShareASession() {
        val p = pool()
        val overlap = AtomicInteger()
        val start = CountDownLatch(1)
        val threads = (1..8).map {
            thread {
                start.await()
                repeat(2000) {
                    val s = p.acquire(0)
                    if (s.users.incrementAndGet() != 1) overlap.incrementAndGet()
                    Thread.yield()
                    s.users.decrementAndGet()
                    p.release(0, s)
                }
            }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(0, overlap.get())
        assertTrue(p.sessionCount() <= 8)
    }
}
