// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LabellerTest {
    private fun targets(r: LabelResult) = r.labels.map { Keys.name(it.target) }.joinToString("")
    private fun pressed(r: LabelResult) = r.labels.map { Keys.name(it.tap.code) }.joinToString("")

    @Test fun plainWordIsLabelledWithItsPressedKeysCaseInsensitively() {
        val r = Labeller.typed(TestKb.taps("hello"), "Hello", autocorrected = false)
        assertEquals(Tier.PLAIN, r.tier); assertEquals(AlignClass.EXACT, r.cls)
        assertEquals("hello", targets(r))
        assertEquals(listOf(PosClass.FIRST, PosClass.INNER, PosClass.INNER, PosClass.INNER, PosClass.LAST), r.labels.map { it.pos })
        assertEquals(4, r.racePairs.size); assertTrue(r.racePairs.none { it.swapped })
    }

    @Test fun autocorrectedTranspositionIsAutoTierAndFeedsTheRaceTable() {
        val r = Labeller.typed(TestKb.taps("teh"), "the", autocorrected = true)
        assertEquals(Tier.AUTO, r.tier); assertEquals(AlignClass.TRANSPOSITION_CROSS, r.cls)
        assertEquals("teh", targets(r)) // each tap keeps the key it hit
        assertTrue(r.labels.drop(1).all { it.swapped }); assertTrue(!r.labels[0].swapped)
        assertEquals(1, r.racePairs.size); assertTrue(r.racePairs[0].swapped)
        assertEquals('e'.code, r.racePairs[0].first.code)
    }

    @Test fun autocorrectedSubstitutionLabelsTheTapWithTheIntendedKey() {
        val r = Labeller.typed(TestKb.taps("hrllo"), "hello", autocorrected = true)
        assertEquals(Tier.AUTO, r.tier); assertEquals(AlignClass.SUB1, r.cls)
        assertEquals("hello", targets(r)); assertEquals("hrllo", pressed(r))
    }

    @Test fun extraTapGetsNoLabelAndBreaksRacePairs() {
        val r = Labeller.typed(TestKb.taps("hwello"), "hello", autocorrected = true)
        assertEquals("hello", targets(r)); assertEquals(5, r.labels.size)
        // pairs only between consecutive taps whose targets are consecutive letters: h-w, w-e skipped
        assertEquals(listOf("el", "ll", "lo"), r.racePairs.map { Keys.name(it.first.code) + Keys.name(it.second.code) })
    }

    @Test fun differentTextWithoutAutocorrectionIsNotLabelled() {
        assertEquals(null, Labeller.typed(TestKb.taps("teh"), "the", autocorrected = false).cls)
    }

    @Test fun autocorrectToUnrelatedWordIsRejected() {
        val r = Labeller.typed(TestKb.taps("teh"), "dog", autocorrected = true)
        assertEquals(AlignClass.REJECTED, r.cls); assertTrue(r.labels.isEmpty()); assertNull(r.tier)
    }

    @Test fun nonLetterTapsAreIgnored() {
        val taps = TestKb.taps("dont").toMutableList()
        taps.add(3, TestKb.tap(Keys.SPACE, 1500)) // not a letter: skipped
        val r = Labeller.typed(taps, "don't", autocorrected = true)
        assertEquals("dont", targets(r)); assertEquals(Tier.PLAIN, r.tier)
    }

    @Test fun pickedCompletionLabelsTypedPrefix() {
        val r = Labeller.picked(TestKb.taps("hel"), "hello")
        assertEquals(Tier.PICK, r.tier); assertEquals("hel", targets(r))
        assertEquals(3, r.labels[0].wordLen)
    }

    @Test fun pickedCompletionWithASlipInThePrefix() {
        val r = Labeller.picked(TestKb.taps("thr"), "there") // r is next to e
        assertEquals(Tier.PICK, r.tier); assertEquals("the", targets(r))
    }

    @Test fun pickedCorrectionOfTheWholeWordIsGold() {
        val r = Labeller.picked(TestKb.taps("helo"), "hello")
        assertEquals(Tier.GOLD, r.tier); assertEquals(AlignClass.MISSED_DOUBLE, r.cls)
        assertEquals(Tier.GOLD, Labeller.picked(TestKb.taps("teh"), "the").tier)
    }

    @Test fun pickedWordEqualToTypedWordIsPlain() {
        assertEquals(Tier.PLAIN, Labeller.picked(TestKb.taps("hello"), "hello").tier)
    }

    @Test fun pickedUnrelatedWordIsRejected() {
        assertEquals(AlignClass.REJECTED, Labeller.picked(TestKb.taps("cat"), "dog").cls)
    }

    @Test fun undoneAutocorrectionIsGoldFromTheTypedLetters() {
        val r = Labeller.undone(TestKb.taps("teh"))
        assertEquals(Tier.GOLD, r.tier); assertEquals("teh", targets(r)); assertEquals(2, r.racePairs.size)
    }

    @Test fun fixRetypeAlignsTheOriginalTapsToTheNewWord() {
        val r = Labeller.fixRetype(TestKb.taps("wprd"), "word") // p is next to o
        assertEquals(Tier.GOLD, r.tier); assertEquals("word", targets(r)); assertEquals("wprd", pressed(r))
        assertEquals(AlignClass.REJECTED, Labeller.fixRetype(TestKb.taps("cat"), "dog").cls)
    }

    @Test fun midWordFixLabelsTheDeletedTapWithTheNeighbouringKey() {
        val deleted = TestKb.tap('p'.code, 1000)
        val l = assertNotNull(Labeller.replacement(deleted, 'o'.code, 4, PosClass.INNER))
        assertEquals('o'.code, l.target); assertEquals('p'.code, l.tap.code)
        assertNull(Labeller.replacement(deleted, 'q'.code, 4, PosClass.INNER)) // not a neighbour
        assertNull(Labeller.replacement(deleted, 'p'.code, 4, PosClass.INNER)) // same key
    }
}
