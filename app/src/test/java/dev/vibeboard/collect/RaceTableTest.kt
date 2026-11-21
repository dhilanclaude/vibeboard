// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals

class RaceTableTest {
    private val week = 202647

    /** types "eh" for the word "he" (e left, h right) after one left and one right priming tap; returns the stored race rows */
    private fun swapped(leftPrime: Char, rightPrime: Char, eDown: Long, hDown: Long): Map<RaceKey, Long> {
        val linker = TapLinker()
        val taps = listOf(TestKb.tap(rightPrime.code, 100), TestKb.tap(leftPrime.code, 200), TestKb.tap('e'.code, eDown), TestKb.tap('h'.code, hDown))
        taps.forEach { linker.link(it) }
        val store = StatsStore()
        store.addWord(Labeller.typed(taps.drop(2), "he", true), week, false)
        return store.race
    }

    private fun key(gapBin: Int, rollover: Boolean, travel: Int) = RaceKey(0, week, Tier.AUTO, gapBin, true, rollover, travel, true)

    @Test fun gapBinsFollowTheSpec() {
        val edges = listOf(0L to 0, 19L to 0, 20L to 1, 39L to 1, 40L to 2, 59L to 2, 60L to 3, 80L to 4, 100L to 5, 129L to 5, 130L to 6, 170L to 7, 220L to 8, 299L to 8, 300L to 9, 5000L to 9, -1L to -1, -19L to -1, -20L to -2, -30L to -2, -299L to -9, -300L to -10, -5000L to -10)
        for ((ms, bin) in edges) assertEquals(bin, StatsStore.raceGapBin(ms), "gap $ms")
    }

    @Test fun swappedCrossSidePairWithRolloverAndTravelBins() {
        // word "he" typed as "eh" (e left, h right). Race rows are in the order the keys were MEANT: h first, e second,
        // and the gap is e's down time minus h's: -30 ms, i.e. the key meant second went down 30 ms earlier (bin -2).
        // right prime 'j' is 1 P from h; left prime 'z' is 2.6 P from e: the key meant second travels further -> bin 2
        assertEquals(mapOf(key(-2, true, 2) to 1L), swapped('z', 'j', 1000, 1030))
        // equal travel (w->e 1 P, j->h 1 P): middle
        assertEquals(mapOf(key(-2, true, 1) to 1L), swapped('w', 'j', 1000, 1030))
        // the key meant second travels much less (w to e 1 P) than the one meant first (p to h 3.6 P): bin 0, the typical race
        assertEquals(mapOf(key(-2, true, 0) to 1L), swapped('w', 'p', 1000, 1030))
    }

    @Test fun travelBinMeansTheSameForSwappedAndNotSwappedPairs() {
        // same primes, same finger travel: h meant first (1 P from j), e meant second (2.6 P from z)
        val swappedRows = swapped('z', 'j', 1000, 1030)
        val linker = TapLinker()
        val taps = listOf(TestKb.tap('j'.code, 100), TestKb.tap('z'.code, 200), TestKb.tap('h'.code, 1000), TestKb.tap('e'.code, 1030))
        taps.forEach { linker.link(it) }
        val store = StatsStore()
        store.addWord(Labeller.typed(taps.drop(2), "he", false), week, false)
        assertEquals(swappedRows.keys.single().travelBin, store.race.keys.single().travelBin)
        assertEquals(2, store.race.keys.single().travelBin) // the key meant second travels further
        assertEquals(false, store.race.keys.single().swapped)
    }

    @Test fun noRolloverWhenTheFirstFingerIsUp() {
        // e down 1000, up 1060; h down 1100: e (meant second) went down 100 ms before h
        assertEquals(mapOf(key(-6, false, 1) to 1L), swapped('w', 'j', 1000, 1100))
    }

    @Test fun unknownTravelWithoutASameSideTap() {
        val linker = TapLinker()
        val taps = listOf(TestKb.tap('e'.code, 1000), TestKb.tap('h'.code, 1030))
        taps.forEach { linker.link(it) }
        val store = StatsStore()
        store.addWord(Labeller.typed(taps, "he", true), week, false)
        assertEquals(mapOf(key(-2, true, 3) to 1L), store.race)
    }

    @Test fun downOrderAsMeantButUpOrderSwappedGivesAPositiveGap() {
        val linker = TapLinker()
        val e = TestKb.tap('e'.code, 1030); val h = TestKb.tap('h'.code, 1000) // h went down first but its key press arrived second
        linker.link(e); linker.link(h)
        val store = StatsStore()
        store.addTapObservation(e, week); store.addTapObservation(h, week)
        store.addWord(Labeller.typed(listOf(e, h), "he", true), week, false)
        assertEquals(mapOf(key(1, true, 3) to 1L), store.race)
        assertEquals(1L, store.counter(week, Counter.INVERTED_TAPS))
    }

    @Test fun notSwappedPairsAreCountedToo() {
        val linker = TapLinker()
        val taps = listOf(TestKb.tap('h'.code, 1000), TestKb.tap('e'.code, 1150))
        taps.forEach { linker.link(it) }
        val store = StatsStore()
        store.addWord(Labeller.typed(taps, "he", false), week, false)
        assertEquals(mapOf(RaceKey(0, week, Tier.PLAIN, 6, true, false, 3, false) to 1L), store.race) // 150 ms: bin <170
    }

    @Test fun pairsAcrossAnExtraTapAreSkipped() {
        val linker = TapLinker()
        val taps = listOf(TestKb.tap('h'.code, 1000), TestKb.tap('w'.code, 1100), TestKb.tap('e'.code, 1200))
        taps.forEach { linker.link(it) }
        val store = StatsStore()
        store.addWord(Labeller.typed(taps, "he", true), week, false)
        assertEquals(0, store.race.size)
    }
}
