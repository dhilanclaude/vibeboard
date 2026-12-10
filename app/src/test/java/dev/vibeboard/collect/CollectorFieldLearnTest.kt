// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Learn key positions here" in the collector: a field that is not collected from teaches the touch model, and nothing else, when its switch is on; off, it is what it was
 * (nothing at all); a password field only ever updates aggregate statistics. The runtime order is mirrored: the collector starts the field, then the gate gets the switches.
 */
class CollectorFieldLearnTest {
    @BeforeTest fun open() { Keep.resetForTest() }
    @AfterTest fun close() { Keep.resetForTest() }

    private fun start(r: Rig, cls: FieldClass, pos: Boolean, words: Boolean = false) {
        r.c.startField(cls)
        val priv = cls == FieldClass.PASSWORD || cls == FieldClass.NO_LEARNING || cls == FieldClass.INCOGNITO
        Keep.setField(priv, cls == FieldClass.PASSWORD, pos, words)
    }

    /** every kind of record a tap can leave in the statistics other than the touch cells and tap histograms */
    private fun otherRecords(r: Rig) = r.store.sample.size + r.store.sampleSpace.size + r.store.confusion.size + r.store.race.size + r.store.edge.size +
        r.store.counterCopy().size

    private fun cellTaps(r: Rig) = r.store.cells.values.sumOf { it.n + it.far }.toInt()

    private fun typeWithoutWords(r: Rig, text: String) { for (ch in text) r.tapKey(ch.code) }

    @Test fun anOrdinaryFieldIsUnchanged() {
        val r = Rig(); r.c.startField(FieldClass.NORMAL)
        r.word("hello"); r.word("world"); r.word("again"); r.c.endField()
        assertTrue(cellTaps(r) > 10); assertTrue(r.store.sample.isNotEmpty()); assertTrue(r.store.counterCopy().isNotEmpty())
        assertFalse(r.c.learnsTaps)
    }

    @Test fun aPrivateFieldWithPositionsOffKeepsNothing() {
        for (cls in listOf(FieldClass.NO_LEARNING, FieldClass.INCOGNITO)) {
            val r = Rig(); start(r, cls, false)
            r.word("hello"); r.word("world"); r.word("again"); r.c.endField()
            assertTrue(r.store.isEmpty(), "$cls: nothing at all")
            assertFalse(r.c.learnsTaps)
        }
    }

    @Test fun aPrivateFieldWithPositionsOnLearnsCellsThroughItsWordsAndNothingElse() {
        for (cls in listOf(FieldClass.NO_LEARNING, FieldClass.INCOGNITO)) {
            val r = Rig(); start(r, cls, true)
            assertTrue(r.c.learnsTaps)
            r.word("hello"); r.word("world"); r.word("again"); r.c.endField()
            assertTrue(r.letters() >= 10, "$cls: the letters of the words reached the cells (${r.letters()})")
            assertTrue(r.lettersOf('h'.code, Tier.PLAIN) >= 1)
            assertTrue(r.store.hists.isNotEmpty(), "$cls: tap-observation histograms")
            assertEquals(0, r.store.confusion.size + r.store.race.size + r.store.edge.size, "$cls: no confusion, race or edge rows")
            assertEquals(0, r.store.counterCopy().size, "$cls: no counter")
            assertTrue(r.store.sample.isNotEmpty(), "$cls: individual taps may be sampled outside password fields")
            assertEquals(0, r.c.pendingWords, "the words were finished at the end of the field")
        }
    }

    @Test fun anAutocorrectedWordIsLabeledByItsFinalWordNotByTheRegisteredKeys() {
        val r = Rig(); start(r, FieldClass.NO_LEARNING, true)
        r.tapKey('t'.code); r.c.letterTyped('t'.code); r.c.eventDone()
        r.tapKey('h'.code, 0.2f, 'j'.code); r.c.letterTyped('j'.code); r.c.eventDone() // aimed at h, the key j registered
        r.tapKey('e'.code); r.c.letterTyped('e'.code); r.c.eventDone()
        r.tapKey(Keys.SPACE); r.c.onCommit("the", CommitSource.TYPED, true, -1, null, "tje"); r.c.eventDone()
        r.c.endField()
        assertTrue(r.lettersOf('h'.code, Tier.AUTO) >= 1, "labeled h from the corrected word: the aim")
        assertEquals(0, r.lettersOf('j'.code, Tier.AUTO) + r.lettersOf('j'.code, Tier.PLAIN))
        assertEquals(0, r.store.confusion.size, "the confusion rows are a general statistic")
    }

    @Test fun theIncognitoSwitchUnderAnOrdinaryClassLearnsOnlyWithTheIncognitoRowsSwitch() {
        val r = Rig(); r.c.startField(FieldClass.NORMAL)
        r.c.setSuspended(true); Keep.setField(true, false, false, false)
        r.word("hello"); r.word("world"); r.word("again"); r.c.endField()
        assertTrue(r.store.isEmpty())
        val r2 = Rig(); r2.c.startField(FieldClass.NORMAL)
        r2.c.setSuspended(true); Keep.setField(true, false, true, false)
        r2.word("hello"); r2.word("world"); r2.word("again"); r2.c.endField()
        assertTrue(r2.letters() >= 10); assertEquals(0, r2.store.counterCopy().size)
    }

    @Test fun aPasswordFieldOnlyUpdatesAggregatesAndOnlyWhenPositionsAreOn() {
        val off = Rig(); start(off, FieldClass.PASSWORD, false)
        typeWithoutWords(off, "secretpw"); off.tapKey(Keys.SPACE); off.tapKey(Keys.BACKSPACE); off.c.onCommit("secretpw", CommitSource.TYPED, false); off.c.endField()
        assertTrue(off.store.isEmpty(), "positions off: nothing at all")

        val r = Rig(); start(r, FieldClass.PASSWORD, true, words = true)
        typeWithoutWords(r, "secretpwq"); r.tapKey(Keys.SPACE); r.tapKey(Keys.SPACE); r.tapKey(Keys.BACKSPACE); r.tapKey(Keys.ENTER)
        r.c.onCommit("secretpw", CommitSource.TYPED, false); r.c.endField()
        assertTrue(cellTaps(r) >= 9, "the cells were updated (${cellTaps(r)})")
        assertTrue(r.store.cells.keys.all { it.tier == Tier.PLAIN }, "the label is the key tapped: tier plain")
        assertTrue(r.store.hists.isNotEmpty(), "histograms")
        assertEquals(0, otherRecords(r), "no sample, no Space sample, no confusion, race, edge row, no counter")
        assertEquals(0, r.store.sample.size + r.store.sampleSpace.size)
        assertEquals(0, r.c.pendingWords, "no pending word, no word record")
    }

    @Test fun aPasswordFieldNeverSamplesEvenWithTheSampleSwitchOnAndAGainedSpace() {
        val r = Rig(); r.config.tapSample = true; start(r, FieldClass.PASSWORD, true)
        val t = r.tapKey(Keys.SPACE)
        r.c.onTap(TestKb.tap(Keys.SPACE, 5000L).also { it.engineGained = true }) // the stock edge would have called it a letter: a Space sample row elsewhere
        assertEquals(0, r.store.sample.size + r.store.sampleSpace.size)
        assertTrue(t.code == Keys.SPACE && cellTaps(r) == 1, "the plain Space is a cell; the gained one teaches nothing")
    }

    @Test fun aPasswordFieldKeepsNoPostureAndNoLedgerRows() {
        val r = Rig(); start(r, FieldClass.PASSWORD, true)
        typeWithoutWords(r, "abcdef")
        assertFalse(r.c.seeingTaps, "no composing word, no linker, no posture: the tap is not followed")
        assertEquals(null, r.c.composingTaps("abcdef"), "the collector does not hold the taps of the typed run")
        assertTrue(r.c.tapsWanted && r.c.learnsTaps)
    }

    @Test fun anAssistiveTapTeachesNothing() {
        val r = Rig(); start(r, FieldClass.PASSWORD, true)
        r.c.onTap(TestKb.tap('a'.code, 1000L).also { it.assistive = true })
        assertTrue(r.store.isEmpty())
    }

    @Test fun fieldsWithNoComposingWordLearnByTheKeyTappedOnlyWhenTheirSwitchIsOn() {
        for (cls in listOf(FieldClass.EMAIL, FieldClass.URI, FieldClass.OWN_APP, FieldClass.UNKNOWN, FieldClass.LOCKED)) {
            val off = Rig(); start(off, cls, false, words = cls == FieldClass.EMAIL)
            typeWithoutWords(off, "abcde"); off.tapKey(Keys.SPACE); off.c.endField()
            assertTrue(off.store.isEmpty(), "$cls: positions off: today's behavior (nothing)")
            val on = Rig(); start(on, cls, true)
            typeWithoutWords(on, "abcde"); on.tapKey(Keys.SPACE); on.c.endField()
            assertEquals(6, cellTaps(on), "$cls: one cell tap per key tapped")
            assertEquals(0, otherRecords(on), "$cls: aggregates only")
        }
    }

    @Test fun theCollectionSwitchStillRulesEverything() {
        val r = Rig(); r.config.touch = false; start(r, FieldClass.PASSWORD, true)
        typeWithoutWords(r, "abc")
        assertTrue(r.store.isEmpty()); assertFalse(r.c.learnsTaps)
    }

    @Test fun noLeakTurningOnOneClassChangesNothingInAnother() {
        val classes = listOf(FieldClass.PASSWORD, FieldClass.NO_LEARNING, FieldClass.INCOGNITO, FieldClass.EMAIL, FieldClass.URI, FieldClass.OWN_APP, FieldClass.UNKNOWN, FieldClass.LOCKED)
        for (on in classes) for (open in classes) {
            // the switch of [on] is on; the open field is of class [open]: its own switch is read, so only the field of that very class learns
            val r = Rig(); start(r, open, pos = on == open)
            typeWithoutWords(r, "abcdef")
            if (open == FieldClass.NO_LEARNING || open == FieldClass.INCOGNITO) { r.type("hello"); r.commitWord("hello") }
            r.c.endField()
            if (on == open) assertTrue(cellTaps(r) > 0, "$on: learns") else assertTrue(r.store.isEmpty(), "switch of $on is on, field $open: nothing")
        }
    }
}
