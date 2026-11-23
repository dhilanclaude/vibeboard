// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.SecureStore
import dev.vibeboard.typing.CorrectionModel.Companion.MID
import dev.vibeboard.typing.CorrectionModel.Companion.START
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Learned corrections without Android: the edit rule, counting, thresholds, positions, fading, undo, the file. Synthetic pairs only. */
class LearnedCorrectionsModelTest {
    private val model = CorrectionModel()
    private var hour = 1000L

    private fun corrected(x: String, y: String, pos: Int = MID) = model.observe(x, y, pos, true, null, hour)
    private fun left(x: String, pos: Int = MID) = model.observe(x, x, pos, false, null, hour)
    private fun undone(x: String, y: String, pos: Int = MID) = model.observe(x, x, pos, false, y, hour)
    private fun kept(x: String, y: String, pos: Int = MID) = model.observe(x, y, pos, false, null, hour)
    private fun auto(x: String, pos: Int = MID) = model.decision(x, pos, hour)?.automatic == true
    private fun offered(x: String, pos: Int = MID) = model.decision(x, pos, hour)?.let { it.offer } == true

    // ---- what counts as a correction

    @Test fun smallEditsOnly() {
        val yes = listOf("wont" to "won't", "shell" to "she'll", "teh" to "the", "becuase" to "because", "recieve" to "receive", "Wont" to "Won't", "thier" to "their")
        val no = listOf("good" to "great", "in" to "on", "gpu" to "GPU", "x" to "y", "abc" to "abc", "cat" to "dogs", "zebra" to "zebra crossing", "a1b" to "a1c")
        for ((x, y) in yes) assertTrue(CorrectionRules.isSmallEdit(x, y), "$x -> $y")
        for ((x, y) in no) assertFalse(CorrectionRules.isSmallEdit(x, y), "$x -> $y")
        assertTrue(CorrectionRules.isCompletion("hel", "hello"))
        assertFalse(CorrectionRules.isCompletion("wont", "won't"))
        assertEquals(1, CorrectionRules.distance("teh", "the", 2))
        assertEquals(3, CorrectionRules.distance("good", "great", 2), "above max: max + 1")
    }

    @Test fun capitalsFollowWhatWasTyped() {
        assertEquals("won't", CorrectionRules.storedForm("Wont", "Won't"), "a capital at the start is not part of the correction")
        assertEquals("won't", CorrectionRules.storedForm("WONT", "WON'T"))
        assertEquals("iPhone", CorrectionRules.storedForm("iphne", "iPhone"), "a capital inside the word is")
        assertEquals("Won't", CorrectionRules.applyCase("Wont", "won't"))
        assertEquals("WON'T", CorrectionRules.applyCase("WONT", "won't"))
        assertEquals("won't", CorrectionRules.applyCase("wont", "won't"))
    }

    // ---- thresholds

    @Test fun threeCorrectionsMakeItAutomaticFewerOnlyOffer() {
        assertNull(model.decision("wont", MID, hour), "nothing stored before the first correction")
        left("wont"); assertEquals(0, model.pairCount(), "typing alone creates nothing")
        corrected("wont", "won't")
        assertTrue(offered("wont") && !auto("wont"), "one correction: offered")
        corrected("wont", "won't")
        assertTrue(offered("wont") && !auto("wont"), "two: offered")
        corrected("wont", "won't")
        assertTrue(auto("wont"), "three in a row: automatic")
        assertEquals("won't", model.decision("Wont", MID, hour)!!.pair.word)
    }

    @Test fun theShareSinceTheFirstCorrectionDecides() {
        corrected("wont", "won't"); left("wont"); corrected("wont", "won't"); corrected("wont", "won't")
        assertTrue(auto("wont"), "3 of 4: automatic")
        left("wont")
        assertFalse(auto("wont"), "3 of 5: not any more")
        assertTrue(offered("wont"))
        repeat(2) { corrected("wont", "won't") }
        assertFalse(auto("wont"), "5 of 7 = 0.71")
        corrected("wont", "won't")
        assertTrue(auto("wont"), "6 of 8")
    }

    @Test fun leftAloneMostOfTheTimeItIsNoLongerOfferedAndFadesOut() {
        corrected("shell", "she'll")
        repeat(3) { left("shell") }
        assertTrue(offered("shell"), "1 of 4: still offered")
        left("shell")
        assertFalse(offered("shell"), "1 of 5: not offered")
        repeat(6) { left("shell") }
        assertEquals(0, model.pairCount(), "1 of 11: dropped")
    }

    @Test fun oneUndoTurnsANewPairOffTwoAnEstablishedOne() {
        repeat(3) { corrected("wont", "won't") }
        assertTrue(auto("wont"))
        undone("wont", "won't")
        assertFalse(auto("wont"), "3 against 3 (an undo counts three times)")
        assertTrue(offered("wont"))
        model.clear()
        repeat(10) { corrected("wont", "won't") }
        undone("wont", "won't"); assertTrue(auto("wont"), "10 against 3")
        undone("wont", "won't"); assertFalse(auto("wont"), "10 against 6")
    }

    @Test fun keptApplicationsKeepItStrongAndOtherOutcomesCountAgainst() {
        repeat(3) { corrected("wont", "won't") }
        repeat(5) { kept("wont", "won't") }
        assertEquals(8.0, model.pairs().single().correctedTotal, 1e-9)
        kept("wont", "wonk") // something else was kept (another correction by the keyboard): against
        assertEquals(1.0, model.pairs().single().leftTotal, 1e-9)
        assertEquals(1, model.pairCount(), "a correction by the keyboard creates nothing")
    }

    // ---- positions

    @Test fun automaticAtASentenceStartOnlySuggestedElsewhere() {
        repeat(3) { corrected("shell", "she'll", START) }
        repeat(5) { left("shell", MID) }
        assertTrue(auto("shell", START), "start: 3 of 3")
        assertFalse(auto("shell", MID)); assertFalse(offered("shell", MID), "elsewhere 0 of 5: not even offered")
        repeat(20) { left("shell", MID) }
        assertTrue(auto("shell", START), "many uses elsewhere do not weaken the start")
    }

    @Test fun aPositionWithLittleEvidenceFallsBackToThePooledCountsButNeedsOneCorrectionThere() {
        repeat(3) { corrected("wont", "won't", MID) }
        assertTrue(auto("wont", MID))
        assertFalse(auto("wont", START), "never corrected at a sentence start: only offered there")
        assertTrue(offered("wont", START))
        corrected("wont", "won't", START)
        assertTrue(auto("wont", START), "one correction at a start, pooled 4 of 4")
        left("wont", START)
        assertTrue(auto("wont", START), "start 1 of 2 does not contradict, pooled 4 of 5")
        left("wont", START)
        assertFalse(auto("wont", START), "start 1 of 3 decides alone now")
    }

    // ---- fading

    @Test fun countsFadeButTheShareStays() {
        repeat(3) { corrected("wont", "won't") }
        assertTrue(auto("wont"))
        hour += (CorrectionModel.HALF_LIFE_DAYS * 24).toLong()
        assertFalse(auto("wont"), "one half-life later 1.5 corrections are left")
        assertTrue(offered("wont"))
        corrected("wont", "won't"); corrected("wont", "won't")
        assertTrue(auto("wont"), "1.5 + 2")
        hour += (CorrectionModel.HALF_LIFE_DAYS * 24 * 12).toLong()
        left("wont")
        assertEquals(0, model.pairCount(), "after a long time without use the pair is gone")
    }

    // ---- someone who means the valid word one time in five

    /** [wantsY] for use i: the user's intention; the keyboard does what the pair says; the user undoes a wrong replacement and corrects a missed one */
    private fun simulate(x: String, y: String, uses: Int, pos: (Int) -> Int = { MID }, wantsY: (Int) -> Boolean): IntArray {
        var wrongAuto = 0; var rightAuto = 0; var manual = 0; var possessiveKept = 0
        for (i in 0 until uses) {
            hour += 3
            val p = pos(i)
            val a = auto(x, p)
            when {
                a && wantsY(i) -> { rightAuto++; kept(x, y, p) }
                a -> { wrongAuto++; undone(x, y, p) }
                wantsY(i) -> { manual++; corrected(x, y, p) }
                else -> { possessiveKept++; left(x, p) }
            }
        }
        return intArrayOf(rightAuto, wrongAuto, manual, possessiveKept)
    }

    @Test fun oneTimeInFiveTheValidWord() {
        // the user means the valid word at random one time in five; 10 runs of 500 uses (3 hours apart: 62 days, 0.7 half-life)
        val tot = IntArray(4)
        for (seed in 1..10) {
            model.clear()
            val rnd = java.util.Random(seed.toLong())
            val r = simulate("shell", "she'll", 500) { rnd.nextDouble() >= 0.2 }
            for (i in 0..3) tot[i] += r[i]
        }
        println("1 in 5 valid word, 10 x 500 uses: automatic right ${tot[0]}, automatic wrong (undone) ${tot[1]}, corrected by hand ${tot[2]}, valid word left ${tot[3]}")
        val possessive = tot[1] + tot[3]; val wanted = tot[0] + tot[2]
        assertTrue(tot[1] * 4 < possessive, "fewer than one valid-word use in four is replaced wrongly: ${tot[1]} of $possessive")
        assertTrue(tot[0] * 10 > wanted, "some of the wanted corrections are made automatically: ${tot[0]} of $wanted")
        assertTrue(tot[0] > tot[1] * 2, "right automatic replacements outnumber wrong ones at least two to one")
    }

    @Test fun oneTimeInTenItStaysAutomatic() {
        val tot = IntArray(4)
        for (seed in 1..10) { model.clear(); val rnd = java.util.Random(100L + seed); val r = simulate("shell", "she'll", 500) { rnd.nextDouble() >= 0.1 }; for (i in 0..3) tot[i] += r[i] }
        println("1 in 10 valid word, 10 x 500 uses: automatic right ${tot[0]}, automatic wrong ${tot[1]}, by hand ${tot[2]}, left ${tot[3]}")
        assertTrue(tot[0] > (tot[0] + tot[2]) * 0.8, "most wanted corrections automatic")
    }

    @Test fun oneTimeInFiveOverallButAlmostNeverAtASentenceStart() {
        // a third of the uses at a sentence start, where the contraction is meant 19 times in 20; elsewhere half and half
        val rnd = java.util.Random(7)
        val starts = BooleanArray(600) { rnd.nextInt(3) == 0 }
        val r = simulate("shell", "she'll", 600, pos = { if (starts[it]) START else MID }) { i -> rnd.nextDouble() < (if (starts[i]) 0.95 else 0.5) }
        println("start 95% contraction, elsewhere 50%, 600 uses: automatic right ${r[0]}, automatic wrong ${r[1]}, by hand ${r[2]}, left ${r[3]}")
        assertTrue(auto("shell", START)); assertFalse(auto("shell", MID))
        assertTrue(r[1] <= 20, "few wrong replacements: ${r[1]}")
        assertTrue(r[0] > 120, "most sentence-start uses corrected automatically: ${r[0]}")
    }

    // ---- the file

    @Test fun roundTripEncryptedAndMergeBelow() {
        val dir: File = createTempDirectory("vbcorr").toFile()
        val cipher = FakeCipher()
        repeat(3) { corrected("wont", "won't", START) }; left("wont", MID); corrected("teh", "the")
        val st = SecureStore(File(dir, "c.bin"), cipher, model, { 0L }, { true })
        st.load(); assertTrue(st.save(force = true))
        assertFalse(String(File(dir, "c.bin").readBytes(), Charsets.ISO_8859_1).contains("won"), "never in plain text on disk")
        val m2 = CorrectionModel()
        assertEquals(SecureStore.State.READY, SecureStore(File(dir, "c.bin"), cipher, m2, { 0L }, { true }).load())
        assertEquals(2, m2.pairCount())
        assertTrue(m2.decision("wont", START, hour)!!.automatic)
        val p = m2.pairs().first { it.typed == "wont" }
        assertEquals(3.0, p.corrected(START), 1e-3); assertEquals(1.0, p.left(MID), 1e-3)
        // a copy merged under what another phone has
        val other = CorrectionModel(); other.observe("wont", "won't", MID, true, null, hour)
        assertTrue(other.mergeOlder(model.encodeForTransport()))
        assertEquals(4.0, other.pairs().first { it.typed == "wont" }.correctedTotal, 1e-3)
        assertFalse(other.mergeOlder("not a store".toByteArray()))
    }

    @Test fun forgetOneAndAll() {
        corrected("wont", "won't"); corrected("teh", "the")
        val p = model.pairs().first { it.typed == "teh" }
        assertTrue(model.forget(p.typed, p.word))
        assertEquals(listOf("wont"), model.pairs().map { it.typed })
        model.clear(); assertTrue(model.isEmpty())
    }

    @Test fun decoderPriorIsTheLogOddsOfTheShare() {
        corrected("wont", "won't"); left("wont")
        val d = assertNotNull(model.decision("wont", MID, hour))
        assertEquals(0.0, d.prior, 1e-9, "1 of 2: no preference")
        corrected("wont", "won't")
        assertTrue(model.decision("wont", MID, hour)!!.prior > 0.5)
    }
}
