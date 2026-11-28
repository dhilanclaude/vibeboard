// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.settings.oldDefaults
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.ModelKeyPrior
import dev.vibeboard.engine.decode.ModelLetterTable
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.TokenScore
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardSwitcher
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/** Model-mixed key targets: which word a model letter table serves, and the snapshot's rules. Synthetic tokens and numbers only. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class ModelKeyPriorsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val engine = LlmEngine(FakeBackend())

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        KeyPriors.resetForTest(); ModelKeyPriors.resetForTest()
        latinIME.prefs().edit { oldDefaults(); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }   // written for the defaults before generation 1
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
        KeyPriors.runner = { }          // no prior jobs: only the bookkeeping is tested here
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; ModelKeyPriors.resetForTest(); engine.shutdown() }

    private val tokens = listOf(TokenScore(1, ln(0.5).toFloat()), TokenScore(2, ln(0.3).toFloat()), TokenScore(3, ln(0.2).toFloat()))
    private val pieces = listOf(" they", " then", " cat")

    @Test fun theSlotFollowsTheWord() {
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        val s = KeyPriors.slot()
        KeyPriors.stateChanged("t", arrayOf("we", "have")); assertEquals(s, KeyPriors.slot(), "a letter of the same word")
        KeyPriors.stateChanged("th", arrayOf("we", "have")); assertEquals(s, KeyPriors.slot())
        KeyPriors.stateChanged("t", arrayOf("we", "have")); assertEquals(s, KeyPriors.slot(), "a backspace inside the word")
        KeyPriors.stateChanged("", arrayOf("we", "have")); assertNotEquals(s, KeyPriors.slot(), "the word emptied after letters")
        val s2 = KeyPriors.slot()
        KeyPriors.stateChanged("", arrayOf("have", "the")); assertNotEquals(s2, KeyPriors.slot(), "a word committed")
        val s3 = KeyPriors.slot()
        KeyPriors.stateChanged(null, null); assertNotEquals(s3, KeyPriors.slot(), "unknown state")
        val s4 = KeyPriors.slot()
        KeyPriors.invalidate(); assertNotEquals(s4, KeyPriors.slot(), "a pick, a cursor move, a field change")
        val s5 = KeyPriors.slot()
        KeyPriors.forget(); assertNotEquals(s5, KeyPriors.slot(), "an erase")
        // the same two previous words again after another word (ha ha ha): the space after letters still starts a new slot
        KeyPriors.stateChanged("ha", arrayOf("ha", "ha")); val s6 = KeyPriors.slot()
        KeyPriors.stateChanged("", arrayOf("ha", "ha")); assertNotEquals(s6, KeyPriors.slot())
    }

    @Test fun aTableServesOnlyTheWordItWasAskedFor() {
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        ModelKeyPriors.requested(engine, "We have ")
        assertEquals(ModelKeyPriors.TOKENS, engine.boundaryTokens)
        assertNotNull(engine.boundaryTap)
        ModelKeyPriors.boundary("We have ", tokens, pieces)
        val slot = KeyPriors.slot()
        assertNotNull(ModelKeyPriors.tableFor(slot))
        val ng = KeyPrior.flat(KeyPriorParams())
        assertNotNull(ModelKeyPriors.mixedFor(slot, "th", ng, record = false))
        KeyPriors.stateChanged("t", arrayOf("we", "have"))
        assertNotNull(ModelKeyPriors.tableFor(KeyPriors.slot()), "the letters of the word keep it")
        // the next word: never the old table
        KeyPriors.stateChanged("", arrayOf("have", "they"))
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        assertNull(ModelKeyPriors.mixedFor(KeyPriors.slot(), "", ng, record = false))
        // an answer for another text than asked: dropped
        ModelKeyPriors.requested(engine, "We have they ")
        ModelKeyPriors.boundary("We have them ", tokens, pieces)
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        // an answer that comes after the word slot moved on: dropped
        ModelKeyPriors.requested(engine, "We have they ")
        KeyPriors.stateChanged("x", arrayOf("have", "they")); KeyPriors.stateChanged("xy", arrayOf("they", "said"))   // the first character keeps the slot (docs section 82); a later change of the words before does not
        ModelKeyPriors.boundary("We have they ", tokens, pieces)
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        // erase: nothing kept
        KeyPriors.stateChanged("", arrayOf("they", "said")); ModelKeyPriors.requested(engine, "They said ")
        ModelKeyPriors.boundary("They said ", tokens, pieces)
        assertNotNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
        KeyPriors.forget()
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
    }

    @Test fun withKeyTargetsOffTheDecodeKeepsNothing() {
        KeyPriors.enabled = false
        engine.boundaryTap = LlmEngine.BoundaryTap { _, _, _ -> }
        ModelKeyPriors.requested(engine, "We have ")
        assertNull(engine.boundaryTap)
        ModelKeyPriors.boundary("We have ", tokens, pieces)
        assertNull(ModelKeyPriors.tableFor(KeyPriors.slot()))
    }

    @Test fun theSnapshotsOtherRule() {
        val g = KeyboardGeometry.standard()
        val tm = TouchModel.simple(g, 0.25)
        val ng = KeyPrior.flat(KeyPriorParams())
        val t = ModelLetterTable.build(pieces, doubleArrayOf(ln(0.5), ln(0.3), ln(0.2)))
        val mixed = ModelKeyPrior.mix(ng, t, "", ModelKeyPriors.MIX)
        assertNull(KeyPriors.Snapshot(1, "s", ng, tm, g).modelOther(), "no model prior: no other rule")
        val off = KeyPriors.Snapshot(1, "s", ng, tm, g, ng, mixed, false)
        assertSame(mixed, off.modelOther()!!.prior); assertSame(off.cands, off.modelOther()!!.cands)
        val on = KeyPriors.Snapshot(1, "s", mixed, tm, g, ng, mixed, true)
        assertSame(ng, on.modelOther()!!.prior)
    }
}
