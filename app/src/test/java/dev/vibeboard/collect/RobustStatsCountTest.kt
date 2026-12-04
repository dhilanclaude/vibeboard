// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RobustStatsCountTest {
    @kotlin.test.BeforeTest fun open() { Quiet.on = false } // static state another test may have left on

    private fun counterRows(stats: StatsStore): String {
        val text = CollectCodec.toText(CollectData(stats, TimingLog { 20779L }, TuningLog { 20779L }), mapOf("app_version" to "0.1.0"))
        return Json.parseToJsonElement(text).jsonObject["touch"]!!.jsonObject["counters"]!!.jsonArray.toString()
    }

    @Test fun countReturnsWhileAnotherThreadHoldsTheStoreLockLikeASnapshot() {
        val s = StatsStore()
        val held = CountDownLatch(1); val release = CountDownLatch(1)
        val holder = Thread { synchronized(s) { held.countDown(); release.await(10, TimeUnit.SECONDS) } }
        holder.start(); assertTrue(held.await(5, TimeUnit.SECONDS))
        val pool = Executors.newSingleThreadExecutor()
        try {
            val f = pool.submit(java.util.concurrent.Callable { s.count(202647, "x", 3); s.counter(202647, "x") })
            assertEquals(3L, f.get(2, TimeUnit.SECONDS))
        } finally { release.countDown(); holder.join(); pool.shutdownNow() }
    }

    @Test fun countsDuringSnapshotsAreNeitherLostNorDuplicated() {
        val s = StatsStore()
        val week = 202647
        val threads = 4; val per = 50_000
        val stop = AtomicBoolean(false)
        var last = 0L; var monotonic = true
        val saver = Thread { while (!stop.get()) { val v = s.snapshot().counterTotal("n"); if (v < last) monotonic = false; last = v } }
        saver.start()
        val workers = (0 until threads).map { Thread { for (i in 0 until per) s.count(week, "n") }.also { it.start() } }
        workers.forEach { it.join() }
        stop.set(true); saver.join()
        assertTrue(monotonic)
        assertEquals((threads * per).toLong(), s.snapshot().counterTotal("n"))
        assertEquals((threads * per).toLong(), s.counterTotal("n"))
    }

    @Test fun mergeAndClearStillWork() {
        val a = StatsStore(); val b = StatsStore()
        a.count(202647, "n", 2); b.count(202647, "n", 5); b.count(202646, "m")
        a.merge(b)
        assertEquals(7L, a.counter(202647, "n")); assertEquals(1L, a.counter(202646, "m"))
        assertFalse(a.isEmpty()); a.clear(); assertTrue(a.isEmpty())
    }

    @Test fun weeksBeforeCrossesTheYear() {
        assertEquals(202621, StatsStore.weeksBefore(202647, 26))
        assertEquals(202552, StatsStore.weeksBefore(202626, 26))
        assertEquals(202652, StatsStore.weeksBefore(202652, 0))
    }

    @Test fun oldCounterWeeksAreDroppedAndTheRetainedExportIsUnchanged() {
        val kept = listOf(202621, 202630, 202647)
        val pruned = StatsStore(); val plain = StatsStore()
        pruned.count(202001, "old", 9); pruned.count(202620, "old", 4) // 202620 is 27 weeks before 202647
        pruned.count(0, "zero", 1); plain.count(0, "zero", 1)
        for (w in kept) for (st in listOf(pruned, plain)) { st.count(w, "words.exact", 5L + w % 7); st.count(w, "chars_typed", 100) }
        assertEquals(0L, pruned.counter(202001, "old")); assertEquals(0L, pruned.counter(202620, "old"))
        for (w in kept) assertEquals(plain.counter(w, "chars_typed"), pruned.counter(w, "chars_typed"))
        assertEquals(1L, pruned.counter(0, "zero"))
        assertEquals(counterRows(plain), counterRows(pruned))
        assertEquals(plain.counterTotal("chars_typed"), pruned.counterTotal("chars_typed"))
    }

    @Test fun loadedOldWeeksAreDroppedAtTheNextCountOfANewerWeek() {
        val s = StatsStore()
        s.counters[CounterKey(202001, "a")] = 5L; s.counters[CounterKey(202640, "a")] = 6L // as a load puts them
        s.count(202647, "a")
        assertEquals(0L, s.counter(202001, "a")); assertEquals(6L, s.counter(202640, "a")); assertEquals(1L, s.counter(202647, "a"))
        val c0 = s.changes; s.count(202647, "a"); assertTrue(s.changes > c0)
    }
}
