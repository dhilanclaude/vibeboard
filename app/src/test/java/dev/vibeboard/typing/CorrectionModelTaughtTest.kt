// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.SecureStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the review screen teaches the learned-corrections model: the block list, protected strings and taught pairs, their undo and storage. */
class CorrectionModelTaughtTest {
    private val start = CorrectionModel.START
    private val mid = CorrectionModel.MID
    private val h = 1000L

    private fun learned(m: CorrectionModel, typed: String, word: String, times: Int, pos: Int = mid) =
        repeat(times) { m.observe(typed, word, pos, true, null, h) }

    @Test fun aBlockedPairIsNeverMadeOrLearnedAgainUntilUnblocked() {
        val m = CorrectionModel()
        learned(m, "form", "from", 3)
        assertTrue(assertNotNull(m.decision("form", mid, h)).automatic)
        assertTrue(m.block("form", "from"))
        assertFalse(m.block("Form", "FROM"), "the same pair, case aside")
        assertTrue(m.blocks("form", "from")); assertTrue(m.blocks("Form", "From"))
        assertFalse(m.blocks("form", "foam")); assertFalse(m.blocks("form", "form"), "leaving the typed string is never blocked")
        assertNull(m.decision("form", mid, h), "the pair is not used while blocked")
        // a new correction to the blocked word does not create the pair again (after forgetting it)
        m.forget("form", "from")
        learned(m, "form", "from", 3)
        assertEquals(0, m.pairCount())
        assertTrue(m.unblock("form", "from"))
        learned(m, "form", "from", 3)
        assertTrue(assertNotNull(m.decision("form", mid, h)).automatic)
    }

    @Test fun aProtectedStringIsChangedByNothing() {
        val m = CorrectionModel()
        learned(m, "teh", "the", 4)
        assertTrue(m.protect("teh"))
        assertTrue(m.blocks("teh", "the")); assertTrue(m.blocks("TEH", "ten")); assertTrue(m.blocks("teh", "te h"))
        assertNull(m.decision("teh", mid, h))
        assertTrue(m.unprotect("teh"))
        assertFalse(m.blocks("teh", "the"))
        assertNotNull(m.decision("teh", mid, h))
    }

    @Test fun aTaughtPairIsAutomaticAtOnceInItsPositionAndStaysSoForWeeks() {
        val m = CorrectionModel()
        val added = m.teach("hiw", "his", mid, h)
        assertEquals(CorrectionModel.TAUGHT_CORRECTIONS, added, 1e-9)
        val d = assertNotNull(m.decision("hiw", mid, h))
        assertTrue(d.automatic); assertEquals("his", d.pair.word); assertTrue(d.pair.taught)
        assertFalse(m.decision("hiw", start, h)?.automatic ?: false, "the other position is not automatic from one teaching")
        assertTrue(assertNotNull(m.decision("hiw", mid, h + 24 * 45)).automatic, "still automatic after 45 days")
        assertEquals(1, m.taughtCount())
    }

    @Test fun teachingOutweighsWhatWasCountedAgainstAndItsUndoIsExact() {
        val m = CorrectionModel()
        learned(m, "wont", "won't", 1)
        repeat(3) { m.observe("wont", "wont", mid, false, null, h) }      // left three times
        val p = m.pairs().single()
        val c0 = p.corrected(mid); val k0 = p.left(mid)
        val added = m.teach("wont", "won't", mid, h)
        assertTrue(added > 0)
        assertTrue(assertNotNull(m.decision("wont", mid, h)).automatic, "three times what is against it, at least 4")
        assertTrue(p.corrected(mid) >= 3 * p.left(mid))
        assertTrue(m.untaught("wont", "won't", mid, added))
        assertEquals(c0, m.pairs().single().corrected(mid), 1e-9); assertEquals(k0, m.pairs().single().left(mid), 1e-9)
        assertFalse(m.pairs().single().taught)
        // a pair that only exists because it was taught goes with its undo
        val a2 = m.teach("hiw", "his", start, h)
        assertTrue(m.untaught("hiw", "his", start, a2))
        assertNull(m.decision("hiw", start, h)); assertEquals(1, m.pairCount())
    }

    @Test fun theNewestInstructionWins() {
        val m = CorrectionModel()
        m.block("hiw", "his"); m.protect("hiw")
        assertTrue(m.teach("hiw", "his", mid, h) > 0)
        assertFalse(m.isBlocked("hiw", "his")); assertFalse(m.isProtected("hiw"))
        assertTrue(m.teach("hiw", "hiw", mid, h) < 0, "nothing to teach: the same string")
        assertTrue(m.teach("hiw", "a b", mid, h) < 0, "a pair is one word")
    }

    @Test fun storedAndReadBackOlderReadersSkipTheNewLines() {
        val m = CorrectionModel()
        learned(m, "form", "from", 2)
        m.teach("hiw", "his", mid, h)
        m.block("tge", "the"); m.block("cst", "c st"); m.protect("ttyping")
        val bytes = m.encode()
        val text = String(SecureStore.gunzip(bytes), Charsets.UTF_8)
        assertTrue(text.startsWith("VBCORR1\n"), "the header is unchanged: an older app still reads the pairs")
        // what an older reader takes: the lines with seven fields, which are the pairs only
        assertEquals(2, text.split('\n').count { it.split('\t').size == 7 })
        val back = CorrectionModel()
        assertTrue(back.mergeOlder(bytes))
        assertEquals(2, back.pairCount())
        assertTrue(back.pairs().single { it.typed == "hiw" }.taught)
        assertFalse(back.pairs().single { it.typed == "form" }.taught)
        assertTrue(back.blocks("tge", "the")); assertTrue(back.blocks("cst", "c st")); assertTrue(back.isProtected("ttyping"))
        assertEquals(listOf("cst" to "c st", "tge" to "the"), back.blockedPairs())
        assertEquals(listOf("ttyping"), back.protectedWords())
        back.clear()
        assertEquals(0, back.blockedCount()); assertEquals(0, back.protectedCount()); assertEquals(0, back.pairCount())
    }

    @Test fun anImportAddsToWhatIsInMemory() {
        val disk = CorrectionModel(); disk.block("tge", "the"); disk.protect("ttyping")
        val mem = CorrectionModel(); mem.block("wierd", "weird")
        assertTrue(mem.mergeOlder(disk.encode()))
        assertTrue(mem.isBlocked("tge", "the")); assertTrue(mem.isBlocked("wierd", "weird")); assertTrue(mem.isProtected("ttyping"))
        assertEquals("wierd" to "weird", mem.blockedPairs().first(), "the newest first")
    }
}
