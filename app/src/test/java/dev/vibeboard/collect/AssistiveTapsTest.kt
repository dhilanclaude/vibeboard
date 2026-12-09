// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Taps made with explore by touch (TalkBack) arrive centered on the key: counters may count them, nothing that learns key positions may see them. */
class AssistiveTapsTest {
    private fun Rig.assistiveTap(code: Int) {
        t += 150; now = t
        val tap = TestKb.tap(code, t, 0f, 0f, code)
        tap.assistive = true
        c.onTap(tap)
    }

    private fun Rig.assistiveWord(word: String) {
        for (ch in word) { assistiveTap(ch.code); c.letterTyped(ch.code); c.eventDone() }
        assistiveTap(Keys.SPACE); c.onCommit(word, CommitSource.TYPED, false, -1, null, null); c.eventDone()
    }

    @Test fun normalTapsLearnAndAssistiveTapsDoNot() {
        val normal = Rig()
        for (w in listOf("hello", "world", "again", "other")) normal.word(w)
        normal.c.flush()
        assertTrue(normal.letters() > 0, "the control: normal typing is learned")

        val talk = Rig()
        for (w in listOf("hello", "world", "again", "other")) talk.assistiveWord(w)
        talk.c.flush()
        assertEquals(0, talk.letters(), "no key-position learning from centered taps")
        assertTrue(talk.store.cells.isEmpty(), "no touch cells")
        assertTrue(talk.store.race.entries.isEmpty() && talk.store.confusion.isEmpty())
    }

    @Test fun assistiveTapsAreStillCounted() {
        val r = Rig()
        r.assistiveWord("hello")
        r.assistiveTap(Keys.BACKSPACE)
        assertEquals(5L, r.counter(Counter.CHARS))
        assertEquals(1L, r.counter(Counter.BACKSPACES))
        assertEquals(7L, r.counter("touch.assistive_taps"), "five letters, the space and the Backspace")
    }

    @Test fun theProbeDefaultsToOffAndAFailingProbeIsOff() {
        val old = VbTouch.exploringProbe
        try {
            VbTouch.exploringProbe = { throw IllegalStateException("not initialised") }
            // keyUp asks through a guard: a probe that throws means "not exploring" (the tap is learned as before)
            val f = VbTouch::class.java.getDeclaredMethod("exploring"); f.isAccessible = true
            assertEquals(false, f.invoke(VbTouch))
            VbTouch.exploringProbe = { true }
            assertEquals(true, f.invoke(VbTouch))
        } finally { VbTouch.exploringProbe = old }
    }
}
