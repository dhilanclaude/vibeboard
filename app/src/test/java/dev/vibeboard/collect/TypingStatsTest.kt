// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The numbers of the "Your typing" screen ([TypingStats]) against a synthetic store, and against the aggregates the export of that store carries. */
class TypingStatsTest {
    private val w1 = 202601
    private val w2 = 202602
    private val e = 'e'.code
    private val r = 'r'.code
    private val s = 's'.code
    private val d = 'd'.code
    private val q = 'q'.code

    private fun cell(store: StatsStore, week: Int, target: Int, speed: Int, n: Int, far: Int = 0) {
        val c = TouchCell(); repeat(n) { c.addBase(0.0, 0.0) }; c.v[TouchCell.FAR] = far.toDouble()
        store.cells[CellKey(0, week, Tier.PLAIN, target, if (speed < 0) Ctx.FIRST else Ctx.SAME, speed)] = c
    }

    /** two weeks: week 1 has plenty, week 2 only a little */
    private fun fixture(): StatsStore {
        val st = StatsStore()
        // week 1: two arms (a settings change in the middle of the week), counters add up
        st.count(w1, "sc.10.words", 400); st.count(w1, "sc.11.words", 600)
        st.count(w1, "sc.10.taps", 1800); st.count(w1, "sc.11.taps", 2700)
        st.count(w1, "sc.10.taps_labelled", 1700); st.count(w1, "sc.11.taps_labelled", 2500)
        st.count(w1, "sc.10.taps_wrong", 30); st.count(w1, "sc.11.taps_wrong", 54)
        st.count(w1, "sc.10.fix.later_typed", 6); st.count(w1, "sc.11.fix.later_corrected", 2); st.count(w1, "sc.11.fix.later_typed", 4)
        st.count(w1, "sc.11.fix.midword", 5)                       // not a fix of its own: midword fixes are among the later ones
        st.count(w1, Counter.CHARS, 5200); st.count(w1, Counter.BACKSPACES, 150)
        st.count(w1, Counter.AC_FIRED, 120); st.count(w1, Counter.AC_UNDONE, 9)
        st.count(w1, Counter.pickSlot(0), 40); st.count(w1, Counter.pickSlot(2), 10); st.count(w1, Counter.PICK_PREDICTION, 25)
        // week 2: below every minimum
        st.count(w2, "sc.11.words", 50); st.count(w2, "sc.11.taps", 200); st.count(w2, "sc.11.taps_labelled", 180); st.count(w2, "sc.11.taps_wrong", 9)
        st.count(w2, Counter.CHARS, 210)
        // cells: speed bins 0 and 1 are fast; the first tap of a burst has no speed bin
        cell(st, w1, e, 0, 100, 4); cell(st, w1, e, 1, 150); cell(st, w1, e, 3, 250); cell(st, w1, e, -1, 40)
        cell(st, w1, r, 1, 120); cell(st, w1, r, 4, 200)
        cell(st, w1, s, 2, 300)
        cell(st, w1, d, 2, 100)                                      // under the minimum of taps for a key
        cell(st, w1, ' '.code, 1, 500)                               // not a letter key: never listed
        cell(st, w2, e, 1, 20)
        // confusion: E is missed for R twice as often as for D; R for E; S none; Q has misses but too few taps
        st.confusion[ConfusionKey(0, w1, Tier.PLAIN, e, r)] = 12L
        st.confusion[ConfusionKey(0, w1, Tier.PLAIN, e, d)] = 6L
        st.confusion[ConfusionKey(0, w1, Tier.AUTO, e, r)] = 2L
        st.confusion[ConfusionKey(0, w1, Tier.PLAIN, r, e)] = 4L
        st.confusion[ConfusionKey(0, w1, Tier.PLAIN, d, s)] = 9L
        st.confusion[ConfusionKey(0, w1, Tier.PLAIN, q, 'w'.code)] = 3L
        cell(st, w1, q, 2, 10)
        return st
    }

    @Test fun theNumbersOfTheFixture() {
        val res = TypingStats.compute(fixture())
        assertEquals(listOf(w1, w2), res.weeks.map { it.week })
        val a = res.weeks[0]
        assertEquals(1000L, a.words); assertEquals(4500L, a.taps); assertEquals(5200L, a.chars)
        assertEquals(84.0 * 1000 / 4200, a.wrongPer1000!!, 1e-9)
        assertEquals(12.0 * 100 / 1000, a.fixesPer100!!, 1e-9)               // later_typed + later_corrected; the midword count is not added
        assertEquals(15.0, a.backspacesPer100!!, 1e-9)
        assertEquals(12.0, a.acFiredPer100!!, 1e-9)
        assertEquals(7.5, a.acUndonePercent!!, 1e-9)
        assertEquals(7.5, a.picksPer100!!, 1e-9)                              // slots 40 + 10 and the prediction 25 over 1,000 words
        // fast taps: bins 0 and 1 over every tap that has a bin (n plus far); the 40 taps without a bin are out
        val withBin = 104L + 150 + 250 + 120 + 200 + 300 + 100 + 500 + 10
        val fast = 104L + 150 + 120 + 500
        assertEquals(withBin, a.intervalTaps); assertEquals(fast, a.fastTaps)
        assertEquals(fast * 100.0 / withBin, a.fastPercent!!, 1e-9)
    }

    @Test fun aWeekWithTooLittleTypingShowsNoRate() {
        val b = TypingStats.compute(fixture()).weeks[1]
        assertEquals(50L, b.words); assertEquals(200L, b.taps)
        assertNull(b.wrongPer1000); assertNull(b.fixesPer100); assertNull(b.backspacesPer100); assertNull(b.acFiredPer100)
        assertNull(b.acUndonePercent); assertNull(b.picksPer100); assertNull(b.fastPercent)
    }

    @Test fun theTotalAddsTheWeeks() {
        val t = TypingStats.compute(fixture()).total
        assertEquals(1050L, t.words); assertEquals(4700L, t.taps); assertEquals(5410L, t.chars)
        assertEquals(93L, t.wrong); assertEquals(4380L, t.labelled)
    }

    @Test fun missedKeysAreRankedByRateWithTheirNeighbor() {
        val res = TypingStats.compute(fixture())
        // letters with at least 200 taps: e (544 + 20), r (320), s (300, no misses: not listed); d (100) and q (10) are too few; the space bar is not a letter key
        assertEquals(3, res.keysWithEnoughTaps)
        assertEquals(listOf(e, r), res.missed.map { it.code })
        val m = res.missed[0]
        assertEquals(564L, m.taps); assertEquals(20L, m.misses); assertEquals(r, m.neighbor)
        assertEquals(14.0 * 100 / 20, m.neighborShare, 1e-9)
        assertEquals(20.0 * 1000 / 564, m.per1000, 1e-9)
        assertEquals(4.0 * 1000 / 320, res.missed[1].per1000, 1e-9)
        assertEquals("E", TypingStats.keyLabel(e))
    }

    @Test fun anEmptyStoreHasNoWeeksAndNoKeys() {
        val res = TypingStats.compute(StatsStore())
        assertTrue(res.weeks.isEmpty()); assertTrue(res.missed.isEmpty()); assertEquals(0, res.keysWithEnoughTaps)
        assertNull(res.total.wrongPer1000); assertNull(res.total.fastPercent)
    }

    @Test fun onlyTheNewestWeeksAreKept() {
        val st = StatsStore()
        for (i in 1..20) st.count(202600 + i, "sc.1.words", 10)
        val res = TypingStats.compute(st)
        assertEquals(TypingStats.MAX_WEEKS, res.weeks.size)
        assertEquals(202620, res.weeks.last().week); assertEquals(202609, res.weeks.first().week)
    }

    @Test fun weeksStartOnTheMondayOfTheIsoWeek() {
        assertEquals(1 to 1, TypingStats.weekStart(202401))     // 2024-01-01 was a Monday
        assertEquals(1 to 4, TypingStats.weekStart(202101))     // the week of Thursday 2021-01-07
        assertEquals(12 to 28, TypingStats.weekStart(202053))   // 2020 has 53 weeks
        assertEquals(11 to 23, TypingStats.weekStart(202648))
    }

    /** the aggregates read back from the EXPORT of the same store (its counters, touch cells and confusion rows) are the numbers of the screen */
    @Test fun theNumbersMatchTheAggregatesOfTheExport() {
        val st = fixture()
        val text = CollectCodec.toText(CollectData(st, TimingLog { 20779L }, TuningLog { 20779L }), mapOf("app_version" to "test"))
        val root = Json.parseToJsonElement(text).jsonObject
        val counters = root["touch"]!!.jsonObject["counters"]
        assertNotNull(counters, "the export has no counters")
        // the sums of the export
        val sum = HashMap<Pair<Int, String>, Long>()
        for (row in counters.jsonArray) { val a = row.jsonArray; val k = a[0].jsonPrimitive.content.toInt() to a[1].jsonPrimitive.content; sum[k] = (sum[k] ?: 0L) + a[2].jsonPrimitive.content.toLong() }
        fun sc(week: Int, metric: String) = sum.filterKeys { it.first == week && Regex("sc\\.\\d+\\." + Regex.escape(metric)).matches(it.second) }.values.sum()
        val cells = root["touch"]!!.jsonObject["cells"]!!.jsonArray
        val conf = root["touch"]!!.jsonObject["confusion"]!!.jsonArray
        val res = TypingStats.compute(st)
        for (wk in res.weeks) {
            assertEquals(sc(wk.week, "words"), wk.words, "words ${wk.week}")
            assertEquals(sc(wk.week, "taps"), wk.taps, "taps ${wk.week}")
            assertEquals(sc(wk.week, "taps_labelled"), wk.labelled)
            assertEquals(sc(wk.week, "taps_wrong"), wk.wrong)
            assertEquals(sc(wk.week, "fix.later_typed") + sc(wk.week, "fix.later_corrected"), wk.fixes)
            assertEquals(sum[wk.week to Counter.CHARS] ?: 0L, wk.chars)
            assertEquals(sum[wk.week to Counter.BACKSPACES] ?: 0L, wk.backspaces)
            assertEquals(sum[wk.week to Counter.AC_FIRED] ?: 0L, wk.acFired)
            assertEquals(sum[wk.week to Counter.AC_UNDONE] ?: 0L, wk.acUndone)
        }
        // fast taps and the key table, from the export's cell rows: [profile, week, tier, target, ctx, speed, n, ..., far at 6 + FAR]
        var fast = 0L; var all = 0L
        val tapsByKey = HashMap<Int, Long>()
        for (row in cells.jsonArray) {
            val a = row.jsonArray
            val speed = a[5].jsonPrimitive.content.toInt(); val target = a[3].jsonPrimitive.content.toInt()
            val n = a[6].jsonPrimitive.content.toDouble().toLong() + a[6 + TouchCell.FAR].jsonPrimitive.content.toDouble().toLong()
            if (speed >= 0) { all += n; if (speed <= 1) fast += n }
            if (Keys.isLetter(target)) tapsByKey[target] = (tapsByKey[target] ?: 0L) + n
        }
        assertEquals(all, res.total.intervalTaps); assertEquals(fast, res.total.fastTaps)
        val missesByKey = HashMap<Int, Long>()
        for (row in conf.jsonArray) { val a = row.jsonArray; val t = a[3].jsonPrimitive.content.toInt(); missesByKey[t] = (missesByKey[t] ?: 0L) + a[5].jsonPrimitive.content.toLong() }
        for (k in res.missed) { assertEquals(tapsByKey[k.code], k.taps); assertEquals(missesByKey[k.code], k.misses) }
        // and the store read back from the export gives the same screen
        val back = TypingStats.compute(CollectCodec.fromText(text, { 20779L }).stats)
        assertEquals(res.weeks.map { it.words to it.fixes }, back.weeks.map { it.words to it.fixes })
        assertEquals(res.missed.map { it.code to it.misses }, back.missed.map { it.code to it.misses })
        assertEquals(res.total.fastTaps, back.total.fastTaps)
    }
}
