// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The collector against the current typing behaviour: autocorrections are undone by tapping the typed string of a resumed word. */
class CollectorTypingTest {
    private fun Rig.restart(word: String) { tapKey(Keys.BACKSPACE); c.composingRestarted(word) } // backspace deleted the space, the word is composing again
    private fun Rig.tapStrip(word: String, typed: String, slot: Int = 1) { c.onCommit(word, CommitSource.PICK, false, slot, typed = typed); c.eventDone() }

    @Test fun tappingTheTypedStringOfAResumedAutocorrectionUndoesIt() {
        val r = Rig()
        val ev = r.tuning.begin(0, 3, emptyList()); r.c.setCurrentSuggestionEvent(ev)
        r.type("teh"); r.commitWord("the", CommitSource.TYPED, true, outcome = TuningOutcome(0, CommitKind.SPACE, true), typed = "teh")
        r.restart("the")
        r.tapStrip("teh", typed = "the")
        r.c.flush()
        assertEquals(1L, r.counter(Counter.AC_FIRED)); assertEquals(1L, r.counter(Counter.AC_UNDONE)); assertEquals(0L, r.counter(Counter.AC_FIXED_RETYPE))
        assertEquals(3, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.AUTO)); assertEquals(0, r.letters(Tier.PLAIN))
        assertEquals(0, r.store.confusion.size)                       // gold labels come from the typed keys
        assertEquals(true, r.tuning.ring.toList().single().outcome.undone)
        assertEquals(1L, r.counter(Counter.pickSlot(1)))
    }

    @Test fun resumedAndLeftUnchangedTheAutocorrectionStandsAndIsCountedOnce() {
        val r = Rig()
        r.type("hrllo"); r.commitWord("hello", CommitSource.TYPED, true, typed = "hrllo")
        r.restart("hello")
        r.commitWord("hello", typed = "hello") // space again
        r.c.flush()
        assertEquals(5, r.letters(Tier.AUTO)); assertEquals(0, r.letters(Tier.GOLD))
        assertEquals(1L, r.counter(Counter.AC_FIRED)); assertEquals(0L, r.counter(Counter.AC_UNDONE))
        assertEquals(1L, r.counter(Counter.wordClass(AlignClass.SUB1)))     // one word, one class
        assertEquals(1, r.store.confusion.size)
    }

    @Test fun resumedAndTappingTheAutocorrectedWordAgainIsTheSameAsLeavingIt() {
        val r = Rig()
        r.type("hrllo"); r.commitWord("hello", CommitSource.TYPED, true, typed = "hrllo")
        r.restart("hello"); r.tapStrip("hello", typed = "hello", slot = 0)
        r.c.flush()
        assertEquals(5, r.letters(Tier.AUTO)); assertEquals(0L, r.counter(Counter.AC_UNDONE)); assertEquals(0L, r.counter(Counter.AC_FIXED_RETYPE))
    }

    @Test fun resumedAndADifferentCandidateTappedFollowsTheRetypeRules() {
        val r = Rig()
        r.type("gat"); r.commitWord("hat", CommitSource.TYPED, true, typed = "gat")   // g is next to both h and f
        r.restart("hat"); r.tapStrip("fat", typed = "hat")
        r.c.flush()
        assertEquals(3, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.AUTO))
        assertEquals(1L, r.counter(Counter.AC_FIXED_RETYPE)); assertEquals(0L, r.counter(Counter.AC_UNDONE))
        assertEquals(1, r.store.confusion.entries.count { it.key.tier == Tier.GOLD && it.key.target == 'f'.code && it.key.pressed == 'g'.code })
    }

    @Test fun aTypedWordResumedAndReplacedFromTheRememberedStripIsAGoldFixNotAPick() {
        val r = Rig()
        r.type("wrod"); r.commitWord("wrod", typed = "wrod")
        r.restart("wrod"); r.tapStrip("word", typed = "wrod")
        r.c.flush()
        assertEquals(4, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.PICK)); assertEquals(0, r.letters(Tier.PLAIN))
        assertEquals(1L, r.counter(Counter.wordClass(AlignClass.TRANSPOSITION_CROSS)))
        assertEquals(1L, r.counter(Counter.pickLetters(4)))                // the pick is counted by the 4 letters that had been typed
        assertEquals(0L, r.counter(Counter.AC_UNDONE))
    }

    @Test fun spaceOnAResumedAutocorrectionThatCommitsTheTypedStringIsAnUndoneAutocorrection() {
        val r = Rig()
        r.type("hrllo"); r.commitWord("hello", CommitSource.TYPED, true, typed = "hrllo")
        r.restart("hello")
        r.commitWord("hrllo", CommitSource.TYPED, true, typed = "hello") // the commit says "changed" because the composing text is the correction
        r.c.flush()
        assertEquals(1L, r.counter(Counter.AC_FIRED)); assertEquals(1L, r.counter(Counter.AC_UNDONE)); assertEquals(0L, r.counter(Counter.AC_FIXED_RETYPE))
        assertEquals(5, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.AUTO))
    }

    @Test fun undoingTwiceDoesNotCountTwice() {
        val r = Rig()
        r.type("teh"); r.commitWord("the", CommitSource.TYPED, true, typed = "teh")
        r.restart("the"); r.tapStrip("teh", typed = "the")
        r.restart("teh")                                                    // resumed again, nothing changed
        r.commitWord("teh", typed = "teh")
        r.c.flush()
        assertEquals(1L, r.counter(Counter.AC_UNDONE)); assertEquals(3, r.letters(Tier.GOLD)); assertEquals(1L, r.counter(Counter.AC_FIRED))
    }

    // A number-row tap is a tap with code OTHER, never a letter: the character it types does not match it, the buffer is tainted.
    // This pins today's behaviour for a digit slip that the typing package corrects ("5he" -> "the"); see the report on labelling it.
    @Test fun aDigitSlipCorrectedToALetterMakesTheWholeWordUntrackedToday() {
        val r = Rig()
        r.tapKey(Keys.OTHER); r.c.letterTyped('5'.code); r.c.eventDone()
        r.type("he")
        r.commitWord("the", CommitSource.TYPED, true, typed = "5he")
        r.c.flush()
        assertEquals(1L, r.counter(Counter.WORDS_UNTRACKED)); assertEquals(0, r.letters())
        assertEquals(1L, r.counter(Counter.OTHER_KEY_TAPS)); assertEquals(1L, r.counter(Counter.AC_FIRED))
        assertEquals(0L, r.counter(Counter.wordClass(AlignClass.REJECTED)))
    }

    // ---- deletion

    @Test fun repeatedDeletionStepsChargeTheWordsInOrderAndNeverTwice() {
        val r = Rig()
        r.word("beta"); r.word("gamma"); r.word("delta")                     // beta is final by now
        r.c.committedTextDeleted(5)                                          // "delta"
        r.c.committedTextDeleted(2); r.c.committedTextDeleted(2)             // "ga" and "mm" of gamma: gamma is hit, beta is not
        r.c.flush()
        assertEquals(4, r.letters(Tier.PLAIN)); assertEquals(2L, r.counter(Counter.WORDS_EDITED))
    }

    @Test fun deletingTextInvalidatesTheNewestWordsFirstAndLeavesOlderOnesValid() {
        val r = Rig()
        r.word("beta"); r.word("gamma")
        r.c.committedTextDeleted(5)                                          // "gamma"
        r.c.flush()
        assertEquals(4, r.letters(Tier.PLAIN)); assertEquals(1L, r.counter(Counter.WORDS_EDITED))
        val r2 = Rig()
        r2.word("beta"); r2.word("gamma")
        r2.c.committedTextDeleted(6)                                         // "gamma" and a letter of "beta"
        r2.c.flush()
        assertEquals(0, r2.letters()); assertEquals(2L, r2.counter(Counter.WORDS_EDITED))
    }

    @Test fun anOlderWordResumedAfterNewerOnesWereDeletedKeepsItsTapsAndIsCountedOnce() {
        val r = Rig()
        r.word("beta"); r.word("gamma")
        r.c.committedTextDeleted(5)                                          // held backspace took "gamma "
        r.c.composingRestarted("beta")                                       // released with the cursor at the end of "beta"
        r.commitWord("beta", typed = "beta")
        r.c.flush()
        assertEquals(4, r.letters(Tier.PLAIN)); assertEquals(1L, r.counter(Counter.wordClass(AlignClass.EXACT)))
        assertEquals(1L, r.counter(Counter.WORDS_EDITED))
    }

    @Test fun lettersOfADeletedComposingWordAreNotChargedToThePendingWords() {
        val r = Rig()
        r.word("alpha"); r.word("beta")
        r.restart("beta")
        r.c.composingDeleted(4)                                              // held backspace begins: the word goes
        for (i in 1..4) r.c.committedTextDeleted(1)                          // one letter per repeat
        r.c.flush()
        assertEquals(5, r.letters(Tier.PLAIN))                               // alpha is untouched
        assertEquals(1L, r.counter(Counter.WORDS_EDITED))                    // beta: re-opened, deleted
    }

    @Test fun aReopenedWordThatIsDeletedWithItsTextIsNotLabelled() {
        val r = Rig()
        r.word("hello")
        r.restart("hello")
        r.c.composingDeleted(5)
        r.c.flush()
        assertEquals(0, r.letters()); assertEquals(1L, r.counter(Counter.WORDS_EDITED))
    }

    // ---- tuning events of words without tracked taps stay open

    private fun candidates() = List(3) { TuningCandidate(100 + it, 1, it, 5, 1, false) }

    @Test fun aTaplessPredictionPickKeepsItsEventOpenForLateLanguageModelFields() {
        val r = Rig()
        val ev = r.tuning.begin(0, 0, candidates()); r.c.setCurrentSuggestionEvent(ev)
        r.c.onCommit("world", CommitSource.PREDICTION, false, outcome = TuningOutcome(1, CommitKind.PICK, false)); r.c.eventDone()
        assertTrue(r.tuning.attachLm(ev, 1, -1.5f, -3f, 2))                    // arrives after the commit
        assertTrue(r.tuning.attachStage(ev, "llm", 12f))
        assertEquals(0, r.tuning.ring.size())
        r.word("one"); assertTrue(r.tuning.attachLm(ev, 0, -2f, -4f, 1)); assertEquals(0, r.tuning.ring.toList().count { it.candidates.size == 3 })
        r.word("two")                                                        // two further words: the window closes
        val e = r.tuning.ring.toList().single { it.candidates.size == 3 && it.outcome.chosenIndex == 1 }
        assertEquals(-1.5f, e.candidates[1].lmFirstTokenLogprob); assertEquals(-2f, e.candidates[0].lmFirstTokenLogprob)
        assertEquals(listOf("llm" to 12f), e.outcome.stageMs)
        assertFalse(r.tuning.attachLm(ev, 1, 0f, 0f, 1))                       // closed now
    }

    @Test fun aWordCommittedWhileTapCollectionIsOffKeepsItsEventOpenToo() {
        val r = Rig(); r.config.touch = false
        val ev = r.tuning.begin(0, 3, candidates()); r.c.setCurrentSuggestionEvent(ev)
        r.type("abc"); r.commitWord("abc", outcome = TuningOutcome(0, CommitKind.SPACE, false), typed = "abc")
        assertTrue(r.tuning.attachLm(ev, 0, -1f, -2f, 1))
        r.c.flush()                                                          // field left: closed and written
        assertEquals(-1f, r.tuning.ring.toList().single().candidates[0].lmFirstTokenLogprob)
    }

    @Test fun anUntrackedWordKeepsItsEventOpenAndStillCountsAsUntracked() {
        val r = Rig()
        val ev = r.tuning.begin(0, 3, candidates()); r.c.setCurrentSuggestionEvent(ev)
        r.type("ab"); r.c.letterTyped('é'.code)                              // a letter that is not a tap
        r.commitWord("abé", outcome = TuningOutcome(0, CommitKind.SPACE, false), typed = "abé")
        assertEquals(1L, r.counter(Counter.WORDS_UNTRACKED))
        assertTrue(r.tuning.attachLm(ev, 2, -1f, -2f, 1))
        r.c.keyboardHidden()
        assertEquals(-1f, r.tuning.ring.toList().single().candidates[2].lmFirstTokenLogprob)
    }

    @Test fun aTaplessEventIsNotMistakenForAResumableWord() {
        val r = Rig()
        val ev = r.tuning.begin(0, 0, candidates()); r.c.setCurrentSuggestionEvent(ev)
        r.c.onCommit("world", CommitSource.PREDICTION, false, outcome = TuningOutcome(1, CommitKind.PICK, false))
        r.restart("world")                                                   // no taps: nothing to re-open
        r.c.flush()
        assertEquals(0, r.letters())
        assertEquals(1, r.tuning.ring.size())
    }
}
