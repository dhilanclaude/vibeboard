// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The scorecard counters (sc.<arm>.<metric>) of the [Collector]: what is counted, per arm, and that nothing is counted where nothing may be collected. */
class ScorecardTest {
    private fun Rig.sc(metric: String) = counter(Scorecard.name(c.arm, metric))
    private fun Rig.allScorecard() = store.counters.filterKeys { it.name.startsWith(Scorecard.PREFIX) }
    /** Space, then the commit [ms] after the Space was released (the test taps are released 60 ms after they go down) */
    private fun Rig.spaceCommit(final: String, typed: String, kind: Int, ms: Long) {
        tapKey(Keys.SPACE); now += 60 + ms
        c.onCommit(final, CommitSource.TYPED, final != typed, typed = typed, corrKind = kind); c.eventDone()
    }

    @Test fun theArmIsTheSwitchesAsBits() {
        assertEquals(0, Arm.of(false, false, false, false, false, false, false, false, false))
        val a = Arm.of(decoderActs = false, model = true, everyWord = true, keyTargets = true, spaceRepair = true, learnedCorrections = true,
            autocorrect = true, predictPause = false, hitRegions = true)
        assertEquals(2 + 4 + 8 + 16 + 32 + 64 + 256, a)
        assertEquals("model+every_word+key_targets+space_repair+learned_corrections+autocorrect+hit_regions", Arm.describe(a))
        assertEquals("sc.382.words", Scorecard.name(a, "words"))
    }

    @Test fun wordsTapsAndCorrectionsAreCountedForTheArmOfTheField() {
        val r = Rig()
        r.c.arm = 82
        r.type("hello"); r.spaceCommit("hello", "hello", CorrKind.NONE, 5)
        r.type("teh"); r.spaceCommit("the", "teh", CorrKind.HB, 15)
        r.type("form"); r.spaceCommit("from", "form", CorrKind.DECODER, 45)
        r.type("missyou"); r.spaceCommit("miss you", "missyou", CorrKind.SPACEFIX, 120)
        assertEquals(5L, r.sc("words"), "a split counts both words")
        assertEquals(19L, r.sc("taps"), "letter taps")
        assertEquals(1L, r.sc("corr.hb")); assertEquals(1L, r.sc("corr.decoder")); assertEquals(1L, r.sc("corr.spacefix"))
        assertEquals(listOf(1L, 1L, 0L, 1L, 1L), (0..4).map { r.sc("commit_wait.$it") }, "time from the release of Space to the commit, by bucket")
        assertEquals(185L, r.sc("commit_wait_ms"))
        // another field with other switches: its own arm
        r.c.startField(FieldClass.NORMAL); r.c.arm = 83
        r.word("again")
        assertEquals(1L, r.sc("words"))
        assertEquals(5L, r.counter(Scorecard.name(82, "words")))
    }

    @Test fun aRestoreIsCountedForTheCorrectorThatMadeTheCorrection() {
        val r = Rig()
        r.type("teh"); r.tapKey(Keys.SPACE); r.c.onCommit("the", CommitSource.TYPED, true, typed = "teh", corrKind = CorrKind.LEARNED); r.c.eventDone()
        // Backspace right after: HeliBoard reverts the autocorrection
        r.tapKey(Keys.BACKSPACE); r.c.backspaceKey(false); r.c.lastCommitReverted(); r.c.eventDone()
        assertEquals(1L, r.sc("restored.learned"))
        assertEquals(1L, r.sc("bs.restore"))
        // the other way back: the word re-opened and the typed string picked from the strip
        r.c.composingCleared()
        r.type("wierd"); r.tapKey(Keys.SPACE); r.c.onCommit("weird", CommitSource.TYPED, true, typed = "wierd"); r.c.eventDone()
        r.c.composingRestarted("weird")
        r.c.onCommit("wierd", CommitSource.PICK, false, typed = "weird")
        assertEquals(1L, r.sc("restored.hb"))
        assertEquals(1L, r.sc("corr.learned")); assertEquals(1L, r.sc("corr.hb"))
    }

    @Test fun backspacesAreSplitByWhatTheyDid() {
        val r = Rig()
        fun bs(vararg effects: () -> Unit, repeat: Boolean = false) { r.tapKey(Keys.BACKSPACE); r.c.backspaceKey(repeat); effects.forEach { it() }; r.c.eventDone() }
        r.type("helo")
        bs({ r.c.backspaceComposing() })                                   // a letter of the composing word
        r.type("lo"); r.tapKey(Keys.SPACE); r.c.onCommit("hello", CommitSource.TYPED, false, typed = "hello"); r.c.eventDone()
        bs({ r.c.committedTextDeleted(0) }, { r.c.composingRestarted("hello") })   // the space goes and the word is open again
        bs({ r.c.composingDeleted(0) })                                    // the whole word with its text
        bs({ r.c.committedTextDeleted(1) })                                // committed text that is not re-opened
        bs({})                                                             // nothing the collector saw
        bs({ r.c.committedTextDeleted(1) }, repeat = true)                 // held down
        bs({ r.c.committedTextDeleted(1) }, repeat = true)
        assertEquals(1L, r.sc("bs.letter")); assertEquals(1L, r.sc("bs.reopen")); assertEquals(1L, r.sc("bs.word"))
        assertEquals(1L, r.sc("bs.committed")); assertEquals(1L, r.sc("bs.other")); assertEquals(2L, r.sc("bs.held"))
        assertEquals(7L, r.counter(Counter.BACKSPACES), "the old counter still counts every Backspace tap")
    }

    @Test fun aWordReOpenedJustAfterTheBackspaceIsAReopen() {
        val r = Rig()
        r.type("hello"); r.tapKey(Keys.SPACE); r.c.onCommit("hello", CommitSource.TYPED, false, typed = "hello"); r.c.eventDone()
        // the Backspace deletes the space; HeliBoard re-opens the word a moment later (a posted message), after the key event is done
        r.tapKey(Keys.BACKSPACE); r.c.backspaceKey(false); r.c.committedTextDeleted(0); r.c.eventDone()
        assertEquals(0L, r.sc("bs.committed") + r.sc("bs.reopen"), "not decided yet")
        r.c.composingRestarted("hello")
        r.tapKey('s'.code)   // the next key decides it
        assertEquals(1L, r.sc("bs.reopen")); assertEquals(0L, r.sc("bs.committed"))
        // a Backspace that deleted a space and nothing re-opened: committed text, decided by the next key or when the field ends
        r.c.letterTyped('s'.code); r.c.eventDone()
        r.tapKey(Keys.SPACE); r.c.onCommit("hellos", CommitSource.TYPED, false, typed = "hellos"); r.c.eventDone()
        r.tapKey(Keys.BACKSPACE); r.c.backspaceKey(false); r.c.committedTextDeleted(0); r.c.eventDone()
        r.c.endField()
        assertEquals(1L, r.sc("bs.committed"))
    }

    @Test fun wrongLettersShownAreCountedWhenTheWordIsFinal() {
        val r = Rig()
        r.type("hwllo"); r.tapKey(Keys.SPACE); r.c.onCommit("hello", CommitSource.TYPED, true, typed = "hwllo"); r.c.eventDone()
        r.word("my"); r.word("friend")
        assertEquals(5L, r.sc("taps_labelled"))
        assertEquals(1L, r.sc("taps_wrong"), "w shown where e was meant")
    }

    @Test fun handFixesOfCommittedWordsAndMidWordFixesAreCounted() {
        val r = Rig()
        r.word("form")
        r.c.composingRestarted("form")
        repeat(3) { r.backspace() }
        r.type("rom"); r.commitWord("from", typed = "from")
        r.word("here"); r.word("now")
        assertEquals(1L, r.sc("fix.later_typed"))
        r.type("hwl"); r.backspace(); r.backspace(); r.type("ello"); r.commitWord("hello", typed = "hello")
        r.word("a"); r.word("b")
        assertEquals(1L, r.sc("fix.midword"))
    }

    @Test fun predictionsTakenAreCounted() {
        val r = Rig()
        r.word("see"); r.c.onCommit("you", CommitSource.PREDICTION, false, typed = ""); r.c.eventDone()
        assertEquals(1L, r.sc("pred.taken"))
        assertEquals(2L, r.sc("words"))
    }

    @Test fun nothingIsCountedInExcludedFieldsInIncognitoOrWithTapCollectionOff() {
        for (cls in listOf(FieldClass.PASSWORD, FieldClass.NO_LEARNING, FieldClass.EMAIL, FieldClass.URI)) {
            val r = Rig()
            r.c.startField(cls); r.c.arm = 2
            r.type("teh"); r.tapKey(Keys.SPACE); r.c.onCommit("the", CommitSource.TYPED, true, typed = "teh"); r.c.eventDone()
            r.tapKey(Keys.BACKSPACE); r.c.backspaceKey(false); r.c.lastCommitReverted(); r.c.eventDone()
            r.c.countArm("pred.shown")
            assertTrue(r.allScorecard().isEmpty(), "$cls: ${r.allScorecard()}")
        }
        val r = Rig()
        r.c.setSuspended(true)
        r.word("secret"); r.c.countArm("pred.shown")
        assertTrue(r.allScorecard().isEmpty())
        val off = Rig()
        off.config.touch = false
        off.word("hello"); off.c.countArm("pred.shown")
        assertTrue(off.allScorecard().isEmpty())
    }
}
