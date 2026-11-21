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
        val edges = listOf(0L to 0, 19L to 0, 20L to 1, 39L to 1, 40L to 2, 59L to 2, 60L to 3, 80L to 4, 100L to 5, 129L to 5, 130L to 6, 170L to 7, 220L to 8, 299L to 8, 300L to 9, 5000L to 9, -1L to -1)
        for ((ms, bin) in edges) assertEquals(bin, StatsStore.raceGapBin(ms), "gap $ms")
    }

    @Test fun swappedCrossSidePairWithRolloverAndTravelBins() {
        // right prime 'j' is 1 P from h; left prime 'z' is 2.6 P from e: second tap travels less -> bin 0
        assertEquals(mapOf(key(1, true, 0) to 1L), swapped('z', 'j', 1000, 1030))
        // equal travel (both 2 P: q to e, h from k? use w->e 1 P and j->h 1 P): middle
        assertEquals(mapOf(key(1, true, 1) to 1L), swapped('w', 'j', 1000, 1030))
        // second tap travels much further (p to h 3.5 P) than the first (w to e 1 P): bin 2
        assertEquals(mapOf(key(1, true, 2) to 1L), swapped('w', 'p', 1000, 1030))
    }

    @Test fun noRolloverWhenTheFirstFingerIsUp() {
        assertEquals(mapOf(key(5, false, 1) to 1L), swapped('w', 'j', 1000, 1100)) // first up at 1060
    }

    @Test fun unknownTravelWithoutASameSideTap() {
        val linker = TapLinker()
        val taps = listOf(TestKb.tap('e'.code, 1000), TestKb.tap('h'.code, 1030))
        taps.forEach { linker.link(it) }
        val store = StatsStore()
        store.addWord(Labeller.typed(taps, "he", true), week, false)
        assertEquals(mapOf(key(1, true, 3) to 1L), store.race)
    }

    @Test fun invertedDownOrderGoesToItsOwnBin() {
        val linker = TapLinker()
        val e = TestKb.tap('e'.code, 1030); val h = TestKb.tap('h'.code, 1000) // h went down first but arrived second
        linker.link(e); linker.link(h)
        val store = StatsStore()
        store.addTapObservation(e, week); store.addTapObservation(h, week)
        store.addWord(Labeller.typed(listOf(e, h), "he", true), week, false)
        assertEquals(mapOf(key(-1, true, 3) to 1L), store.race)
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
