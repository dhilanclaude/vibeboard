// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.TokenScore
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.ln
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The model's letter table of one word slot: the requests of the slot share their answers, and the test hook can tell the table's state (docs section 76). Synthetic tokens only. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class ModelKeyPriorsShareTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val engine = LlmEngine(FakeBackend())
    private val tokens = listOf(TokenScore(1, ln(0.5).toFloat()), TokenScore(2, ln(0.3).toFloat()))
    private val pieces = listOf(" they", " then")

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        KeyPriors.resetForTest(); ModelKeyPriors.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
        KeyPriors.runner = { }
        ModelKeyPriors.modelLoaded = { true }
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; ModelKeyPriors.resetForTest(); engine.shutdown() }

    @Test fun anAnswerToAnyRequestOfTheSlotServesIt() {
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        ModelKeyPriors.requested(engine, "We have,", "start")   // the table's own request at the mark
        ModelKeyPriors.requested(engine, "We have, ")           // the strip's prediction after the mark's space: a different text of the same slot
        ModelKeyPriors.boundary("We have,", tokens, pieces)     // the first answer arrives after the second request was made: used, not thrown away
        assertNotNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        // an answer for a text nobody asked in this slot is still dropped
        KeyPriors.stateChanged("", arrayOf("have", "they"))
        ModelKeyPriors.requested(engine, "We have they ")
        ModelKeyPriors.boundary("We have them ", tokens, pieces)
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        // and an answer to a request of an earlier slot
        ModelKeyPriors.boundary("We have, ", tokens, pieces)
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
    }

    @Test fun aTextAskedUpToItsTrailingSpacesIsNotAskedAgain() {
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        ModelKeyPriors.requested(engine, "We have,", "start")
        assertTrue(ModelKeyPriors.alreadyAsked("We have, "))
        assertTrue(ModelKeyPriors.alreadyAsked("We have,"))
        assertFalse(ModelKeyPriors.alreadyAsked("We have there"))
        KeyPriors.stateChanged("", arrayOf("have", "they"))
        assertFalse(ModelKeyPriors.alreadyAsked("We have,"), "another slot")
    }

    @Test fun theHooksStateOfTheTable() {
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        val slot = KeyPriors.slot()
        assertTrue(" tbl=never " in ModelKeyPriors.hookState(slot, 5) + " ")
        ModelKeyPriors.requested(engine, "We have ", "start")
        assertTrue(" tbl=pending " in ModelKeyPriors.hookState(slot, 5) + " ")
        assertTrue("kind=start" in ModelKeyPriors.hookState(slot, 5))
        ModelKeyPriors.answered(slot, false)
        assertTrue(" tbl=dropped " in ModelKeyPriors.hookState(slot, 5) + " ")
        ModelKeyPriors.boundary("We have ", tokens, pieces)
        assertTrue(" tbl=have " in ModelKeyPriors.hookState(slot, 5) + " ")
        ModelKeyPriors.modelLoaded = { false }
        assertTrue(" tbl=off " in ModelKeyPriors.hookState(slot, 5) + " ")
    }

    @Test fun anAnswerThrownAwayShowsAsStale() {
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        val slot = KeyPriors.slot()
        ModelKeyPriors.requested(engine, "We have ")
        ModelKeyPriors.boundary("Something else ", tokens, pieces)
        assertTrue(" tbl=stale " in ModelKeyPriors.hookState(slot, 5) + " ")
    }

    // ---- docs section 210: the model's chance of an emoji, for the emoji key

    @Test fun theModelsChanceOfAnEmojiIsKeptForTheSlotThatAskedAndReadOnlyForTheEmojiKey() {
        dev.vibeboard.strip.EmojiWeights.modelWanted = false
        // the option's state may be left by another test in the same run: start from the default (off)
        FnKeys.resetForTest()
        try {
            KeyPriors.stateChanged("", arrayOf("we", "have"))
            ModelKeyPriors.requested(engine, "We have ")
            assertNull(engine.emojiTap, "neither the strip nor the emoji key wants it: not read")
            FnKeys.on = true
            ModelKeyPriors.requested(engine, "We have ")
            assertNotNull(engine.emojiTap, "the emoji key takes part: read")
            engine.emojiTap!!("We have ", 2e-5)
            assertEquals(2e-5, ModelKeyPriors.emojiFor(KeyPriors.slot()))
            // an answer for a text nobody asked, or for an earlier slot: not kept
            engine.emojiTap!!("Something else ", 0.5)
            assertEquals(2e-5, ModelKeyPriors.emojiFor(KeyPriors.slot()))
            KeyPriors.stateChanged("", arrayOf("have", "they"))
            assertTrue(ModelKeyPriors.emojiFor(KeyPriors.slot()).isNaN())
            engine.emojiTap!!("We have ", 0.5)
            assertTrue(ModelKeyPriors.emojiFor(KeyPriors.slot()).isNaN())
            // the narrow choice keeps the emoji key; with the emoji key out of it nothing is read
            FnKeys.narrow = true; assertTrue(ModelKeyPriors.emojiKeyWants())
            FnKeys.on = false; assertFalse(ModelKeyPriors.emojiKeyWants())
        } finally { FnKeys.resetForTest() }
    }
}
