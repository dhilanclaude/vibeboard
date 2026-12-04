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

    private fun isoWeeks(n: Int): List<Int> { // n consecutive weeks ending at 202647 (the year change is crossed on the way)
        val out = ArrayList<Int>(); var w = 202647
        repeat(n) { out.add(0, w); w = StatsStore.weeksBefore(w, 1) }
        return out
    }

    private fun exportedSums(stats: StatsStore): Map<String, Long> {
        val rows = Json.parseToJsonElement(counterRows(stats)).jsonArray
        val m = HashMap<String, Long>()
        for (r in rows) { val a = r.jsonArray; val name = a[1].toString().trim('"'); m[name] = (m[name] ?: 0L) + a[2].toString().toLong() }
        return m
    }

    private fun fill(s: StatsStore, weeks: List<Int>) {
        for ((i, w) in weeks.withIndex()) { s.count(w, "chars_typed", 100L + i); s.count(w, "words.exact", 3L + i % 5); if (i % 2 == 0) s.count(w, "rare", 7) }
    }

    @Test fun fortyWeeksFoldIntoTheOlderBucketAndEveryLifetimeTotalStaysExact() {
        val weeks = isoWeeks(40)
        val folded = StatsStore(); val plain = StatsStore()
        fill(folded, weeks)
        for ((i, w) in weeks.withIndex()) { plain.counters[CounterKey(w, "chars_typed")] = 100L + i; plain.counters[CounterKey(w, "words.exact")] = 3L + i % 5; if (i % 2 == 0) plain.counters[CounterKey(w, "rare")] = 7L }
        for (name in listOf("chars_typed", "words.exact", "rare")) assertEquals(plain.counterTotal(name), folded.counterTotal(name), name)
        assertEquals(plain.counterSums(""), folded.counterSums(""))
        val old = weeks.filter { it < StatsStore.weeksBefore(202647, StatsStore.COUNTER_WEEKS) }
        assertTrue(old.isNotEmpty())
        for (w in old) assertEquals(0L, folded.counter(w, "chars_typed"))
        assertEquals(old.indices.sumOf { 100L + it }, folded.counter(StatsStore.OLDER_WEEK, "chars_typed"))
        for (w in weeks - old.toSet()) assertEquals(plain.counter(w, "chars_typed"), folded.counter(w, "chars_typed"))
        assertTrue(folded.counterCopy().size <= 3 * (StatsStore.COUNTER_WEEKS + 2))
        assertEquals(exportedSums(plain), exportedSums(folded))
        assertEquals(plain.counterSumWhere { it.name.startsWith("words.") }, folded.counterSumWhere { it.name.startsWith("words.") })
    }

    @Test fun windowedTotalsOfTheLastTwelveWeeksAreUnchangedAndTheOlderBucketIsNoWeekOfTheList() {
        val weeks = isoWeeks(40)
        val folded = StatsStore(); val plain = StatsStore()
        fill(folded, weeks)
        for ((i, w) in weeks.withIndex()) plain.counters[CounterKey(w, "chars_typed")] = 100L + i
        val a = TypingStats.compute(plain); val b = TypingStats.compute(folded)
        assertEquals(TypingStats.MAX_WEEKS, b.weeks.size)
        assertEquals(a.weeks.map { it.week to it.chars }, b.weeks.map { it.week to it.chars })
        assertTrue(b.weeks.none { it.week == StatsStore.OLDER_WEEK })
        assertEquals(a.total.chars, b.total.chars)
        // with fewer weeks than the window the older bucket still is not listed as a week
        val few = StatsStore(); few.count(StatsStore.OLDER_WEEK, "chars_typed", 50); few.count(202647, "chars_typed", 5)
        val f = TypingStats.compute(few)
        assertEquals(listOf(202647), f.weeks.map { it.week }); assertEquals(55L, f.total.chars)
    }

    @Test fun foldingTwiceChangesNothing() {
        val s = StatsStore(); fill(s, isoWeeks(40))
        val before = s.counterCopy(); val c0 = s.changes
        s.foldCounters(); s.foldCounters(); s.count(202647, "chars_typed", 0)
        assertEquals(before, s.counterCopy())
        assertEquals(c0 + 1, s.changes) // only the count above
    }

    @Test fun loadOfAnOldFileFoldsItsOldWeeks() {
        val src = StatsStore()
        src.counters[CounterKey(202001, "a")] = 5L; src.counters[CounterKey(202002, "a")] = 6L; src.counters[CounterKey(202640, "a")] = 7L; src.counters[CounterKey(202647, "a")] = 8L
        src.counters[CounterKey(0, "a")] = 100L
        val text = CollectCodec.toText(CollectData(src, TimingLog { 20779L }, TuningLog { 20779L }), mapOf("app_version" to "0.1.0"))
        val loaded = CollectCodec.fromText(text) { 20779L }.stats
        assertEquals(111L, loaded.counter(StatsStore.OLDER_WEEK, "a")); assertEquals(0L, loaded.counter(202001, "a"))
        assertEquals(7L, loaded.counter(202640, "a")); assertEquals(8L, loaded.counter(202647, "a")); assertEquals(126L, loaded.counterTotal("a"))
    }

    @Test fun mergeOfTwoStoresAddsTheirOlderBuckets() {
        val a = StatsStore(); val b = StatsStore()
        fill(a, isoWeeks(40)); fill(b, isoWeeks(40))
        val one = a.counter(StatsStore.OLDER_WEEK, "chars_typed"); assertTrue(one > 0)
        val total = a.counterTotal("chars_typed") + b.counterTotal("chars_typed")
        a.merge(b)
        assertEquals(2 * one, a.counter(StatsStore.OLDER_WEEK, "chars_typed"))
        assertEquals(total, a.counterTotal("chars_typed"))
        // an older store with weeks the newer one has already folded
        val c = StatsStore(); c.counters[CounterKey(202001, "chars_typed")] = 9L
        a.merge(c)
        assertEquals(2 * one + 9, a.counter(StatsStore.OLDER_WEEK, "chars_typed")); assertEquals(0L, a.counter(202001, "chars_typed"))
        assertEquals(total + 9, a.counterTotal("chars_typed"))
    }

    @Test fun loadedOldWeeksAreFoldedAtTheNextCountOfANewerWeek() {
        val s = StatsStore()
        s.counters[CounterKey(202001, "a")] = 5L; s.counters[CounterKey(202640, "a")] = 6L // as a direct put
        s.count(202647, "a")
        assertEquals(0L, s.counter(202001, "a")); assertEquals(5L, s.counter(StatsStore.OLDER_WEEK, "a")); assertEquals(6L, s.counter(202640, "a")); assertEquals(1L, s.counter(202647, "a"))
        assertEquals(12L, s.counterTotal("a"))
    }
}
