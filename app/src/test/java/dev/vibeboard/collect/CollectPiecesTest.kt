// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The statistics file is written as a gzip stream of members whose long lists are pieces kept from the last save ([PieceCache]): the text is the plain document's, the
 * pieces that did not change are not compressed again, a row that changed after it was written is, and a kill at any moment of a save leaves the old file or the new one.
 */
class CollectPiecesTest {
    private val dir = Files.createTempDirectory("pieces").toFile()
    @AfterTest fun cleanUp() { SecureStore.onSavePhase = null; dir.deleteRecursively() }
    private val week = 202647

    private fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(b.inputStream()).use { it.readBytes() }

    private class Rig(val data: CollectData, val gen: SyntheticTyper, val tuning: TuningLog, val timing: TimingLog)
    private fun fullData(): Rig {
        val gen = SyntheticTyper(3)
        val s = StatsStore(java.util.Random(1))
        while (gen.totalTaps < 100_000) gen.typeWord(s, week)
        val tuning = TuningLog { 20000L }
        repeat(5200) { addEvent(tuning, it) }
        val timing = TimingLog { 20000L }
        repeat(2100) { timing.record("suggest", 1.2f + (it % 7) * 0.1f, 3) }
        return Rig(CollectData(s, timing, tuning), gen, tuning, timing)
    }
    private fun addEvent(tuning: TuningLog, i: Int) {
        val id = tuning.begin(0, 3 + i % 6, List(10) { TuningCandidate(100 + it + i % 13, 1, it, 5, 1, false, if (it == 0) Float.NEGATIVE_INFINITY else -1.5f - (i % 17) * 0.25f, null, if (it == 1) 3 else null) })
        tuning.finish(id, TuningOutcome(i % 10, 0, false, stageMs = listOf("suggest" to 1.5f + (i % 5))))
    }

    @Test fun theStreamOfMembersReadsAsTheSameDocument() {
        val r = fullData()
        val cache = PieceCache()
        val plain = gunzip(CollectCodec.toGzip(r.data))
        val cold = CollectCodec.toGzipCached(r.data, cache)
        assertContentEquals(plain, gunzip(cold), "cold cache")
        assertTrue(cache.misses > 50, "cold (repeated rows may still be shared): ${cache.hits} reused, ${cache.misses} compressed")
        val warm = CollectCodec.toGzipCached(r.data, cache)
        assertContentEquals(plain, gunzip(warm), "warm cache")
        assertTrue(cache.misses == 0 && cache.hits > 50, "unchanged: ${cache.hits} reused, ${cache.misses} compressed")
        assertContentEquals(cold, warm, "the same bytes")
        val back = CollectCodec.fromGzip(warm, { 20000L })
        assertEquals(CollectCodec.toText(r.data), CollectCodec.toText(back))
        println("PIECES size plain ${CollectCodec.toGzip(r.data).size} members ${cold.size} (${cold.size * 100 / CollectCodec.toGzip(r.data).size} %), pieces ${cache.hits}, kept ${cache.size()} bytes")
    }

    @Test fun aSaveAfterSomeTypingCompressesOnlyWhatChanged() {
        val r = fullData()
        val cache = PieceCache()
        CollectCodec.toGzipCached(r.data, cache)
        // about 32 words: 160 more word events, new taps in the reservoir, timing events
        var w = 0
        while (w < 32) { r.gen.typeWord(r.data.stats, week); w++ }
        repeat(32) { addEvent(r.tuning, 6000 + it) }
        repeat(60) { r.timing.record("suggest", 2.0f, 4) }
        val again = CollectCodec.toGzipCached(r.data, cache)
        assertContentEquals(gunzip(CollectCodec.toGzip(r.data)), gunzip(again))
        val total = cache.charsReused + cache.charsCompressed
        assertTrue(cache.charsReused * 100 / total >= 80, "reused ${cache.charsReused} of $total characters (${cache.hits} pieces reused, ${cache.misses} compressed)")
        println("PIECES after 32 words: reused ${cache.charsReused * 100 / total} % of the characters (${cache.hits} pieces reused, ${cache.misses} compressed)")
    }

    @Test fun aRowThatChangedAfterItWasWrittenIsWrittenAgain() {
        val r = fullData()
        val cache = PieceCache()
        CollectCodec.toGzipCached(r.data, cache)
        val ev = r.tuning.ring.toList()
        ev[1000].ref = 4242                              // a late field of an old word event (the review screen shares a number with it)
        ev[2500].taught = intArrayOf(1, 0, 1, 2, 0)
        val again = CollectCodec.toGzipCached(r.data, cache)
        val text = String(gunzip(again), Charsets.UTF_8)
        assertContentEquals(gunzip(CollectCodec.toGzip(r.data)), gunzip(again))
        assertTrue(text.contains(",4242,null]"), "the changed number is in the file")
        assertTrue(cache.misses in 1..6, "only the pieces holding them were compressed again: ${cache.misses}")
    }

    @Test fun smallAndEmptyStoresAreTheSameDocumentToo() {
        val d = CollectData(StatsStore(java.util.Random(1)), TimingLog { 1L }, TuningLog { 1L })
        val cache = PieceCache()
        assertContentEquals(gunzip(CollectCodec.toGzip(d)), gunzip(CollectCodec.toGzipCached(d, cache)))
        val gen = SyntheticTyper(5); repeat(3) { gen.typeWord(d.stats, week) }
        d.timing.record("suggest", 1f, 1)
        assertContentEquals(gunzip(CollectCodec.toGzip(d)), gunzip(CollectCodec.toGzipCached(d, cache)))
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(CollectCodec.fromGzip(CollectCodec.toGzipCached(d, cache), { 1L })))
    }

    private val cipher = FakeCipher()
    private fun store(d: CollectData, f: File) = SecureStore(f, cipher, d, { 20779L }, { 1_000_000L }, { true })

    /** a kill at every phase of a save of a full-size store (the pieces are made before the file is touched): the old file complete, the new one complete, never a mix */
    @Test fun aKillAtEveryPhaseOfAFullSizeSaveLeavesTheOldFileWhole() {
        val r = fullData()
        val file = File(dir, "vibeboard/collect.bin")
        val s = store(r.data, file); s.load(); assertTrue(s.save(force = true))
        val old = file.readBytes()
        repeat(20) { r.gen.typeWord(r.data.stats, week) }
        repeat(32) { addEvent(r.tuning, 7000 + it) }
        val snaps = LinkedHashMap<String, File>()
        SecureStore.onSavePhase = { _, phase -> snaps[phase] = File(dir.path + "-" + phase).also { it.deleteRecursively(); dir.copyRecursively(it) } }
        assertTrue(s.save(force = true))
        SecureStore.onSavePhase = null
        assertTrue(snaps.keys.containsAll(setOf("seg_written", "tmp_open", "tmp_half", "tmp_full", "manifest_written")), "${snaps.keys}")
        for ((phase, snap) in snaps) {
            assertContentEquals(old, File(snap, "vibeboard/collect.bin").readBytes(), "the complete copy at $phase")
            val d2 = CollectData(StatsStore(java.util.Random(1)), TimingLog { 20779L }, TuningLog { 20779L })
            assertEquals(SecureStore.State.READY, store(d2, File(snap, "vibeboard/collect.bin")).load(), phase)
            assertEquals(TuningLog.RING_CAPACITY, d2.tuning.ring.size(), phase)
            snap.deleteRecursively()
        }
        val d3 = CollectData(StatsStore(java.util.Random(1)), TimingLog { 20779L }, TuningLog { 20779L })
        assertEquals(SecureStore.State.READY, store(d3, file).load())
        assertEquals(CollectCodec.toText(r.data), CollectCodec.toText(d3), "the complete save is the new file, and it reads back as what was saved")
    }
}
