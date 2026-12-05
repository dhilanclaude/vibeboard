// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The statistics store in segments ([Segments], [SecureStore]): a save writes only the segments that changed, a kill at any phase leaves the old set or the new one, an old
 * build can still read the complete copy, the old single file is converted and kept readable, erase removes everything, and a damaged set falls back to the copy.
 */
class SegmentedStoreTest {
    private val dir = Files.createTempDirectory("segstore").toFile()
    private val file = File(dir, "vibeboard/collect.bin")
    private val cipher = FakeCipher()
    private val week = 202647
    private var wall = 1_000_000_000L
    @AfterTest fun cleanUp() { SecureStore.onSavePhase = null; SecureStore.onBadFile = null; dir.deleteRecursively() }

    private fun empty() = CollectData(StatsStore(java.util.Random(1)), TimingLog { 20779L }, TuningLog { 20779L })
    private fun store(d: CollectData, f: File = file, c: BlobCipher = cipher) = SecureStore(f, c, d, { 20779L }, { wall }, { true }, { wall })
    /** a store of an older build: the same file, no segments (the payload does not know them) */
    private class OldPayload(val data: CollectData) : StorePayload {
        override fun changeCount() = data.changeCount()
        override fun clear() = data.clear()
        override fun encode() = CollectCodec.toGzip(data)
        override fun mergeOlder(bytes: ByteArray): Boolean { data.mergeOlder(CollectCodec.fromGzip(bytes, { 20779L })); return true }
    }
    private fun oldStore(d: CollectData, f: File = file) = SecureStore(f, cipher, OldPayload(d), { wall }, { true }, { wall })
    private fun text(d: CollectData) = CollectCodec.toText(d)

    private class Rig(val data: CollectData, val gen: SyntheticTyper, val tuning: TuningLog)
    private fun fullData(): Rig {
        val gen = SyntheticTyper(3)
        val s = StatsStore(java.util.Random(1))
        while (gen.totalTaps < 100_000) gen.typeWord(s, week)
        val tuning = TuningLog { 20779L }
        repeat(5200) { addEvent(tuning, it) }
        val timing = TimingLog { 20779L }
        repeat(2100) { timing.record("suggest", 1.2f + (it % 7) * 0.1f, 3) }
        return Rig(CollectData(s, timing, tuning), gen, tuning)
    }
    private fun addEvent(tuning: TuningLog, i: Int) {
        val id = tuning.begin(0, 3 + i % 6, List(10) { TuningCandidate(100 + it + i % 13, 1, it, 5, 1, false, if (it == 0) Float.NEGATIVE_INFINITY else -1.5f - (i % 17) * 0.25f, null, if (it == 1) 3 else null) })
        tuning.finish(id, TuningOutcome(i % 10, 0, false, stageMs = listOf("suggest" to 1.5f + (i % 5))))
    }
    private fun typeSome(r: Rig, words: Int, from: Int) { repeat(words) { r.gen.typeWord(r.data.stats, week) }; repeat(words) { addEvent(r.tuning, from + it) } }
    private fun segFiles(d: File = dir) = File(d, "vibeboard").listFiles()!!.filter { it.name.startsWith("collect.bin.s-") && !it.name.endsWith(".tmp") }
    private fun total(fs: List<File>) = fs.sumOf { it.length() }
    private fun copyTo(to: File) { to.deleteRecursively(); dir.copyRecursively(to) }

    @Test fun aSaveWritesOnlyWhatChangedAndTheCopyStaysAsItWas() {
        val r = fullData()
        val s = store(r.data); s.load(); assertTrue(s.save(force = true))
        val firstBytes = s.bytesWritten
        val copy0 = file.readBytes()
        assertEquals(1, s.fullCopies)
        val enc0 = cipher.encrypts
        wall += 60_000
        typeSome(r, 32, 7000)
        val before = s.bytesWritten
        assertTrue(s.save(force = true))
        val wrote = s.bytesWritten - before
        println("SEGMENTS first save wrote $firstBytes bytes, a save after 32 words wrote $wrote bytes (${wrote * 100 / firstBytes} %), ${segFiles().size} segments, ${cipher.encrypts - enc0} keystore operations")
        assertTrue(wrote < file.length() * 50 / 100, "wrote $wrote, a whole file is ${file.length()}")
        assertEquals(1, s.fullCopies, "the complete copy is not due")
        assertTrue(copy0.contentEquals(file.readBytes()), "the copy is as it was")
        assertEquals(1, cipher.encrypts - enc0, "one Keystore operation for the whole save (the manifest's key)")
        val d2 = empty(); assertEquals(SecureStore.State.READY, store(d2).load())
        assertEquals(text(r.data), text(d2))
        // the old segments are gone: only what the manifest names is left
        assertTrue(segFiles().size <= 400)
    }

    @Test fun theCopyIsWrittenAgainWhenItIsOldEnough() {
        val r = fullData()
        val s = store(r.data); s.load(); s.save(force = true)
        val copy0 = file.readBytes()
        wall += SecureStore.FULL_COPY_MS + 1
        typeSome(r, 5, 7000)
        assertTrue(s.save(force = true))
        assertEquals(2, s.fullCopies)
        assertFalse(copy0.contentEquals(file.readBytes()))
        // an old build reads that copy and has all of it
        val d = empty(); assertEquals(SecureStore.State.READY, oldStore(d).load())
        assertEquals(text(r.data), text(d))
    }

    /** a kill at every phase: the files as they are then read as the old state or the new one, never a mix; the complete copy reads in the old way at every phase */
    @Test fun aKillAtEveryPhaseLeavesTheOldSetOrTheNewOne() {
        val r = fullData()
        val s = store(r.data); s.load(); s.save(force = true)
        val oldText = text(r.data)
        wall += 60_000
        typeSome(r, 32, 7000)
        val newText = text(r.data)
        val snaps = ArrayList<Pair<String, File>>()
        var segCount = 0
        SecureStore.onSavePhase = { _, phase ->
            val take = when (phase) { "seg_written" -> { segCount++; segCount == 1 || segCount % 9 == 0 }; else -> true }
            if (take) snaps.add(Pair("$phase#$segCount", File(dir.path + "-k" + snaps.size).also { copyTo(it) }))
        }
        assertTrue(s.save(force = true))
        SecureStore.onSavePhase = null
        assertTrue(segCount > 3, "segments were written: $segCount")
        val phases = snaps.map { it.first.substringBefore('#') }.toSet()
        assertTrue(phases.containsAll(setOf("seg_written", "tmp_open", "tmp_half", "tmp_full", "manifest_written")), "phases $phases")
        var sawOld = false; var sawNew = false
        for ((name, snap) in snaps) {
            val f = File(snap, "vibeboard/collect.bin")
            val d = empty(); assertEquals(SecureStore.State.READY, store(d, f).load(), name)
            val t = text(d)
            assertTrue(t == oldText || t == newText, "a mix of two sets at $name")
            if (t == oldText) sawOld = true else sawNew = true
            // an old build reading the same directory sees the complete copy
            val d2 = empty(); assertEquals(SecureStore.State.READY, oldStore(d2, f).load(), name)
            assertEquals(oldText, text(d2), "the copy at $name")
            snap.deleteRecursively()
        }
        assertTrue(sawOld && sawNew, "the kill points are on both sides of the manifest rename")
        val d3 = empty(); store(d3).load(); assertEquals(newText, text(d3))
    }

    @Test fun aDowngradeKeepsTheCopyAndALaterUpgradeTakesWhatTheOldBuildWrote() {
        val r = fullData()
        val s = store(r.data); s.load(); s.save(force = true)
        val atCopy = text(r.data)
        wall += 60_000
        typeSome(r, 40, 7000)
        s.save(force = true)                                            // segments newer than the copy
        // the old build starts: it has the copy (up to 30 minutes older than the segments) and goes on from it
        val od = empty(); val old = oldStore(od); assertEquals(SecureStore.State.READY, old.load())
        assertEquals(atCopy, text(od), "the downgrade starts from the copy, not from nothing")
        od.stats.count(week, "chars_typed"); od.stats.count(week, "chars_typed")
        wall += 60_000
        assertTrue(old.save(force = true))
        val oldRan = text(od)
        // the new build comes back: the file was written behind its manifest, it is the newer state
        val d = empty(); val again = store(d); assertEquals(SecureStore.State.READY, again.load())
        assertEquals(oldRan, text(d), "the upgrade takes what the old build wrote")
        d.stats.count(week, "chars_typed")
        assertTrue(again.save(force = true))
        val d4 = empty(); store(d4).load(); assertEquals(text(d), text(d4), "and goes on with segments")
    }

    @Test fun theSingleFileOfBeforeIsReadAndConvertedAndKept() {
        val r = fullData()
        val o = oldStore(r.data); o.load(); assertTrue(o.save(force = true))
        val oldBytes = file.readBytes()
        file.setLastModified(wall)                                      // written just now on this test's clock
        val d = empty(); val s = store(d); assertEquals(SecureStore.State.READY, s.load())
        assertEquals(text(r.data), text(d))
        assertTrue(oldBytes.contentEquals(file.readBytes()), "loading changes nothing on disk")
        d.stats.count(week, "chars_typed")
        wall += 60_000
        assertTrue(s.save(force = true))
        assertTrue(File(dir, "vibeboard/collect.bin.m").exists() && segFiles().isNotEmpty(), "segments and a manifest now")
        assertTrue(oldBytes.contentEquals(file.readBytes()), "the old file is the complete copy until it is due")
        val d2 = empty(); store(d2).load(); assertEquals(text(d), text(d2))
    }

    @Test fun aConversionThatFailsLeavesTheOldFileReadable() {
        val r = fullData()
        val o = oldStore(r.data); o.load(); o.save(force = true)
        val oldBytes = file.readBytes()
        val d = empty(); val s = store(d); s.load()
        d.stats.count(week, "chars_typed")
        SecureStore.onSavePhase = { _, phase -> if (phase == "seg_written") throw java.io.IOException("disk full") }
        assertFalse(s.save(force = true))
        SecureStore.onSavePhase = null
        assertNotEquals(null, s.lastError)
        assertTrue(oldBytes.contentEquals(file.readBytes()))
        val d2 = empty(); assertEquals(SecureStore.State.READY, store(d2).load())
        assertEquals(text(r.data), text(d2), "nothing lost: the old file is still what is read")
        assertTrue(s.save(force = true), "and the next save converts")
        assertTrue(File(dir, "vibeboard/collect.bin.m").exists())
    }

    @Test fun aDamagedSegmentFallsBackToTheCopyAndTheNextSaveRepairs() {
        val r = fullData()
        val s = store(r.data); s.load(); s.save(force = true)
        val atCopy = text(r.data)
        wall += 60_000
        typeSome(r, 20, 7000)
        s.save(force = true)
        var bad = 0; SecureStore.onBadFile = { bad++ }
        val victim = segFiles().maxByOrNull { it.length() }!!
        val b = victim.readBytes(); b[b.size / 2] = (b[b.size / 2] + 1).toByte(); victim.writeBytes(b)
        val d = empty(); val s2 = store(d); assertEquals(SecureStore.State.READY, s2.load())
        assertEquals(atCopy, text(d), "the copy is read: what came after it is lost, nothing else")
        assertEquals(1, bad)
        d.stats.count(week, "chars_typed")
        assertTrue(s2.save(force = true))
        val d2 = empty(); store(d2).load(); assertEquals(text(d), text(d2))
    }

    @Test fun eraseRemovesEveryFileAndAnInterruptedEraseIsFinished() {
        val r = fullData()
        val s = store(r.data); s.load(); s.save(force = true)
        wall += 60_000; typeSome(r, 5, 7000); s.save(force = true)
        s.erase()
        assertEquals(emptyList(), File(dir, "vibeboard").listFiles()!!.map { it.name }, "no copy, no manifest, no segment is left")
        val d = empty(); assertEquals(SecureStore.State.READY, store(d).load()); assertTrue(d.isEmpty())
        // a kill after the mark was made: the next load finishes the erase
        val r2 = fullData(); val s2 = store(r2.data); s2.load(); s2.save(force = true)
        File(dir, "vibeboard/collect.bin.m").renameTo(File(dir, "vibeboard/collect.bin.m.erase"))
        val d2 = empty(); assertEquals(SecureStore.State.READY, store(d2).load()); assertTrue(d2.isEmpty())
        assertEquals(emptyList(), File(dir, "vibeboard").listFiles()!!.map { it.name })
    }

    @Test fun aChangeOfTheKeyKindRewritesTheCopyAndTheManifestAndStillReads() {
        val r = fullData()
        cipher.secure = true
        val s = store(r.data); s.load(); s.save(force = true)
        val segs = segFiles().map { it.name }.toSet()
        wall += 60_000; typeSome(r, 3, 7000)
        cipher.secure = false                                           // the lock screen was removed
        assertTrue(s.save(force = true))
        assertEquals(2, s.fullCopies, "the copy is re-encrypted before the old key goes")
        assertEquals(KeyKind.OPEN, s.keyKind)
        assertFalse(KeyKind.LOCKED in cipher.keys)
        val d = empty(); assertEquals(SecureStore.State.READY, store(d).load()); assertEquals(text(r.data), text(d))
        val d2 = empty(); assertEquals(SecureStore.State.READY, oldStore(d2).load()); assertEquals(text(r.data), text(d2), "an old build reads the new copy with the new key")
        assertTrue(segs.isNotEmpty())
    }

    @Test fun aLockedPhoneIsLockedNotUnreadable() {
        val r = fullData()
        val s = store(r.data); s.load(); s.save(force = true)
        cipher.mode = FakeCipher.DecryptMode.LOCKED
        val d = empty(); assertEquals(SecureStore.State.LOCKED, store(d).load())
        cipher.mode = FakeCipher.DecryptMode.NORMAL
        val d2 = empty(); assertEquals(SecureStore.State.READY, store(d2).load()); assertEquals(text(r.data), text(d2))
    }

    @Test fun theSegmentsAreNotInAnAndroidBackup() {
        for (learned in listOf(true, false)) {
            for (n in listOf("vibeboard/collect.bin", "vibeboard/collect.bin.m", "vibeboard/collect.bin.m.erase", "vibeboard/collect.bin.s-0a1b2c3d-00112233445566778899aabbccddeeff"))
                assertFalse(BackupPolicy.included(n, learned), n)
        }
    }

    @Test fun aKeyThatCannotBeUsedFailsTheSaveBeforeAnyFileIsWritten() {
        val r = fullData()
        val s = store(r.data); s.load()
        cipher.failEncrypt = java.security.GeneralSecurityException("no key")
        assertFalse(s.save(force = true))
        assertFalse(File(dir, "vibeboard").exists() && File(dir, "vibeboard").listFiles()!!.isNotEmpty(), "nothing on disk")
        cipher.failEncrypt = null
        assertTrue(s.save(force = true), "and the retry works")
        // a save that fails after some segments were written takes them away again
        typeSome(r, 5, 7000); wall += 60_000
        val before = File(dir, "vibeboard").listFiles()!!.map { it.name }.toSet()
        var n = 0
        SecureStore.onSavePhase = { _, phase -> if (phase == "seg_written" && ++n == 2) throw java.io.IOException("disk full") }
        assertFalse(s.save(force = true))
        SecureStore.onSavePhase = null
        assertEquals(before, File(dir, "vibeboard").listFiles()!!.map { it.name }.toSet(), "the failed save left nothing new")
        val d = empty(); store(d).load()
        assertTrue(d.stats.sample.size > 0)
    }

    @Test fun theTransportCopyIsTheSameWhatEverTheFileLayout() {
        val r = fullData()
        val s = store(r.data); s.load(); s.save(force = true)
        val o = OldPayload(r.data)
        val a = CollectCodec.toText(CollectCodec.fromGzip(s.transportBytes()!!, { 20779L }))
        val b = CollectCodec.toText(CollectCodec.fromGzip(CollectCodec.toGzip(CollectData(r.data.stats.snapshot(withSample = false), TimingLog { 20779L }, TuningLog { 20779L })), { 20779L }))
        assertEquals(b, a)
        assertTrue(o.changeCount() >= 0)
    }
}
