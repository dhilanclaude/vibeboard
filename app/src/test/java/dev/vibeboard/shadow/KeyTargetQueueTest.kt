// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The key-target shadow's job queue is bounded: the oldest job is dropped and counted ([KeyTargetShadow.post]). */
class KeyTargetQueueTest {
    @Test fun aBlockedWorkerKeepsTheQueueAtTheBoundAndDropsTheOldest() {
        DecoderShadow.inlineForTest = false
        val block = CountDownLatch(1); val started = CountDownLatch(1)
        DecoderShadow.executor.execute { started.countDown(); block.await(30, TimeUnit.SECONDS) }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val before = KeyTargetShadow.queueDropped
        val ran = CopyOnWriteArrayList<Int>()
        val done = CountDownLatch(1)
        for (i in 0 until 100) KeyTargetShadow.post(Runnable { ran.add(i); if (i == 99) done.countDown() })
        assertEquals(KeyTargetShadow.QUEUE_MAX, KeyTargetShadow.queued())
        assertEquals(36L, KeyTargetShadow.queueDropped - before)
        block.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals((36 until 100).toList(), ran.toList())   // the newest 64, in order
        assertEquals(0, KeyTargetShadow.queued())
    }

    @Test fun belowTheBoundNothingIsDropped() {
        val before = KeyTargetShadow.queueDropped
        val done = CountDownLatch(10)
        for (i in 0 until 10) KeyTargetShadow.post(Runnable { done.countDown() })
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(before, KeyTargetShadow.queueDropped)
    }
}
