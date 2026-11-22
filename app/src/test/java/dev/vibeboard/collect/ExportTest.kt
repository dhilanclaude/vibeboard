// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExportTest {
    private val week = 202647

    private fun data(seed: Long, words: List<String> = emptyList(), taps: Int = 3000): Pair<CollectData, List<String>> {
        val gen = SyntheticTyper(seed)
        val stats = StatsStore(Random(seed))
        val typed = ArrayList<String>()
        for (w in words) typed.add(gen.typeWord(stats, week, w))
        while (gen.totalTaps < taps) typed.add(gen.typeWord(stats, week))
        val timing = TimingLog { 20779L }
        for (i in 1..30) timing.record(if (i % 2 == 0) "suggest" else "store_load", i * 0.7f, i)
        val tuning = TuningLog { 20779L }
        val cands = listOf(TuningCandidate(120, 1, 0, 5, 0, true), TuningCandidate(80, 2, 1, 4, 1, false, -2.5f, -6f, 3))
        for (i in 0 until 20) tuning.finish(tuning.begin(0, 5, cands), TuningOutcome(if (i % 3 == 0) -2 else 0, CommitKind.SPACE, i % 2 == 0, i % 5 == 0, false, listOf("suggest" to 1.5f)))
        stats.count(week, Counter.AC_FIRED, 3); stats.count(week, Counter.skipped(FieldClass.PASSWORD), 2)
        return CollectData(stats, timing, tuning) to typed
    }

    @Test fun roundTripIsLossless() {
        val (d, _) = data(1)
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0", "device" to "test"))
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(back))
        assertEquals(d.stats.cells.size, back.stats.cells.size)
        assertEquals(d.stats.sampleSeen, back.stats.sampleSeen)
        assertEquals(d.tuning.ring.size(), back.tuning.ring.size())
        val e = back.tuning.ring.toList()[1]
        assertEquals(-2.5f, e.candidates[1].lmFirstTokenLogprob); assertEquals(null, e.candidates[0].lmFirstTokenLogprob)
        for ((k, c) in d.stats.cells) assertEquals(c.v.toList(), back.stats.cells[k]!!.v.toList())
    }

    @Test fun exportContainsNoTypedTextAndOnlyNumbersAndNames() {
        val (d, _) = data(2, listOf("unlockcode", "mailbox"))
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        for (w in listOf("unlockcode", "mailbox", "unlock", "ilbox")) assertFalse(text.contains(w), w)
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(1, root["schema"].toString().toInt())
        assertEquals(setOf("schema", "kind", "app_version", "keys", "profiles", "touch", "tuning", "timing"), root.keys)
        // the key table maps codes to key names only
        assertTrue(root["keys"]!!.jsonObject.values.all { it.toString().length <= 12 })
    }

    @Test fun newerSchemaIsRefused() {
        val (d, _) = data(3, taps = 100)
        val text = CollectCodec.toText(d).replaceFirst("\"schema\":1", "\"schema\":2")
        var failed = false
        try { CollectCodec.fromText(text, { 1L }) } catch (_: IllegalArgumentException) { failed = true }
        assertTrue(failed)
    }

    @Test fun mergeAddsSumsAndRemapsProfiles() {
        val (a, _) = data(4, taps = 2000)
        val (b, _) = data(5, taps = 2000)
        // give b's store a different profile numbering
        val other = Profile.of(true, 2000, 800, 200f, 150f, "qwerty")
        val b2 = CollectData(StatsStore(Random(5)).also { it.profileId(other); it.merge(b.stats) }, b.timing, b.tuning)
        assertEquals(listOf(other, TestKb.profile), b2.stats.profiles)
        val totalA = a.stats.cells.values.sumOf { it.n }; val totalB = b.stats.cells.values.sumOf { it.n }
        a.merge(b2)
        assertEquals(totalA + totalB, a.stats.cells.values.sumOf { it.n })
        assertEquals(2, a.stats.profiles.size)
        assertTrue(a.stats.cells.keys.all { it.profile < a.stats.profiles.size })
        assertEquals(6L, a.stats.counter(week, Counter.AC_FIRED))
        assertEquals(60L, a.timing.stages.values.sumOf { it.count })
        assertEquals(40, a.tuning.ring.size())
        assertTrue(a.stats.sample.size <= StatsStore.SAMPLE_CAP && a.stats.sampleSeen > 0)
    }

    @Test fun mergeKeepsTheSampleAtTheCapWeightedBySeenTaps() {
        val big = StatsStore(Random(1)); val small = StatsStore(Random(2))
        val g1 = SyntheticTyper(1); val g2 = SyntheticTyper(2)
        while (g1.totalTaps < 40_000) g1.typeWord(big, week)
        while (g2.totalTaps < 8_000) g2.typeWord(small, week)
        val seen = big.sampleSeen + small.sampleSeen
        big.merge(small)
        assertEquals(StatsStore.SAMPLE_CAP, big.sample.size)
        assertEquals(seen, big.sampleSeen)
    }

    @Test fun clearEmptiesEverything() {
        val (d, _) = data(6, taps = 500)
        assertFalse(d.isEmpty()); d.clear(); assertTrue(d.isEmpty())
    }
}
