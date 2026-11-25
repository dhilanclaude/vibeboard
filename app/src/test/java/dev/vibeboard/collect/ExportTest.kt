// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
        assertEquals(0f, e.candidates[1].lmFirstTokenLogprob); assertEquals(null, e.candidates[0].lmFirstTokenLogprob)
        for ((k, c) in d.stats.cells) assertEquals(c.v.toList(), back.stats.cells[k]!!.v.toList())
    }

    @Test fun exportContainsNoTypedTextAndOnlyNumbersAndNames() {
        val (d, _) = data(2, listOf("unlockcode", "mailbox"))
        val text = CollectCodec.toText(d, mapOf("app_version" to "0.1.0"))
        for (w in listOf("unlockcode", "mailbox", "unlock", "ilbox")) assertFalse(text.contains(w), w)
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals(CollectCodec.SCHEMA, root["schema"].toString().toInt())
        assertEquals(setOf("schema", "kind", "app_version", "keys", "profiles", "touch", "tuning", "timing", "battery"), root.keys)
        // the key table maps codes to key names only
        assertTrue(root["keys"]!!.jsonObject.values.all { it.toString().length <= 12 })
    }

    @Test fun profilesAreExportedWithTheirSignatureAndKeyTableAndRoundTrip() {
        val table = listOf(KeyCell('a'.code, 108f, 210f, 108f, 140f), KeyCell('.'.code, 756.5f, 490f, 216f, 140f), KeyCell('5'.code, 540f, 70f, 108f, 140f))
        val g = KeyGeometry(Profile.of(false, 1080, 560, 108f, 140f, "qwerty", signature = GeometrySignature.of(table)),
            table.associate { it.code to floatArrayOf(it.cx, it.cy, it.width, it.height) })
        val stats = StatsStore(); stats.profileId(g)
        val d = CollectData(stats, TimingLog { 20779L }, TuningLog { 20779L })
        val text = CollectCodec.toText(d)
        val root = Json.parseToJsonElement(text).jsonObject
        val p = root["profiles"]!!.jsonArray[0].jsonObject
        assertEquals(GeometrySignature.of(table), p["signature"]!!.jsonPrimitive.content)
        assertEquals(listOf("code", "cx", "cy", "cell_width", "cell_height"), p["key_fields"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(3, p["key_table"]!!.jsonArray.size)
        assertEquals("5", root["keys"]!!.jsonObject["53"]!!.jsonPrimitive.content)               // every key of a table is named
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(text, CollectCodec.toText(back))
        assertEquals(g.profile, back.stats.profiles[0])
        assertEquals(756.5f, back.stats.keyTables[0]!!.first { it.code == '.'.code }.cx)
        assertEquals(216f, back.stats.keyTables[0]!!.first { it.code == '.'.code }.width)
    }

    @Test fun theHitOffsetsInUseAreExportedWithTheProfileAndRoundTrip() {
        val table = listOf(KeyCell('a'.code, 108f, 210f, 108f, 140f), KeyCell('f'.code, 432f, 210f, 108f, 140f))
        val g = KeyGeometry(Profile.of(false, 1080, 560, 108f, 140f, "qwerty", signature = GeometrySignature.of(table)),
            table.associate { it.code to floatArrayOf(it.cx, it.cy, it.width, it.height) })
        val stats = StatsStore(); val id = stats.profileId(g)
        stats.setHitOffsets(id, listOf(HitOffsetRow('a'.code, 3.5f, -12.25f, 40, 9.5f), HitOffsetRow('f'.code, 0f, 0f, 0)))
        val d = CollectData(stats, TimingLog { 20779L }, TuningLog { 20779L })
        val text = CollectCodec.toText(d)
        val p = Json.parseToJsonElement(text).jsonObject["profiles"]!!.jsonArray[0].jsonObject
        assertEquals(listOf("code", "offset_x_px", "offset_y_px", "n", "space_edge_px"), p["hit_fields"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(2, p["hit_offsets"]!!.jsonArray.size)
        val back = CollectCodec.fromText(text, { 20779L })
        assertEquals(text, CollectCodec.toText(back))
        assertEquals(HitOffsetRow('a'.code, 3.5f, -12.25f, 40, 9.5f), back.stats.hitOffsets[0]!![0])
        assertEquals(0f, back.stats.hitOffsets[0]!![1].spaceEdge)
        // merging keeps the offsets of the profile they belong to
        val other = StatsStore(); other.profileId(Profile.of(true, 2000, 800, 200f, 150f, "qwerty")); other.merge(back.stats)
        assertEquals(40, other.hitOffsets[1]!![0].n)
    }

    @Test fun documentsOfVersion1LoadWithoutSignatureAndKeepTheirProfileIds() {
        val old = "{\"schema\":1,\"kind\":\"vibeboard-collect\",\"keys\":{},\"profiles\":[{\"id\":0,\"landscape\":0,\"width_px\":1080,\"height_px\":560,\"pitch_px\":108.0," +
            "\"row_height_px\":140.0,\"layout\":\"qwerty\",\"one_handed\":0,\"split\":0,\"floating\":0,\"number_row\":0}]," +
            "\"touch\":{\"cells\":[],\"confusion\":[],\"race\":{\"rows\":[]},\"counters\":[],\"histograms\":[],\"sample\":{\"seen\":0,\"rows\":[]}}," +
            "\"tuning\":{\"events\":[]},\"timing\":{\"stages\":{},\"ring\":[]}}"
        val d = CollectCodec.fromText(old, { 1L })
        assertEquals(Profile.of(false, 1080, 560, 108f, 140f, "qwerty"), d.stats.profiles.single())
        assertEquals("", d.stats.profiles[0].signature); assertTrue(d.stats.keyTables.isEmpty())
        // the same layout with a signature is another profile, the old one keeps id 0
        val g = KeyGeometry(Profile.of(false, 1080, 560, 108f, 140f, "qwerty", signature = "0123456789abcdef"), mapOf('a'.code to floatArrayOf(1f, 2f, 3f, 4f)))
        assertEquals(1, d.stats.profileId(g)); assertEquals(0, d.stats.profileId(d.stats.profiles[0]))
        assertEquals("", CollectCodec.fromText(CollectCodec.toText(d), { 1L }).stats.profiles[0].signature)
    }

    @Test fun newerSchemaIsRefused() {
        val (d, _) = data(3, taps = 100)
        val text = CollectCodec.toText(d).replaceFirst("\"schema\":${CollectCodec.SCHEMA}", "\"schema\":${CollectCodec.SCHEMA + 1}")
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
