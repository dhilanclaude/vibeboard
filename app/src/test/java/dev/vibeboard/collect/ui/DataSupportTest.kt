// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The screens' pollers read on a background thread and hand the values to the caller. */
class DataSupportTest {
    @Test fun readsRunOffTheCallingThreadAndEveryValueIsPublished() = runBlocking {
        val caller = Thread.currentThread()
        val readers = ArrayList<Thread>(); val got = ArrayList<Int>(); val publishers = ArrayList<Thread>()
        var n = 0
        pollLoop(1L, { readers.add(Thread.currentThread()); ++n }, rounds = 3) { got.add(it); publishers.add(Thread.currentThread()) }
        assertEquals(listOf(1, 2, 3), got)
        assertTrue(readers.all { it !== caller }, "the read is not on the calling thread")
        assertTrue(publishers.all { it === caller }, "the value is handed over on the calling thread")
    }

    @Test fun theLoopStopsWhenCancelled() = runBlocking {
        var reads = 0
        val job = launch { pollLoop(5L, { reads++ }) { } }
        delay(60L); job.cancel(); job.join()
        val at = reads
        delay(40L)
        assertEquals(at, reads); assertNotEquals(0, at)
    }
}
