// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The word window: reverts, re-opened words, desynchronised buffers, idle, erase. */
class CollectorWindowTest {
    @Test fun revertingAPickedSuggestionCountsAsPickUndoneAndGivesGoldFromTheTypedLetters() {
        val r = Rig()
        r.type("hel"); r.commitWord("hello", CommitSource.PICK, false, slot = 1, typed = "hel")
        r.c.lastCommitReverted()
        r.commitWord("hel") // keeps what was typed
        r.c.flush()
        assertEquals(1L, r.counter(Counter.PICK_UNDONE)); assertEquals(0L, r.counter(Counter.AC_UNDONE))
        assertEquals(3, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.PICK))
    }

    @Test fun revertAfterAnUntrackedWordDoesNotTouchAnOlderAutocorrection() {
        val r = Rig()
        r.word("teh", "the") // autocorrected, pending
        r.type("ab"); r.c.letterTyped('é'.code); r.commitWord("abé", CommitSource.TYPED, true) // a letter that is not a tap: untracked, still reverted by HeliBoard
        r.c.lastCommitReverted()
        r.type("x"); r.commitWord("x")
        r.c.flush()
        // the old word keeps its auto labels, the reverted untracked word produced nothing
        assertEquals(3, r.letters(Tier.AUTO)); assertEquals(0, r.letters(Tier.GOLD))
        assertEquals(1L, r.counter(Counter.wordClass(AlignClass.TRANSPOSITION_CROSS)))
    }

    @Test fun tapsThatDoNotSpellTheComposingTextMakeTheWordUntracked() {
        val r = Rig()
        r.type("helo"); r.commitWord("hello", typed = "hello") // the composing text had one more letter than there are taps
        r.c.flush()
        assertEquals(0, r.letters()); assertEquals(1L, r.counter(Counter.WORDS_UNTRACKED))
        val r2 = Rig()
        r2.type("hello"); r2.commitWord("hello", typed = "hello"); r2.c.flush()
        assertEquals(5, r2.letters(Tier.PLAIN))
    }

    @Test fun hidingTheKeyboardKeepsTheWordBeingComposed() {
        val r = Rig()
        r.word("hello")
        r.type("worl")
        r.c.keyboardHidden() // the word is still composing; the input method commits it when the input ends
        assertEquals(5, r.letters(Tier.PLAIN))
        r.c.onCommit("worl", CommitSource.TYPED, false, typed = "worl"); r.c.flush()
        assertEquals(9, r.letters(Tier.PLAIN))
    }

    @Test fun aReopenedWordThatWasEditedAndNeverCommittedIsNotLabelled() {
        val r = Rig()
        r.word("hello")
        r.tapKey(Keys.BACKSPACE); r.c.composingRestarted("hello") // cursor touched / backspace reopened it
        r.backspace(); r.backspace()
        r.c.composingCleared() // the user left it as "hel"
        r.c.flush()
        assertEquals(0, r.letters()); assertEquals(1L, r.counter(Counter.WORDS_EDITED))
    }

    @Test fun aReopenedWordLeftUnchangedKeepsItsLabels() {
        val r = Rig()
        r.word("hello")
        r.tapKey(Keys.BACKSPACE); r.c.composingRestarted("hello")
        r.c.composingCleared(); r.c.flush()
        assertEquals(5, r.letters(Tier.PLAIN))
    }

    @Test fun fixRetypeDoesNotCountTheReplacedLetterTwice() {
        val r = Rig()
        r.word("tje") // j is next to h
        r.tapKey(Keys.BACKSPACE); r.c.composingRestarted("tje")
        r.backspace(); r.backspace() // e, j
        r.type("he"); r.commitWord("the", typed = "the"); r.c.flush()
        assertEquals(3, r.letters(Tier.GOLD))
        assertEquals(0L, r.counter(Counter.MIDWORD_FIX)) // the retype alignment already labelled the tap
        assertEquals(1, r.lettersOf('h'.code, Tier.GOLD))
    }

    @Test fun deletingCommittedTextInvalidatesAllWordsInTheWindow() {
        val r = Rig(); r.word("hello"); r.word("world")
        r.c.committedTextDeleted(); r.c.flush()
        assertEquals(0, r.letters()); assertEquals(2L, r.counter(Counter.WORDS_EDITED))
    }

    @Test fun idleCheckAsksToBeRunAgainWhileTheUserIsActive() {
        val r = Rig(); r.word("hello")
        r.now += 10_000
        val again = r.c.onIdleCheck()
        assertTrue(again in 19_000..21_000, "again in $again")
        assertEquals(0, r.letters())
        r.now += again
        assertEquals(0L, r.c.onIdleCheck())
        assertEquals(5, r.letters())
        assertEquals(0L, r.c.onIdleCheck()) // nothing waiting
    }

    @Test fun resetDropsEverythingInMemoryWithoutStatistics() {
        val r = Rig(); r.word("hello"); r.type("wor")
        r.c.reset(); r.c.flush()
        assertEquals(0, r.letters()); assertEquals(0, r.c.pendingWords)
        assertEquals(0L, r.counter(Counter.wordClass(AlignClass.EXACT)))
    }
}
