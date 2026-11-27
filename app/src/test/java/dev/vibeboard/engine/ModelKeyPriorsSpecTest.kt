// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.PredictResult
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

/**
 * The speculative request of the model's letter table at the touch-down of Space or a mark (docs section 82): taken over by the commit when the text is the same, dropped when
 * it is not (a correction, a pick), and the age bins of the export's histogram. Synthetic tokens only; the engine request itself is replaced by a recorder.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class ModelKeyPriorsSpecTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val engine = LlmEngine(FakeBackend())
    private val tokens = listOf(TokenScore(1, ln(0.5).toFloat()), TokenScore(2, ln(0.3).toFloat()))
    private val pieces = listOf(" they", " then")
    private val requests = ArrayList<String>()
    private var now = 1_000_000_000L
    private val submit: (String, (LlmOutcome<PredictResult>) -> Unit) -> Any? = { t, _ -> requests.add(t); Any() }

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        KeyPriors.resetForTest(); ModelKeyPriors.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
        KeyPriors.runner = { }
        ModelKeyPriors.modelLoaded = { true }
        ModelKeyPriors.clockNs = { now }
        requests.clear()
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; ModelKeyPriors.resetForTest(); engine.shutdown() }

    private fun spec(text: String) = ModelKeyPriors.speculateWith(engine, text, submit)

    @Test fun theCommitTakesOverASpeculationWithTheSameTextAndAsksNothingAgain() {
        KeyPriors.stateChanged("they", arrayOf("we", "have"))
        assertTrue(spec("We have they "))
        assertEquals(listOf("We have they "), requests)
        assertFalse(spec("We have they "), "the same text again (a second finger): no second request")
        now += 60_000_000L
        KeyPriors.stateChanged("", arrayOf("have", "they"))     // the commit: a new word slot
        assertTrue(ModelKeyPriors.adoptSpeculation("We have they "))
        assertEquals(1, requests.size, "no request of its own")
        assertTrue(ModelKeyPriors.alreadyAsked("We have they"))
        assertFalse(ModelKeyPriors.speculating())
        ModelKeyPriors.boundary("We have they ", tokens, pieces)   // the answer comes after the commit: held for the new slot
        assertNotNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        val h = ModelKeyPriors.hookState(KeyPriors.slot(), 0)
        assertTrue("kind=spec" in h && " tbl=have" in h, h)
    }

    @Test fun anAnswerThatArrivedBeforeTheCommitIsHeldAtOnce() {
        KeyPriors.stateChanged("they", arrayOf("we", "have"))
        spec("We have they ")
        val oldSlot = KeyPriors.slot()
        ModelKeyPriors.boundary("We have they ", tokens, pieces)   // before the commit: kept with the speculation, not for the slot of the word being typed
        assertNull(ModelKeyPriors.tableFor(oldSlot))
        now += 50_000_000L
        KeyPriors.stateChanged("", arrayOf("have", "they"))
        assertTrue(ModelKeyPriors.adoptSpeculation("We have they "))
        assertNotNull(ModelKeyPriors.tableFor(KeyPriors.slot()), "there before the first letter")
        assertEquals(15, ModelKeyPriors.firstTapAgeBin(KeyPriors.slot() + 1000), "an unknown slot: nothing asked")
    }

    @Test fun aCorrectionAtTheCommitDropsTheSpeculationAndNothingStaleIsLeft() {
        KeyPriors.stateChanged("teh", arrayOf("we", "have"))
        spec("We have teh ")
        KeyPriors.stateChanged("", arrayOf("have", "the"))
        assertFalse(ModelKeyPriors.adoptSpeculation("We have the "), "the committed word is not the one assumed")
        assertFalse(ModelKeyPriors.speculating())
        assertFalse(ModelKeyPriors.alreadyAsked("We have teh "))
        // the commit asks as before, and a late answer to the dropped speculation is nobody's: it neither serves nor marks the new slot's table stale
        ModelKeyPriors.requested(engine, "We have the ", "start")
        ModelKeyPriors.boundary("We have teh ", tokens, pieces)
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        assertFalse(" tbl=stale" in ModelKeyPriors.hookState(KeyPriors.slot(), 0))
        ModelKeyPriors.boundary("We have the ", tokens, pieces)
        assertNotNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
    }

    @Test fun aSpeculationForAnotherKeyReplacesTheOpenOne() {
        KeyPriors.stateChanged("they", arrayOf("we", "have"))
        spec("We have they ")
        assertTrue(spec("We have they."), "a mark: another text")
        assertEquals(listOf("We have they ", "We have they."), requests)
        KeyPriors.stateChanged("", arrayOf("have", "they"))
        assertTrue(ModelKeyPriors.adoptSpeculation("We have they. "), "a mark and the space after it read the same words")
    }

    @Test fun aSpeculationThatNoCommitTookUpDiesWithTheNextKeyOrTime() {
        KeyPriors.stateChanged("they", arrayOf("we", "have"))
        spec("We have they ")
        ModelKeyPriors.discardSpeculation("moved")                  // the word went on (the finger slid off the key)
        assertFalse(ModelKeyPriors.speculating())
        spec("We have they ")
        now += 600_000_000L; ModelKeyPriors.expireSpeculation()
        assertTrue(ModelKeyPriors.speculating(), "600 ms: a long press of Space may still commit")
        now += 200_000_000L; ModelKeyPriors.expireSpeculation()
        assertFalse(ModelKeyPriors.speculating())
        assertFalse(ModelKeyPriors.adoptSpeculation("We have they "), "nothing to take over")
    }

    @Test fun aSpeculationWhoseJobFailedIsNotTakenOver() {
        var done: ((LlmOutcome<PredictResult>) -> Unit)? = null
        KeyPriors.stateChanged("they", arrayOf("we", "have"))
        ModelKeyPriors.speculateWith(engine, "We have they ") { _, cb -> done = cb; Any() }
        done!!(LlmOutcome.Failed("x"))
        KeyPriors.stateChanged("", arrayOf("have", "they"))
        assertFalse(ModelKeyPriors.adoptSpeculation("We have they "), "the commit asks itself")
    }

    @Test fun theFirstCharacterOfAWordKeepsTheSlotOfTheWordStart() {
        KeyPriors.stateChanged("", arrayOf("we", "have", "gone"))   // a word start after a line break: three words before it
        val start = KeyPriors.slot()
        ModelKeyPriors.requested(engine, "We have gone\n", "start")
        KeyPriors.stateChanged("d", arrayOf("x"))                    // the first letter: the context reads differently now
        assertEquals(start, KeyPriors.slot(), "same word, same slot (before: a new slot, the table's answer thrown away as stale)")
        ModelKeyPriors.boundary("We have gone\n", tokens, pieces)
        assertNotNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        KeyPriors.stateChanged("do", arrayOf("x"))
        assertEquals(start, KeyPriors.slot())
        KeyPriors.stateChanged("do", arrayOf("y"))                   // later in the word the context changed: another slot, as before
        assertTrue(KeyPriors.slot() != start)
        val s2 = KeyPriors.slot()
        KeyPriors.stateChanged("", arrayOf("y"))                     // back to the start (Backspace): a new slot
        assertTrue(KeyPriors.slot() != s2)
    }

    @Test fun theAgeBinsOfTheFirstTap() {
        KeyPriors.stateChanged("they", arrayOf("we", "have"))
        spec("We have they ")
        now += 40_000_000L
        KeyPriors.stateChanged("", arrayOf("have", "they"))
        assertTrue(ModelKeyPriors.adoptSpeculation("We have they "))
        val slot = KeyPriors.slot()
        assertEquals(1, ModelKeyPriors.firstTapKind(slot))
        assertEquals(2, ModelKeyPriors.firstTapAgeBin(slot, now + 10_000_000L), "50 ms")
        assertEquals(4, ModelKeyPriors.firstTapAgeBin(slot, now + 60_000_000L), "100 ms")
        assertEquals(8, ModelKeyPriors.firstTapAgeBin(slot, now + 2_000_000_000L), "2 s")
        assertEquals(0, ModelKeyPriors.firstTapAgeBin(slot, now - 40_000_000L), "at the request")
    }
}
