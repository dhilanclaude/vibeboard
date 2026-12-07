// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Crash-state matrix of the segmented statistics store: a kill (a copy of the directory taken at the phase) or a failed write (an exception at the phase) at every step of a save,
 * the copy due or not, then a load into a store that already counted since the start. What is loaded is the old state or the new one plus what was counted since the start, never a
 * sum of the two (a segment loaded twice, or merged with the complete copy) and never less.
 */
class VbHunt6DStoreTest {
    private val dir = Files.createTempDirectory("vbh6d").toFile()
    private val file = File(dir, "vibeboard/collect.bin")
    private val cipher = FakeCipher()
    private val week = 202647
    private var wall = 1_000_000_000L
    @AfterTest fun cleanUp() { SecureStore.onSavePhase = null; SecureStore.onBadFile = null; dir.deleteRecursively() }

    private fun empty() = CollectData(StatsStore(java.util.Random(1)), TimingLog { 20779L }, TuningLog { 20779L })
    private fun store(d: CollectData, f: File = file, c: BlobCipher = cipher) = SecureStore(f, c, d, { 20779L }, { wall }, { true }, { wall })
    private fun chars(d: CollectData) = d.stats.counter(week, "chars_typed")
    private fun late(d: CollectData) = d.stats.counter(week, "dual.pred.late")
    private fun segFiles(d: File) = File(d, "vibeboard").listFiles()!!.filter { it.name.startsWith("collect.bin.s-") }
    private fun copyTo(to: File) { to.deleteRecursively(); dir.copyRecursively(to) }

    /** a store with some words (counters and a tap sample) saved once, with the copy written */
    private fun seeded(): Pair<CollectData, SecureStore> {
        val d = empty()
        val gen = SyntheticTyper(3)
        while (gen.totalTaps < 3000) gen.typeWord(d.stats, week)
        d.stats.count(week, "chars_typed", 100)
        d.stats.count(week, "dual.pred.late", 5)
        val s = store(d); s.load(); assertTrue(s.save(force = true))
        return d to s
    }

    private fun typeMore(d: CollectData) {
        val gen = SyntheticTyper(9)
        while (gen.totalTaps < 600) gen.typeWord(d.stats, week)
        d.stats.count(week, "chars_typed", 50)
        d.stats.count(week, "dual.pred.late", 2)
    }

    private fun checkSnapshots(snaps: List<Pair<String, File>>, expectOld: Long, expectNew: Long, lateOld: Long, lateNew: Long) {
        var sawOld = false; var sawNew = false
        for ((name, snap) in snaps) {
            val f = File(snap, "vibeboard/collect.bin")
            val d = empty(); d.stats.count(week, "chars_typed", 7); d.stats.count(week, "dual.pred.late", 1)   // counted since the start, before the load
            val s = store(d, f)
            assertEquals(SecureStore.State.READY, s.load(), name)
            val c = chars(d)
            assertTrue(c == expectOld + 7 || c == expectNew + 7, "chars_typed after a kill at $name: $c (old $expectOld, new $expectNew, plus 7 since the start)")
            val l = late(d)
            assertTrue((c == expectOld + 7 && l == lateOld + 1) || (c == expectNew + 7 && l == lateNew + 1), "dual.pred.late after a kill at $name: $l with chars $c")
            if (c == expectOld + 7) sawOld = true else sawNew = true
            // the next save and a restart keep exactly that
            d.stats.count(week, "chars_typed", 3)
            wall += 61_000
            assertTrue(s.save(force = true), name)
            val d2 = empty(); assertEquals(SecureStore.State.READY, store(d2, f).load(), name)
            assertEquals(c + 3, chars(d2), "after the next save and a restart ($name)")
            assertEquals(l, late(d2), "dual.pred.late after the next save and a restart ($name)")
            // no segment is left that the manifest does not name: the count equals that of a clean save of the same data
            val clean = File(dir.path + "-clean"); clean.deleteRecursively()
            val d3 = empty(); val s3 = store(d3, File(clean, "vibeboard/collect.bin")); s3.load(); d3.stats.merge(d2.stats); s3.save(force = true)
            assertEquals(segFiles(clean).size, segFiles(snap).size, "segment files left after the next save ($name)")
            clean.deleteRecursively()
            snap.deleteRecursively()
        }
        assertTrue(sawOld || sawNew)
    }

    @Test fun aKillAtEveryStepOfASaveGivesTheOldStateOrTheNewNeverASum() {
        for (copyDue in listOf(false, true)) {
            dir.deleteRecursively(); dir.mkdirs()
            val (d, s) = seeded()
            val old = chars(d); val oldLate = late(d)
            wall += if (copyDue) 31 * 60_000L else 61_000L
            typeMore(d)
            val new = chars(d); val newLate = late(d)
            val snaps = ArrayList<Pair<String, File>>()
            var seg = 0
            SecureStore.onSavePhase = { _, phase ->
                val take = if (phase == "seg_written") { seg++; seg == 1 || seg % 6 == 0 } else true
                if (take) snaps.add("$phase#$seg copyDue=$copyDue" to File(dir.path + "-k" + snaps.size).also { copyTo(it) })
            }
            assertTrue(s.save(force = true))
            SecureStore.onSavePhase = null
            if (copyDue) assertTrue(snaps.any { it.first.startsWith("full_written") }, "the copy was written in this save")
            checkSnapshots(snaps, old, new, oldLate, newLate)
        }
    }

    @Test fun aFailedWriteAtEveryStepLeavesAStoreThatTheNextSaveCompletes() {
        for (copyDue in listOf(false, true)) {
            // the phases of one save, counted on a dry run
            dir.deleteRecursively(); dir.mkdirs()
            val (d0, s0) = seeded()
            wall += if (copyDue) 31 * 60_000L else 61_000L
            typeMore(d0)
            val names = ArrayList<String>()
            SecureStore.onSavePhase = { _, p -> names.add(p) }
            s0.save(force = true); SecureStore.onSavePhase = null
            val phases = names.size
            assertTrue(phases > 3)
            // after the manifest is renamed nothing in the save can throw (the phase "manifest_written" is only a test observer): not injected
            for (failAt in 1..phases) {
                if (names[failAt - 1] == "manifest_written") continue
                dir.deleteRecursively(); dir.mkdirs()
                val (d, s) = seeded()
                val old = chars(d)
                wall += if (copyDue) 31 * 60_000L else 61_000L
                typeMore(d)
                val new = chars(d)
                var n = 0
                SecureStore.onSavePhase = { _, _ -> if (++n == failAt) throw IOException("injected") }
                assertTrue(!s.save(force = true), "the save $failAt of $phases failed")
                SecureStore.onSavePhase = null
                // a restart now: the old state or the new one
                val snap = File(dir.path + "-f"); copyTo(snap)
                val dr = empty(); assertEquals(SecureStore.State.READY, store(dr, File(snap, "vibeboard/collect.bin")).load())
                assertTrue(chars(dr) == old || chars(dr) == new, "after a failed write at $failAt: ${chars(dr)} (old $old, new $new)")
                snap.deleteRecursively()
                // the same process goes on, counts more, saves again (soon, or much later)
                d.stats.count(week, "chars_typed", 11)
                wall += 61_000
                assertTrue(s.save(force = true), "the retry after $failAt")
                val d2 = empty(); assertEquals(SecureStore.State.READY, store(d2).load())
                assertEquals(new + 11, chars(d2), "counters after a failed write at $failAt (copyDue=$copyDue) and the retry")
                assertEquals(CollectCodec.toText(d), CollectCodec.toText(d2), "the document after $failAt (copyDue=$copyDue)")
            }
        }
    }

    @Test fun aMissingOrCutOffManifestFallsBackToTheCopyAndLosesOnlyWhatCameAfterIt() {
        val (d, s) = seeded()
        val atCopy = chars(d)
        wall += 61_000; typeMore(d); assertTrue(s.save(force = true))
        val m = File(file.path + ".m")
        for (kind in listOf("missing", "cut", "empty")) {
            val snap = File(dir.path + "-m"); copyTo(snap)
            val mf = File(snap, "vibeboard/collect.bin.m")
            when (kind) { "missing" -> mf.delete(); "cut" -> mf.writeBytes(m.readBytes().copyOf(m.length().toInt() / 2)); else -> mf.writeBytes(ByteArray(0)) }
            val dd = empty(); dd.stats.count(week, "chars_typed", 7)
            assertEquals(SecureStore.State.READY, store(dd, File(snap, "vibeboard/collect.bin")).load(), kind)
            assertEquals(atCopy + 7, chars(dd), "the copy plus what was counted since the start ($kind)")
            snap.deleteRecursively()
        }
    }

    @Test fun aStoreThatCannotBeDecryptedCountsNoBadFileAtEveryLoadAttempt() {
        val (d, s) = seeded()
        wall += 61_000; typeMore(d); assertTrue(s.save(force = true))
        var bad = 0; SecureStore.onBadFile = { bad++ }
        val c = FakeCipher().also { it.keys.addAll(cipher.keys); it.mode = FakeCipher.DecryptMode.FAILED }
        val s2 = store(empty(), file, c)
        repeat(5) { assertEquals(SecureStore.State.UNREADABLE, s2.load()) }
        assertEquals(0, bad, "nothing was set aside: store_bad must not count it (it counted $bad times for five attempts)")
    }
}
