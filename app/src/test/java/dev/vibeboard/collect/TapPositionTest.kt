// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The counters by tap position and key group (kpos.POSITION.WHO.GROUP.WHAT, schema 48): where the taps are classified, how the key groups follow the layout, and what is counted for
 * the taps the context changed. Synthetic taps only; the labeling is the one of the existing key counters (the label's target against the decided key and the plain rule's key).
 */
class TapPositionTest {
    private class Fake : KeyTargetHook {
        val jobs = ArrayList<KeyTargetJob>()
        override fun capture(typed: String): Any? = null
        override fun evaluate(job: KeyTargetJob) { jobs.add(job) }
    }

    private fun counter(r: Rig, pos: String, who: String, group: String, what: String) = r.counter(TapPosition.name(pos, who, group, what))

    /** a word typed through the rig; the taps' prior fields are then set as the touch would have set them, and the job counted */
    private fun counted(typed: String, final: String, setup: (Int, Tap) -> Unit): Rig {
        val r = Rig(); val f = Fake(); r.c.keyTargets = f
        r.word(typed, final, auto = final != typed); r.c.flush()
        val job = f.jobs.single()
        job.taps.forEachIndexed { i, t -> setup(i, t) }
        KeyTargetTally.countPositions(job, KeyTargetTally.staticCodes(job))
        return r
    }

    @Test fun positionFollowsTheWordStartAndTheCause() {
        val t = TestKb.tap('a'.code, 1000L, 0f, 0f, 'a'.code)
        assertEquals(TapPosition.LATER, TapPosition.position(t))
        t.priorWordStart = true; t.priorCause = KeyPriors.CAUSE_SPACE
        assertEquals(TapPosition.WORD, TapPosition.position(t))
        t.priorCause = KeyPriors.CAUSE_FIELD
        assertEquals(TapPosition.FIELD, TapPosition.position(t))
        t.priorWordStart = false
        assertEquals(TapPosition.LATER, TapPosition.position(t))
    }

    @Test fun keyGroupsFollowTheLayoutRowsRareLettersAndTheNumberRow() {
        val g = TestKb.tap('a'.code, 1000L, 0f, 0f, 'a'.code).geometry
        // the test layout: letters by rows as the rig defines them; the groups must be consistent with rowOf
        for (c in "qwertyuiopasdfghjklzxcvbnm") {
            val grp = TapPosition.group(c.code, g)
            if (c in "qzxj") assertEquals(TapPosition.RARE, grp, "$c")
            else assertEquals(when (c) { in "qwertyuiop" -> TapPosition.TOP; in "asdfghkl" -> TapPosition.HOME; else -> TapPosition.BOTTOM }, grp, "$c")
        }
        assertEquals(TapPosition.DIGIT, TapPosition.group('7'.code, g))
        assertEquals(TapPosition.SPACE, TapPosition.group(Keys.SPACE, g))
        assertEquals(TapPosition.OTHER, TapPosition.group(Keys.PERIOD, g))
        assertEquals(TapPosition.OTHER, TapPosition.group(Keys.BACKSPACE, g))
        assertEquals(TapPosition.OTHER, TapPosition.group(Tap.NO_CODE, g))
        assertEquals(TapPosition.OTHER, TapPosition.group('e'.code, null))   // no geometry: no row
        assertTrue(TapPosition.GROUPS.size == 7 && TapPosition.POSITIONS.size == 3 && TapPosition.WHATS.size == 6)
    }

    @Test fun tapsAreCountedOnlyWhenKeyTargetsWereInPlayAndChangedTapsByWhoWasRight() {
        // "hello": h is the first tap of a field, changed by the context from j (the plain rule's key) to h, and the text says h: the context helped;
        // e: later, changed from w to r but the text says e: the decided key was wrong and the plain rule's was wrong too (neither);
        // l: later, changed from k to l, the text says k: the context harmed; second l: not ready; o: key targets not in play
        val r = counted("hello", "hello") { i, t ->
            when (i) {
                0 -> { t.priorState = KeyPriors.READY_CHANGED; t.staticCode = 'j'.code; t.stockCode = 'j'.code; t.priorWordStart = true; t.priorCause = KeyPriors.CAUSE_FIELD }
                1 -> { t.priorState = KeyPriors.READY_CHANGED; t.staticCode = 'w'.code; t.stockCode = 'w'.code }
                2 -> { t.priorState = KeyPriors.READY_SAME }
                3 -> { t.priorState = KeyPriors.NOT_READY }
                else -> { t.priorState = KeyPriors.NOT_IN_PLAY }
            }
        }
        val g = TestKb.tap('h'.code, 1000L, 0f, 0f, 'h'.code).geometry
        val home = TapPosition.group('h'.code, g); val top = TapPosition.group('e'.code, g); val rare = TapPosition.group('j'.code, g)
        assertEquals(TapPosition.HOME, home); assertEquals(TapPosition.TOP, top); assertEquals(TapPosition.RARE, rare)
        // tap 0 (field, decided h, plain j, target h): taps, ready, changed, help; the printed key is j (a rare letter)
        for (w in listOf("taps", "ready", "changed", "help")) { assertEquals(1L, counter(r, "field", "dec", home, w), w); assertEquals(1L, counter(r, "field", "prt", rare, w), "printed $w") }
        for (w in listOf("wrong", "harm")) assertEquals(0L, counter(r, "field", "dec", home, w), w)
        // tap 1 (later, decided e, plain w, target e): changed and help; the o after it was not in play and is not counted
        for (w in listOf("taps", "ready", "changed", "help")) { assertEquals(1L, counter(r, "later", "dec", top, w), w); assertEquals(1L, counter(r, "later", "prt", top, w), "printed $w") }
        // taps 2 and 3 (home): two taps, one ready, none changed
        assertEquals(2L, counter(r, "later", "dec", home, "taps")); assertEquals(1L, counter(r, "later", "dec", home, "ready")); assertEquals(0L, counter(r, "later", "dec", home, "changed"))
        // no tap was a plain word start
        assertEquals(0L, counter(r, "word", "dec", home, "taps"))
    }

    @Test fun aChangedTapTheFinalTextContradictsIsWrongAndHarmsWhenThePlainKeyWasRight() {
        // typed "hrllo", the final text is "hello": the tap on r (decided r) was aimed at e; the context changed it from e (plain) to r: wrong and harm
        val r = counted("hrllo", "hello") { i, t ->
            if (i == 1) { t.priorState = KeyPriors.READY_CHANGED; t.staticCode = 'e'.code; t.stockCode = 'e'.code } else t.priorState = KeyPriors.READY_SAME
        }
        val top = TapPosition.TOP
        // top row: the r tap and the o tap (two taps, both ready); the changed one is the r tap: wrong and harm
        assertEquals(2L, counter(r, "later", "dec", top, "taps")); assertEquals(2L, counter(r, "later", "dec", top, "ready"))
        for (w in listOf("changed", "wrong", "harm")) assertEquals(1L, counter(r, "later", "dec", top, w), "decided $w")
        assertEquals(0L, counter(r, "later", "dec", top, "help"))
        for (w in listOf("changed", "wrong", "harm")) assertEquals(1L, counter(r, "later", "prt", top, w), "printed $w")
    }

    @Test fun theVocabularyIsExportedAsFixedIdentifiers() {
        val m = HashMap<String, String>(); TapPosition.exportMeta(m)
        assertEquals("field,word,later", m["kpos_positions"]); assertEquals("dec,prt", m["kpos_who"])
        assertEquals("digit,top,home,bottom,rare,space,other", m["kpos_groups"]); assertEquals("taps,ready,changed,wrong,harm,help", m["kpos_whats"]); assertEquals("qzxj", m["kpos_rare"])
        // a counter name carries no text of the user: only the fixed identifiers
        for (p in TapPosition.POSITIONS) for (w in TapPosition.WHO) for (g in TapPosition.GROUPS) for (x in TapPosition.WHATS)
            assertTrue(Regex("kpos\\.(field|word|later)\\.(dec|prt)\\.(digit|top|home|bottom|rare|space|other)\\.(taps|ready|changed|wrong|harm|help)").matches(TapPosition.name(p, w, g, x)))
        assertFalse(m.values.any { it.isBlank() })
    }
}
