// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AlignerTest {
    private fun align(typed: String, word: String) = Aligner.align(TestKb.taps(typed), Aligner.letters(word))
    private fun kinds(a: Alignment) = a.ops.map { it.kind }

    @Test fun exactWordIsAllMatches() {
        val a = align("hello", "hello")
        assertEquals(0, a.cost); assertTrue(a.accepted); assertEquals(AlignClass.EXACT, a.cls)
        assertTrue(kinds(a).all { it == OpKind.MATCH })
    }

    @Test fun caseApostropheAndHyphenAreIgnoredInTheWord() {
        assertEquals(AlignClass.EXACT, align("dont", "Don't").cls)
        assertEquals(AlignClass.EXACT, align("wellknown", "well-known").cls)
        assertEquals(listOf('d'.code, 'o'.code, 'n'.code, 't'.code), Aligner.letters("DON'T").toList())
    }

    @Test fun substitutionToAdjacentKey() {
        val a = align("hrllo", "hello") // r is next to e
        assertEquals(1, a.cost); assertTrue(a.accepted); assertEquals(AlignClass.SUB1, a.cls)
        assertEquals(OpKind.SUB, a.ops[1].kind)
        assertEquals(listOf(0, 1, 2, 3, 4), a.targetIndexPerTap(5).toList())
    }

    @Test fun substitutionToDistantKeyIsRejected() {
        val a = align("hpllo", "hello") // p is 7 keys from e: a different word, not a slip
        assertEquals(1, a.cost); assertEquals(1, a.farSubs); assertFalse(a.accepted); assertEquals(AlignClass.REJECTED, a.cls)
    }

    @Test fun substitutionWithinThresholdUsesTouchPointNotKeyCentre() {
        // typed 'r' but the finger was almost on e: close to the target
        val near = TestKb.taps("hello").toMutableList()
        near[1] = TestKb.tap('e'.code, 1200, dxP = 0.4f, pressed = 'r'.code)
        assertTrue(Aligner.align(near, Aligner.letters("hello")).accepted)
        // pressed 'e' correctly in the word but aimed far away is irrelevant; a far touch for a wrong key is rejected
        val far = TestKb.taps("hello").toMutableList()
        far[1] = TestKb.tap('e'.code, 1200, dxP = 2.0f, pressed = 'r'.code) // 2 P right of e's centre
        assertFalse(Aligner.align(far, Aligner.letters("hello")).accepted)
    }

    @Test fun missedDoubleLetter() {
        val a = align("helo", "hello")
        assertEquals(1, a.cost); assertEquals(AlignClass.MISSED_DOUBLE, a.cls)
        assertEquals(1, a.ops.count { it.kind == OpKind.MISSED })
    }

    @Test fun missedOtherLetter() {
        val a = align("hllo", "hello")
        assertEquals(AlignClass.MISSED_OTHER, a.cls)
    }

    @Test fun extraRepeatedTapIsTheLaterOne() {
        val a = align("helllo", "hello")
        assertEquals(AlignClass.EXTRA_REPEAT, a.cls)
        assertEquals(4, a.ops.single { it.kind == OpKind.EXTRA }.tap) // taps h e l l l o: the third l
        assertEquals(listOf(0, 1, 2, 3, -1, 4), a.targetIndexPerTap(6).toList())
    }

    @Test fun extraTapOnAdjacentKeyAndOnOtherKey() {
        assertEquals(AlignClass.EXTRA_ADJACENT, align("hwello", "hello").cls) // w is next to e
        assertEquals(AlignClass.EXTRA_OTHER, align("hzello", "hello").cls)
    }

    @Test fun transpositionSameAndCrossSide() {
        val cross = align("teh", "the") // e is left, h is right
        assertEquals(1, cross.cost); assertEquals(AlignClass.TRANSPOSITION_CROSS, cross.cls)
        assertEquals(OpKind.TRANSPOSE, cross.ops[1].kind)
        assertEquals(listOf(0, 2, 1), cross.targetIndexPerTap(3).toList()) // each tap labelled with the key it hit
        assertEquals(AlignClass.TRANSPOSITION_SAME, align("aw", "wa").cls) // a and w are both left
    }

    @Test fun transpositionBeatsTwoSubstitutions() {
        val a = align("ba", "ab")
        assertEquals(1, a.cost)
    }

    @Test fun severalErrorsAllowedOnlyInLongWords() {
        assertFalse(align("hxxlo", "hello").accepted)          // 2 errors in 5 letters: not allowed
        val a = align("accomodatoin", "accommodation")          // 13 letters: up to 3
        assertTrue(a.accepted, "cost ${a.cost}")
        assertEquals(AlignClass.SEVERAL, a.cls)
    }

    @Test fun differentWordIsRejected() {
        val a = align("teh", "dog")
        assertFalse(a.accepted); assertEquals(AlignClass.REJECTED, a.cls)
        assertFalse(align("cat", "elephant").accepted)
    }

    @Test fun shortWordsAllowOneError() {
        assertTrue(align("s", "a").accepted)
        assertTrue(align("ca", "cat").accepted)
        assertFalse(align("cx", "dog").accepted)
    }

    @Test fun tiesPreferAlignmentWithoutFarSubstitution() {
        // "asd" vs "ad"... "ba" typed for "a": either (sub b->a far? b is far from a) or (extra b + match a)
        val a = align("ba", "a")
        assertTrue(a.accepted)
        assertEquals(0, a.farSubs)
        assertEquals(listOf(OpKind.EXTRA, OpKind.MATCH), kinds(a))
    }

    @Test fun tieBreakDoesNotDependOnTouchPositions() {
        val taps1 = TestKb.taps("helllo")
        val taps2 = TestKb.taps("helllo").toMutableList()
        taps2[3] = TestKb.tap('l'.code, 1600, dxP = 0.3f); taps2[4] = TestKb.tap('l'.code, 1800, dxP = -0.3f)
        val w = Aligner.letters("hello")
        assertEquals(Aligner.align(taps1, w).ops.map { it.kind to it.tap }, Aligner.align(taps2, w).ops.map { it.kind to it.tap })
    }

    @Test fun emptyAndOverlongInputsAreRejected() {
        assertFalse(Aligner.align(emptyList(), Aligner.letters("a")).accepted)
        assertFalse(Aligner.align(TestKb.taps("a"), IntArray(0)).accepted)
        assertFalse(Aligner.align(TestKb.taps("a".repeat(60)), Aligner.letters("a".repeat(60))).accepted)
    }

    @Test fun targetsWithoutAKeyOnTheLayoutCannotBeSubstituted() {
        assertFalse(align("cafe", "café").accepted)    // é has no key here: not a motor slip
        assertTrue(align("cafe", "cafe").accepted)
    }
}
