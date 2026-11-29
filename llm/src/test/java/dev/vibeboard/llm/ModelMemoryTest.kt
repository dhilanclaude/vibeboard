// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModelMemoryTest {
    private val mb = 1L shl 20

    @Test fun aSmallFileInPlentyOfMemoryIsFine() {
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(100 * mb, 3000 * mb))
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(230 * mb, ModelMemory.Probe(2000 * mb, lowRam = false)))
    }

    @Test fun aFileThatDoesNotFitIsRefused() {
        // 1 GB file: needs 1.25 GB + 128 MB
        assertEquals(ModelMemory.Verdict.REFUSE, ModelMemory.decide(1024 * mb, 1000 * mb))
        assertEquals(ModelMemory.Verdict.REFUSE, ModelMemory.decide(1024 * mb, 1400 * mb))
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(1024 * mb, 1800 * mb))
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(1024 * mb, 3000 * mb))
    }

    @Test fun theLimitIsExactlyWhatTheLoadNeeds() {
        val file = 400 * mb
        val need = ModelMemory.neededBytes(file)
        assertTrue(need > file + ModelMemory.OVERHEAD_BYTES, "the buffers that scale with the file are counted")
        assertEquals(ModelMemory.Verdict.REFUSE, ModelMemory.decide(file, need - 1))
        assertTrue(ModelMemory.decide(file, need) != ModelMemory.Verdict.REFUSE)
    }

    @Test fun aLowMemoryDeviceIsWarnedAboutAnythingButASmallFile() {
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(500 * mb, 4000 * mb, lowRam = true))
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(100 * mb, 4000 * mb, lowRam = true))
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(500 * mb, 4000 * mb, lowRam = false))
    }

    @Test fun unknownMemoryOrAnEmptyFileHasNoObjection() {
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(5000 * mb, -1L))
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(0L, 10 * mb))
    }

    @Test fun theBundledSizesOfTheKnownModels() {
        // the files the catalog recommends fit a phone with 2 GB free and not one with 300 MB free
        for (f in ModelCatalog.all.map { it.sizeBytes }.filter { it > 0 }) {
            assertTrue(ModelMemory.decide(f, 2048 * mb) != ModelMemory.Verdict.REFUSE, "$f in 2 GB")
            assertEquals(ModelMemory.Verdict.REFUSE, ModelMemory.decide(f, 150 * mb), "$f in 150 MB")
        }
    }

    @Test fun anImplausibleReadingNeverBlocksItOnlyWarns() {
        val total = 8192 * mb
        // 0 free on a phone with 8 GB (the reading some system images give): a warning, never a refusal
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(40 * mb, 0L, false, total))
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(40 * mb, ModelMemory.Probe(0L, false, total)))
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(40 * mb, 0L))   // total unknown too
        // more free than the phone has: not believable
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(40 * mb, Long.MAX_VALUE, false, total))
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(40 * mb, total + 1, false, total))
        // negative: unknown, no objection; an overflowed 32-bit reading is negative
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(40 * mb, -5L, false, total))
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(40 * mb, Int.MIN_VALUE.toLong(), false, total))
        // a huge believable reading is fine
        assertEquals(ModelMemory.Verdict.OK, ModelMemory.decide(40 * mb, 8000 * mb, false, total))
    }

    @Test fun onlyWhatIsCertainRefuses() {
        val total = 2048 * mb
        assertEquals(ModelMemory.Verdict.REFUSE, ModelMemory.decide(3000 * mb, 100L * mb, false, total), "a file larger than the phone's memory")
        assertEquals(ModelMemory.Verdict.REFUSE, ModelMemory.decide(3000 * mb, 0L, false, total), "also when the free reading is bogus")
        assertEquals(ModelMemory.Verdict.WARN, ModelMemory.decide(40 * mb, 0L, false, total), "a small file with a bogus reading is let through")
    }
}
