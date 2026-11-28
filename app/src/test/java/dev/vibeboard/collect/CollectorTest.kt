// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val DAY = 20779L // 2026-11-21

/** Drives the collector the way the keyboard hooks do: tap, letter added, event done; then separator tap and commit. */
class Rig {
    var now = 0L
    var t = 1000L
    val store = StatsStore(Random(1))
    val tuning = TuningLog { DAY }
    val config = CollectConfig()
    val c = Collector(store, tuning, config, { now }, { DAY })
    val week = IsoWeek.of(DAY)

    fun tapKey(code: Int, dxP: Float = 0f, pressed: Int = code): Tap {
        t += 150; now = t
        val tap = TestKb.tap(code, t, dxP, 0f, pressed)
        c.onTap(tap)
        return tap
    }

    fun type(word: String) { for (ch in word) { tapKey(ch.code); c.letterTyped(ch.code); c.eventDone() } }
    fun backspace() { tapKey(Keys.BACKSPACE); c.backspaceComposing(); c.eventDone() }
    fun commitWord(final: String, source: CommitSource = CommitSource.TYPED, auto: Boolean = false, slot: Int = -1, outcome: TuningOutcome? = null, typed: CharSequence? = null) {
        tapKey(Keys.SPACE); c.onCommit(final, source, auto, slot, outcome, typed); c.eventDone()
    }
    fun word(typed: String, final: String = typed, auto: Boolean = final != typed) { type(typed); commitWord(final, CommitSource.TYPED, auto) }

    fun letters(tier: Tier? = null) = store.cells.filter { (k, _) -> Keys.isLetter(k.target) && (tier == null || k.tier == tier) }.values.sumOf { it.n + it.far }.toInt()
    fun lettersOf(code: Int, tier: Tier) = store.cells.filter { (k, _) -> k.target == code && k.tier == tier }.values.sumOf { it.n + it.far }.toInt()
    fun counter(name: String) = store.counter(week, name)
}

class CollectorTest {
    @Test fun wordBecomesStatisticsOnlyAfterTwoFurtherWords() {
        val r = Rig()
        r.word("hello"); assertEquals(0, r.letters())
        r.word("world"); assertEquals(0, r.letters())
        r.word("again"); assertEquals(5, r.letters(Tier.PLAIN)) // only the first word is final
        r.word("other"); assertEquals(10, r.letters())
        assertEquals(2L, r.counter(Counter.wordClass(AlignClass.EXACT)))
    }

    @Test fun fieldEndKeyboardHideCursorMoveAndIdleFinaliseEverything() {
        val steps: List<(Rig) -> Unit> = listOf(
            { it.c.endField() }, { it.c.keyboardHidden() }, { it.c.userMovedCursor() },
            { it.now += 30_000; it.c.onIdleCheck() })
        for (step in steps) {
            val r = Rig(); r.word("hello"); r.word("world")
            assertEquals(0, r.letters())
            step(r)
            assertEquals(10, r.letters())
            assertEquals(0, r.c.pendingWords)
        }
    }

    @Test fun idleCheckDoesNothingBefore30Seconds() {
        val r = Rig(); r.word("hello")
        r.now += 29_000; r.c.onIdleCheck()
        assertEquals(0, r.letters())
    }

    @Test fun autocorrectedWordIsAutoTierWithRaceSwap() {
        val r = Rig(); r.word("teh", "the"); r.c.flush()
        assertEquals(3, r.letters(Tier.AUTO)); assertEquals(0, r.letters(Tier.PLAIN))
        assertEquals(1L, r.counter(Counter.AC_FIRED))
        assertEquals(1L, r.counter(Counter.wordClass(AlignClass.TRANSPOSITION_CROSS)))
        assertEquals(1, r.store.race.entries.count { it.key.swapped && it.key.tier == Tier.AUTO })
    }

    @Test fun substitutionLabelAndConfusionAreRecorded() {
        val r = Rig(); r.word("hrllo", "hello"); r.c.flush()
        assertEquals(1, r.lettersOf('e'.code, Tier.AUTO))
        assertEquals(mapOf(ConfusionKey(0, r.week, Tier.AUTO, 'e'.code, 'r'.code) to 1L), r.store.confusion)
        val cell = r.store.cells.entries.single { it.key.target == 'e'.code }.value
        assertTrue(abs(cell.v[TouchCell.SDX] - 1.0) < 0.01) // r is one key right of e
    }

    @Test fun revertedAutocorrectionGivesGoldLabelsFromTheTypedLetters() {
        val r = Rig()
        val ev = r.tuning.begin(0, 3, emptyList()); r.c.setCurrentSuggestionEvent(ev)
        r.type("teh"); r.commitWord("the", CommitSource.TYPED, true, outcome = TuningOutcome(0, CommitKind.SPACE, true))
        r.c.lastCommitReverted()
        r.commitWord("teh") // the user keeps what they typed
        r.c.flush()
        assertEquals(3, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.AUTO)); assertEquals(0, r.letters(Tier.PLAIN))
        assertEquals(1L, r.counter(Counter.AC_UNDONE)); assertEquals(1L, r.counter(Counter.AC_FIRED))
        assertEquals(true, r.tuning.ring.toList().single().outcome.undone)
        assertEquals(0, r.store.confusion.size)
    }

    @Test fun revertedAutocorrectionRetypedAsTheCorrectionKeepsItsAutoLabels() {
        val r = Rig()
        r.type("teh"); r.commitWord("the", CommitSource.TYPED, true)
        r.c.lastCommitReverted()
        r.commitWord("the") // user deletes and retypes to the corrected word
        r.c.flush()
        assertEquals(3, r.letters(Tier.AUTO)); assertEquals(0, r.letters(Tier.GOLD))
    }

    @Test fun fixRetypeLabelsTheOriginalTapsGoldAndNotAsPlain() {
        val r = Rig()
        r.word("wrod")                  // committed as typed
        r.c.composingRestarted("wrod")  // the user backspaces into it
        r.backspace(); r.backspace(); r.backspace()   // d, o, r
        r.type("ord")
        r.commitWord("word")
        r.c.flush()
        assertEquals(4, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.PLAIN))
        assertEquals(1L, r.counter(Counter.wordClass(AlignClass.TRANSPOSITION_SAME)) + r.counter(Counter.wordClass(AlignClass.TRANSPOSITION_CROSS)))
    }

    @Test fun editingBackToTheSameWordKeepsTheOriginalLabelling() {
        val r = Rig()
        r.word("hello")
        r.c.composingRestarted("hello")
        r.backspace(); r.type("o")
        r.commitWord("hello")
        r.c.flush()
        assertEquals(5, r.letters(Tier.PLAIN)); assertEquals(0, r.letters(Tier.GOLD))
    }

    @Test fun fixRetypeOfAnAutocorrectionIsCounted() {
        val r = Rig()
        r.word("teh", "the")
        r.c.composingRestarted("the")   // text is the corrected word, taps are unknown for positions
        r.backspace(); r.backspace(); r.backspace()
        r.type("then")
        r.commitWord("then")
        r.c.flush()
        assertEquals(1L, r.counter(Counter.AC_FIXED_RETYPE))
    }

    @Test fun midWordFixLabelsTheDeletedLetterWithTheNeighbouringKey() {
        val r = Rig()
        r.type("wp"); r.backspace(); r.type("ord")  // p was meant to be o
        r.commitWord("word"); r.c.flush()
        assertEquals(1L, r.counter(Counter.MIDWORD_FIX))
        val cell = r.store.cells.entries.single { it.key.tier == Tier.GOLD }
        assertEquals('o'.code, cell.key.target)
        // the deleted p tap was at p's center: one key right of o
        assertTrue(abs(cell.value.v[TouchCell.SDX] - 1.0) < 0.01, "dx ${cell.value.v[TouchCell.SDX]}")
        assertEquals(4, r.letters(Tier.PLAIN)) // the final word's own taps
    }

    @Test fun midWordFixNeedsTheFinalWordToConfirm() {
        val r = Rig()
        r.type("wp"); r.backspace(); r.type("ord")
        r.commitWord("wired")   // final word does not have o at that position
        r.c.flush()
        assertEquals(0L, r.counter(Counter.MIDWORD_FIX))
    }

    @Test fun pickedCompletionAndPredictionCounters() {
        val r = Rig()
        r.type("hel"); r.commitWord("hello", CommitSource.PICK, false, slot = 2)
        r.commitWord("there", CommitSource.PREDICTION)
        r.c.flush()
        assertEquals(3, r.letters(Tier.PICK))
        assertEquals(1L, r.counter(Counter.pickSlot(2))); assertEquals(1L, r.counter(Counter.pickLetters(3)))
        assertEquals(1L, r.counter(Counter.PICK_PREDICTION))
    }

    @Test fun excludedFieldsStoreNothingButCountSkippedWords() {
        for (cls in FieldClass.values().filter { !it.collected }) {
            val r = Rig(); r.c.startField(cls)
            r.word("secret"); r.word("hello", "hallo")
            r.c.lastCommitReverted(); r.c.composingRestarted("x"); r.c.flush()
            assertTrue(r.store.cells.isEmpty() && r.store.hists.isEmpty() && r.store.race.isEmpty() && r.store.sample.isEmpty(), "$cls")
            if (cls == FieldClass.PASSWORD) { // nothing at all: not even the count of words
                assertTrue(r.store.counters.isEmpty(), "$cls: no counter")
                assertTrue(r.c.keepsNothing, "$cls: the gate is closed for it")
                continue
            }
            assertEquals(setOf(CounterKey(r.week, Counter.skipped(cls))), r.store.counters.keys, "$cls")
            assertEquals(2L, r.store.counters.values.single())
        }
    }

    @Test fun switchingFieldBackToNormalCollectsAgain() {
        val r = Rig(); r.c.startField(FieldClass.PASSWORD); r.word("secret")
        r.c.startField(FieldClass.NORMAL); r.word("hello"); r.c.flush()
        assertEquals(5, r.letters())
    }

    @Test fun lettersNotFromTapsMakeTheWordUntracked() {
        val r = Rig()
        r.type("hel"); r.c.letterTyped('l'.code); r.c.eventDone() // e.g. a gesture or voice-typed character
        r.commitWord("hell"); r.c.flush()
        assertEquals(0, r.letters()); assertEquals(1L, r.counter(Counter.WORDS_UNTRACKED))
    }

    @Test fun tapForADifferentKeyIsNotMatchedToALaterEvent() {
        val r = Rig()
        r.tapKey('a'.code); r.c.eventDone()           // key tap whose event produced no letter
        r.c.letterTyped('b'.code); r.c.eventDone()    // a hardware key
        r.commitWord("b"); r.c.flush()
        assertEquals(1L, r.counter(Counter.WORDS_UNTRACKED))
    }

    @Test fun touchSwitchOffStoresNoTouchDataButStillFinishesTuningEvents() {
        val r = Rig(); r.config.touch = false
        val ev = r.tuning.begin(0, 5, emptyList()); r.c.setCurrentSuggestionEvent(ev)
        r.word("hello", "hello"); r.c.flush()
        assertTrue(r.store.isEmpty())
    }

    @Test fun tuningEventsAreFinishedWhenTheWordIsFinalAndCarryFlags() {
        val r = Rig()
        val ev = r.tuning.begin(0, 4, emptyList()); r.c.setCurrentSuggestionEvent(ev)
        r.type("wrod"); r.commitWord("wrod", outcome = TuningOutcome(-2, CommitKind.SPACE, false))
        assertEquals(0, r.tuning.ring.size())
        r.word("one"); r.word("two")   // third commit makes the first final
        assertEquals(1, r.tuning.ring.size()); assertEquals(-2, r.tuning.ring.toList()[0].outcome.chosenIndex)
    }

    @Test fun tuningOffDiscardsTheEvent() {
        val r = Rig(); r.config.tuning = false
        val ev = r.tuning.begin(0, 4, emptyList()); r.c.setCurrentSuggestionEvent(ev)
        r.type("wrod"); r.commitWord("wrod", outcome = TuningOutcome(-2, CommitKind.SPACE, false)); r.c.flush()
        assertEquals(0, r.tuning.ring.size())
    }

    @Test fun deletingCommittedTextWithoutReopeningInvalidatesTheWord() {
        val r = Rig(); r.word("hello")
        r.c.committedTextDeleted(); r.c.flush()
        assertEquals(0, r.letters()); assertEquals(1L, r.counter(Counter.WORDS_EDITED))
    }

    @Test fun backspaceAndPopupAndOtherKeysAreCounted() {
        val r = Rig()
        r.tapKey(Keys.BACKSPACE); r.c.countOnly(Counter.POPUP_LONGPRESS); r.tapKey(Keys.OTHER)
        assertEquals(1L, r.counter(Counter.BACKSPACES)); assertEquals(1L, r.counter(Counter.POPUP_LONGPRESS)); assertEquals(1L, r.counter(Counter.OTHER_KEY_TAPS))
        assertEquals(1, r.store.cells.keys.count { it.target == Keys.BACKSPACE && it.tier == Tier.PLAIN })
        assertEquals(0, r.store.cells.keys.count { it.target == Keys.OTHER })
    }

    @Test fun histogramsFillAtTapTimeInTheRightProfile() {
        val r = Rig(); r.type("ab")
        val h = r.store.hists
        assertEquals(1, h.keys.count { it.name == "interval_ms" })           // one pair of taps, 150 ms apart
        assertEquals(1L, h.entries.single { it.key.name == "interval_ms" }.value[HistSpecs.INTERVAL.bin(150.0)])
        assertEquals(2L, h.entries.filter { it.key.name == "duration_ms" }.sumOf { it.value[HistSpecs.DURATION.bin(60.0)] })
        assertEquals(2L, h.entries.filter { it.key.name == "pressure" }.sumOf { it.value[HistSpecs.PRESSURE.bin(0.4)] })
    }
}

class CollectorRevertRestartTest {
    @Test fun restartAfterRevertKeepsTheTypedWordOpen() {
        val r = Rig()
        r.type("teh"); r.commitWord("the", CommitSource.TYPED, true)
        r.c.lastCommitReverted()
        r.c.composingRestarted("teh")      // HeliBoard re-opens the reverted word right after the revert
        r.commitWord("teh"); r.c.flush()
        assertEquals(3, r.letters(Tier.GOLD)); assertEquals(0, r.letters(Tier.AUTO))
    }

    @Test fun revertWithoutAnyFurtherEditStillGivesGoldLabels() {
        val r = Rig()
        r.type("teh"); r.commitWord("the", CommitSource.TYPED, true)
        r.c.lastCommitReverted()
        r.c.composingCleared()             // the word is never re-opened or committed again
        r.c.flush()
        assertEquals(3, r.letters(Tier.GOLD))
    }
}

class DefaultsTest {
    @Test fun defaultsMatchTheSpec() {
        val c = CollectConfig()
        assertTrue(c.touch && c.tuning && c.tapSample)       // the tap sample is on by default (a bare CollectConfig; the two logs below are off in the settings since generation 1)
        assertTrue(CollectPrefs.DEF_TOUCH && CollectPrefs.DEF_TAP_SAMPLE)
        assertEquals(false, CollectPrefs.DEF_TUNING); assertEquals(false, CollectPrefs.DEF_TIMING)   // measurement only: off since generation 1
        assertEquals(false, CollectPrefs.DEF_DEBUG_OVERLAY)
        assertEquals("vb_collect_tap_sample", CollectPrefs.TAP_SAMPLE)
        assertEquals(setOf("vb_collect_touch", "vb_collect_tuning", "vb_collect_timing", "vb_collect_tap_sample", "vb_debug_overlay"),
            setOf(CollectPrefs.TOUCH, CollectPrefs.TUNING, CollectPrefs.TIMING, CollectPrefs.TAP_SAMPLE, CollectPrefs.DEBUG_OVERLAY))
    }
}
