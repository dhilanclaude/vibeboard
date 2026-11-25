// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Number-row keys are taps with their own codes and targets; digits in words are aligned like letters. */
class CollectorDigitTest {
    private fun Rig.digitsAndLetters(word: String) = word.count { it.isLetterOrDigit() }

    @Test fun aWordWithDigitsTypedAndCommittedAsTypedIsPlainWithOwnLabels() {
        for (w in listOf("h2o", "2023", "abc123")) {
            val r = Rig()
            r.type(w); r.commitWord(w, typed = w); r.c.flush()
            assertEquals(1L, r.counter(Counter.wordClass(AlignClass.EXACT)), w)
            for (ch in w.toSet()) {
                val expected = w.count { it == ch }
                val got = r.store.cells.filter { (k, _) -> k.target == ch.code && k.tier == Tier.PLAIN }.values.sumOf { it.n + it.far }.toInt()
                assertEquals(expected, got, "$w: $ch")
            }
            assertEquals(0L, r.counter(Counter.WORDS_UNTRACKED))
            assertEquals(w.length.toLong(), r.counter(Counter.CHARS), w)
            assertEquals(0, r.store.confusion.size)
        }
    }

    @Test fun aDigitTapIsNotLabelledOnItsOwnLikeSpaceOrComma() {
        val r = Rig()
        r.tapKey('5'.code)                                   // a digit that is not part of any word
        assertEquals(0, r.store.cells.size)
    }

    @Test fun aDigitSlipCorrectedToTheLetterBelowIsASubstitutionLabelledWithTheLetter() {
        val r = Rig()
        r.type("5he"); r.commitWord("the", CommitSource.TYPED, true, typed = "5he"); r.c.flush()
        assertEquals(3, r.letters(Tier.AUTO))
        assertEquals(1, r.lettersOf('t'.code, Tier.AUTO)); assertEquals(0, r.lettersOf('5'.code, Tier.AUTO))
        assertEquals(mapOf(ConfusionKey(0, r.week, Tier.AUTO, 't'.code, '5'.code) to 1L), r.store.confusion)
        assertEquals(1L, r.counter(Counter.wordClass(AlignClass.SUB1)))
        // the tap is on the center of the 5 key: one row above the center of t
        val cell = r.store.cells.entries.single { it.key.target == 't'.code }.value
        assertTrue(abs(cell.v[TouchCell.SDY] + TestKb.ROW_H / TestKb.P) < 0.01, "dy ${cell.v[TouchCell.SDY]}")
        assertTrue(abs(cell.v[TouchCell.SDX]) < 0.01)
        assertEquals(0L, r.counter(Counter.WORDS_UNTRACKED))
    }

    @Test fun aDigitSlipFixedByTheUserIsAGoldFix() {
        val r = Rig()
        r.type("wha5"); r.commitWord("wha5", typed = "wha5")
        r.tapKey(Keys.BACKSPACE); r.c.composingRestarted("wha5")
        r.c.onCommit("what", CommitSource.PICK, false, 0, typed = "wha5"); r.c.eventDone()
        r.c.flush()
        assertEquals(4, r.letters(Tier.GOLD) + r.lettersOf('5'.code, Tier.GOLD))
        assertEquals(1, r.store.confusion.entries.count { it.key.tier == Tier.GOLD && it.key.target == 't'.code && it.key.pressed == '5'.code })
    }

    @Test fun aDigitTapTooFarFromTheLetterIsRejectedAsNotASlip() {
        val r = Rig()
        r.type("he")
        val r2 = Rig()
        r2.tapKey('5'.code, dxP = 1.2f); r2.c.letterTyped('5'.code); r2.c.eventDone()      // 1.8 P from the center of t
        r2.type("he")
        r2.commitWord("the", CommitSource.TYPED, true, typed = "5he"); r2.c.flush()
        assertEquals(1L, r2.counter(Counter.wordClass(AlignClass.REJECTED)))
        assertEquals(0, r2.letters()); assertEquals(0, r2.store.confusion.size)
    }

    @Test fun aLetterCorrectedToADigitIsHandledTheSameWay() {
        val r = Rig()
        r.type("at"); r.commitWord("a5", CommitSource.TYPED, true, typed = "at"); r.c.flush()   // meant the 5, hit the t below it
        assertEquals(1, r.lettersOf('5'.code, Tier.AUTO)); assertEquals(1, r.lettersOf('a'.code, Tier.AUTO))
        assertEquals(mapOf(ConfusionKey(0, r.week, Tier.AUTO, '5'.code, 't'.code) to 1L), r.store.confusion)
        val cell = r.store.cells.entries.single { it.key.target == '5'.code }.value
        assertTrue(abs(cell.v[TouchCell.SDY] - TestKb.ROW_H / TestKb.P) < 0.01)               // one row below the 5
    }

    @Test fun digitsAreInTheSampleAsPressedAndTargetKeys() {
        val r = Rig()
        r.type("5he"); r.commitWord("the", CommitSource.TYPED, true, typed = "5he"); r.c.flush()
        val s = r.store.sample.single { it.pressed == '5'.code }
        assertEquals('t'.code, s.target)
        assertEquals(Tier.AUTO.ordinal, s.tier)
        assertTrue(r.store.sample.none { it.pressed == Keys.OTHER })
    }

    @Test fun digitKeysAreTargetKeysAndAlignableButNotLetters() {
        assertTrue(Keys.isTargetKey('7'.code) && Keys.isAlignable('7'.code) && !Keys.isLetter('7'.code) && Keys.isDigit('7'.code))
        assertEquals(listOf('t'.code, '2'.code, 'o'.code), Aligner.letters("T2-O").toList())
    }
}
