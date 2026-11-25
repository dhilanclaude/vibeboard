// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A tap on a letter key at the place of a space between two words is a space the user missed; a tap on the bar can be a missed letter. */
class SpaceLabelTest {
    /** Taps for [word], each on the key of its letter; [replace] swaps the tap with an index for a tap on another key at an offset in P. */
    private fun taps(word: String, replace: Map<Int, Triple<Int, Float, Float>> = emptyMap()): List<Tap> {
        val l = TapLinker()
        return word.mapIndexed { i, c ->
            val r = replace[i]
            val t = if (r == null) TestKb.tap(c.code, 1000L + i * 200L) else TestKb.tap(r.first, 1000L + i * 200L, r.second, r.third)
            t.also { l.link(it) }
        }
    }

    private val b = 'b'.code

    // ---- aligner

    @Test fun spaceBoundariesAreTheLetterCountsBeforeEachSpaceBetweenWords() {
        assertEquals(setOf(5), Aligner.spaceBoundaries("hello world"))
        assertEquals(setOf(2, 5), Aligner.spaceBoundaries("so you  go"))
        assertEquals(emptySet(), Aligner.spaceBoundaries("hello"))
        assertEquals(emptySet(), Aligner.spaceBoundaries(" hello "))
        assertEquals(setOf(5), Aligner.spaceBoundaries("hello, world"))
    }

    @Test fun anExtraTapIsAtTheLetterIndexWhereItHappens() {
        val a = Aligner.align(taps("hellobworld"), Aligner.letters("hello world"))
        assertEquals(1, a.cost); assertTrue(a.accepted)
        val k = a.ops.indexOfFirst { it.kind == OpKind.EXTRA }
        assertEquals(5, Aligner.letterIndexPerOp(a.ops)[k])
        assertEquals(5, a.ops[k].tap)
    }

    @Test fun theSpaceBarIsMeasuredByItsRectangleNotByItsCentre() {
        val g = TestKb.geometry
        // on the b key, half a row above the bar's top edge: 0.65 P from the rectangle, but 1.4 P from the center
        val x = TestKb.cx(b); val y = TestKb.cy(b)
        assertTrue(g.distanceToCellInPitches(Keys.SPACE, x, y) < 0.7f)
        assertTrue(g.distanceInPitches(Keys.SPACE, x, y) > 1.3f)
        // a point inside the bar is at distance 0, a point at the far end of a long bar is still near
        assertEquals(0f, g.distanceToCellInPitches(Keys.SPACE, TestKb.cx(Keys.SPACE) + 2f * TestKb.P, TestKb.cy(Keys.SPACE)))
        // without a size for the key the center is used (layouts of data stored earlier)
        assertEquals(g.distanceInPitches(Keys.COMMA, 0f, 0f), g.distanceToCellInPitches(Keys.COMMA, 0f, 0f))
    }

    // ---- labeller

    @Test fun anExtraTapAtTheSpaceOfAnAutocorrectedWordIsAimedAtTheSpace() {
        val r = Labeller.typed(taps("hellobworld"), "hello world", autocorrected = true)
        assertEquals(Tier.AUTO, r.tier); assertEquals(1, r.missedSpaces)
        assertEquals(11, r.labels.size)
        val s = r.labels.single { it.target == Keys.SPACE }
        assertEquals(b, s.tap.code)
        assertEquals("helloworld", r.labels.filter { it.target != Keys.SPACE }.joinToString("") { Keys.name(it.target) })
    }

    @Test fun theLabelledSpaceGoesIntoTheSpaceCellWithItsOffsetsAndAConfusionEntry() {
        val store = StatsStore()
        store.addWord(Labeller.typed(taps("hellobworld"), "hello world", true), 1, false)
        val cell = store.cells.entries.single { it.key.target == Keys.SPACE }
        assertEquals(Tier.AUTO, cell.key.tier)
        // the tap was in the middle of b, one row above the middle of the bar, one P to the right of its center
        assertEquals(1.0, cell.value.v[TouchCell.SDX], 0.01)
        assertEquals(-TestKb.ROW_H / TestKb.P.toDouble(), cell.value.v[TouchCell.SDY], 0.01)
        assertEquals(1L, store.confusion[ConfusionKey(0, 1, Tier.AUTO, Keys.SPACE, b)])
        assertEquals(1L, store.counter(1, Counter.MISSED_SPACE))
        assertEquals(0L, store.counter(1, Counter.SPACE_FOR_LETTER))
    }

    @Test fun aTapThatLandedFarFromTheBarIsNotAMissedSpace() {
        // an extra q tap at the place of the space: nothing says it was a space
        val r = Labeller.typed(taps("hellobworld", mapOf(5 to Triple('q'.code, 0f, 0f))), "hello world", autocorrected = true)
        assertEquals(Tier.AUTO, r.tier); assertEquals(0, r.missedSpaces)
        assertEquals(10, r.labels.size); assertTrue(r.labels.none { it.target == Keys.SPACE })
        // the same b tap 1.0 P higher than the middle of b is 1.65 P from the bar's top edge: too far; 0.8 P higher (1.45 P) is near enough
        assertEquals(0, Labeller.typed(taps("hellobworld", mapOf(5 to Triple(b, 0f, -1.0f))), "hello world", true).missedSpaces)
        assertEquals(1, Labeller.typed(taps("hellobworld", mapOf(5 to Triple(b, 0f, -0.8f))), "hello world", true).missedSpaces)
    }

    @Test fun anExtraTapWhereTheTextHasNoSpaceIsStillNothing() {
        val r = Labeller.typed(taps("hellobworld"), "helloworld", autocorrected = true)
        assertEquals(Tier.AUTO, r.tier); assertEquals(0, r.missedSpaces); assertEquals(10, r.labels.size)
        // an extra tap somewhere else in a text that has a space
        val r2 = Labeller.typed(taps("hellbo" + "world"), "hello world", autocorrected = true)
        assertEquals(0, r2.missedSpaces)
    }

    @Test fun aTextWithTheSpaceTypedByItsOwnTapIsNotTouched() {
        // the words came out as two without any extra tap: nothing to label
        val r = Labeller.typed(taps("helloworld"), "hello world", autocorrected = true)
        assertEquals(0, r.missedSpaces); assertEquals(10, r.labels.size)
    }

    @Test fun aPickedTwoWordSuggestionIsGoldAndLabelsTheSpace() {
        val r = Labeller.picked(taps("hellobworld"), "hello world")
        assertEquals(Tier.GOLD, r.tier); assertEquals(1, r.missedSpaces)
        assertEquals(Keys.SPACE, r.labels.single { it.tap.code == b }.target)
    }

    @Test fun aRetypedTwoWordFixLabelsTheSpaceGold() {
        val r = Labeller.fixRetype(taps("hellobworld"), "hello world")
        assertEquals(Tier.GOLD, r.tier); assertEquals(1, r.missedSpaces)
    }

    @Test fun aSpaceTapNearTheLetterOfTheFinalWordIsAimedAtThatLetter() {
        val n = 'n'.code
        val near = TestKb.tap(Keys.SPACE, 1000, dxP = 2f)               // on the bar right under n: 1.3 P from n's center
        val far = TestKb.tap(Keys.SPACE, 1000)                          // in the middle of the bar: 2.4 P from n
        val l = assertNotNull(Labeller.replacement(near, n, 3, PosClass.INNER))
        assertEquals(n, l.target); assertEquals(Keys.SPACE, l.tap.code)
        assertNull(Labeller.replacement(far, n, 3, PosClass.INNER))
        assertNull(Labeller.replacement(near, Keys.SPACE, 3, PosClass.INNER)) // a space is not a letter tap replaced by a space
    }

    // ---- collector

    private fun Rig.cellsOf(target: Int, tier: Tier) = store.cells.filter { (k, _) -> k.target == target && k.tier == tier }.values.sumOf { it.n + it.far }.toInt()

    @Test fun aLetterTapDeletedAndReplacedByTheSpaceIsAGoldMissedSpace() {
        val r = Rig()
        r.type("hellob"); r.backspace()                  // the b was meant to be the space
        r.commitWord("hello"); r.word("world"); r.c.flush()
        assertEquals(1L, r.counter(Counter.MISSED_SPACE))
        assertEquals(1, r.cellsOf(Keys.SPACE, Tier.GOLD))
        assertEquals(1L, r.store.confusion[ConfusionKey(0, r.week, Tier.GOLD, Keys.SPACE, b)])
        assertEquals(10, r.letters(Tier.PLAIN))          // both words keep their own labels
        assertEquals(1L, r.counter(Counter.MIDWORD_FIX))
    }

    @Test fun theSameWhenTheWholeRestOfTheTokenWasTypedAndDeletedAgain() {
        val r = Rig()
        r.type("hellobworld"); repeat(6) { r.backspace() }
        r.commitWord("hello"); r.word("world"); r.c.flush()
        assertEquals(1L, r.counter(Counter.MISSED_SPACE))
        assertEquals(1L, r.store.confusion[ConfusionKey(0, r.week, Tier.GOLD, Keys.SPACE, b)])
    }

    @Test fun aDeletedLetterFarFromTheBarIsNotAMissedSpace() {
        val r = Rig()
        r.type("hellok"); r.backspace()                  // k is nowhere near the bar
        r.commitWord("hello"); r.c.flush()
        assertEquals(0L, r.counter(Counter.MISSED_SPACE)); assertEquals(0, r.cellsOf(Keys.SPACE, Tier.GOLD))
    }

    @Test fun aSpaceThatEndsAWordWithoutADeletedLetterLabelsNothingNew() {
        val r = Rig()
        r.word("hello"); r.word("world"); r.c.flush()
        assertEquals(0L, r.counter(Counter.MISSED_SPACE)); assertEquals(0L, r.counter(Counter.SPACE_FOR_LETTER))
        assertEquals(0, r.cellsOf(Keys.SPACE, Tier.GOLD))
    }

    @Test fun aSpaceDeletedAtOnceAndReplacedByTheLetterItStoodForIsGold() {
        val r = Rig()
        r.type("ca")
        r.tapKey(Keys.SPACE, dxP = 2f)                   // the bar under n: the n was meant
        r.c.onCommit("ca", CommitSource.TYPED, false, -1, null, null); r.c.eventDone()
        r.tapKey(Keys.BACKSPACE); r.c.composingRestarted("ca"); r.c.eventDone()
        r.type("n"); r.commitWord("can"); r.c.flush()
        assertEquals(1L, r.counter(Counter.SPACE_FOR_LETTER))
        assertEquals(1, r.cellsOf('n'.code, Tier.GOLD))
        assertEquals(1L, r.store.confusion[ConfusionKey(0, r.week, Tier.GOLD, 'n'.code, Keys.SPACE)])
        assertEquals(0L, r.counter(Counter.MISSED_SPACE))
    }

    @Test fun aSpaceFarFromTheLetterOrNotDeletedAtOnceIsNotRelabelled() {
        val far = Rig()
        far.type("ca"); far.commitWord("ca")             // the bar's middle: far from n
        far.tapKey(Keys.BACKSPACE); far.c.composingRestarted("ca"); far.c.eventDone()
        far.type("n"); far.commitWord("can"); far.c.flush()
        assertEquals(0L, far.counter(Counter.SPACE_FOR_LETTER))

        val late = Rig()
        late.type("ca")
        late.tapKey(Keys.SPACE, dxP = 2f); late.c.onCommit("ca", CommitSource.TYPED, false, -1, null, null); late.c.eventDone()
        late.word("xo")                                  // other things happened in between
        late.tapKey(Keys.BACKSPACE); late.c.composingRestarted("ca"); late.c.eventDone()
        late.type("n"); late.commitWord("can"); late.c.flush()
        assertEquals(0L, late.counter(Counter.SPACE_FOR_LETTER))
    }

    @Test fun anAutocorrectedTwoWordCommitGoesThroughTheCollectorWithTheSpaceLabelled() {
        val r = Rig()
        r.type("hellobworld"); r.commitWord("hello world", CommitSource.TYPED, true, typed = "hellobworld"); r.c.flush()
        assertEquals(1L, r.counter(Counter.MISSED_SPACE))
        assertEquals(1L, r.counter(Counter.wordClass(AlignClass.EXTRA_OTHER)) + r.counter(Counter.wordClass(AlignClass.EXTRA_ADJACENT)) + r.counter(Counter.wordClass(AlignClass.EXTRA_REPEAT)))
        assertEquals(1, r.cellsOf(Keys.SPACE, Tier.AUTO))
        assertEquals(10, r.letters(Tier.AUTO))
    }
}
