// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A transient failure to read the segmented store must never cost counts: reading is retried, and while it cannot be read the file set stays as it is (no fallback to the older complete
 * copy, no deletion of segments that are newer than it); what was counted meanwhile is merged below by the load that succeeds, without double counting.
 */
class SegmentedTransientTest {
    private val dir = Files.createTempDirectory("segtrans").toFile()
    private val file = File(dir, "vibeboard/collect.bin")
    private val cipher = FakeCipher()
    private val week = 202647
    private var wall = 1_000_000_000L
    @AfterTest fun cleanUp() { dir.deleteRecursively() }

    private fun empty() = CollectData(StatsStore(java.util.Random(1)), TimingLog { 20779L }, TuningLog { 20779L })
    /** the Keystore fails to decrypt the manifest's key (header "VBM") and only that, while [hiccup] is on: the copy would read fine */
    private var hiccup = false
    private val hic = object : BlobCipher by cipher {
        override fun decrypt(blob: ByteArray, aad: ByteArray, kind: KeyKind): DecryptResult =
            if (hiccup && aad.size >= 3 && aad[2] == 'M'.code.toByte()) DecryptResult.Failed else cipher.decrypt(blob, aad, kind)
    }
    private fun store(d: CollectData) = SecureStore(file, hic, d, { 20779L }, { wall }, { true }, { wall })
    private fun typed(d: CollectData) = d.stats.counterTotal("chars_typed")
    private fun count(d: CollectData, n: Int) { repeat(n) { d.stats.count(week, "chars_typed") } }

    /** 50 counted and saved (the copy), 50 more saved a minute later (segments only, the copy is not due): 100 on disk, 50 in the copy */
    private fun disk100() {
        val d = empty(); val s = store(d); s.load()
        count(d, 50); assertTrue(s.save(force = true))
        wall += 60_000
        count(d, 50); assertTrue(s.save(force = true))
    }

    @Test fun aFailedDecryptOfTheManifestKeepsTheNewerSegmentsAndNothingIsCountedTwice() {
        disk100()
        hiccup = true                                             // the Keystore hiccups for a moment
        val d = empty(); val s = store(d)
        assertEquals(SecureStore.State.UNREADABLE, s.load(), "not read: not a fallback to the 30-minute-old copy")
        count(d, 50)
        wall += 60_000
        assertEquals(false, s.save(force = true), "nothing is written while the set cannot be read")
        hiccup = false                                             // the hiccup is over
        wall += 60_000
        assertTrue(s.save(force = true), "the next save reads the set first, merges it below what was counted since, and writes")
        assertEquals(150L, typed(d), "100 on disk and 50 counted meanwhile")
        val d2 = empty(); assertEquals(SecureStore.State.READY, store(d2).load())
        assertEquals(150L, typed(d2), "and 150 on disk now")
    }

    @Test fun aHiccupThatPassesWithinTheRetriesIsInvisible() {
        disk100()
        val flaky = object : BlobCipher by cipher {
            var fails = 1
            override fun decrypt(blob: ByteArray, aad: ByteArray, kind: KeyKind): DecryptResult =
                if (fails-- > 0) DecryptResult.Failed else cipher.decrypt(blob, aad, kind)
        }
        val d = empty(); val s = SecureStore(file, flaky, d, { 20779L }, { wall }, { true }, { wall })
        assertEquals(SecureStore.State.READY, s.load())
        assertEquals(100L, typed(d))
    }

    @Test fun theSegmentsAreStillThereAfterEveryAttemptThatCouldNotRead() {
        disk100()
        val before = File(dir, "vibeboard").listFiles()!!.map { it.name }.toSet()
        hiccup = true
        val d = empty(); val s = store(d)
        repeat(3) { count(d, 1); s.save(force = true); s.load() }
        assertEquals(before, File(dir, "vibeboard").listFiles()!!.map { it.name }.toSet(), "no file deleted or written")
    }
}
