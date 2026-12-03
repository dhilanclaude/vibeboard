// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import dev.vibeboard.typing.AcroWord
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.CapsMode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Steady borders (owner's report on rc4: "all of the drawn lines go away for a very brief moment before returning"): the picture on screen is only ever replaced by a complete one (double
 * buffering). It was cleared when a field started or ended, when a picture was given up on after three mixed traces, and when the shapes could not be made. A frame without lines is
 * a frame whose [KeyViz.frameForTest] is null. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyVizSteadyTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
        AcroWord.trust = true; AcroWord.update("hello", CapsMode.OFF)
        KeyViz.traceTap = null
    }

    @AfterTest fun after() {
        KeyViz.traceTap = null
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
        AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", CapsMode.OFF)
        dev.vibeboard.collect.Keep.resetForTest()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val w: Int get() = kb.mOccupiedWidth
    private val h: Int get() = kb.mOccupiedHeight
    private fun peaked(code: Int): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.01 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) 0.99 else 0.0 }, 0.01, 1)
    }
    private fun snapshot(prior: KeyPrior): KeyPriors.Snapshot {
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        return KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, prior, TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0), kg)
    }

    private val frames = ArrayList<String>()
    /** one frame of the keyboard view: it must carry a complete picture */
    private fun frame(what: String) {
        val p = KeyViz.frameForTest(kb, w, h)
        if (p == null) frames.add("$what: NO PICTURE") else if (p.lines?.complete != true) frames.add("$what: INCOMPLETE") else frames.add("")
    }
    private fun assertAllFramesComplete() = assertEquals(emptyList(), frames.filter { it.isNotEmpty() }, "frames without a complete picture")

    /** the render thread's work for one request, then the main thread's publication; retried because the self-check at random places may refuse a picture now and then */
    private fun make(s: KeyPriors.Snapshot, view: View) {
        for (i in 0 until 6) {
            KeyViz.runForTest(view, kb, s, w, h)
            shadowOf(Looper.getMainLooper()).idle()
            if (KeyViz.frameForTest(kb, w, h) != null) return
        }
    }

    @Test fun everyFrameHasACompletePictureAcrossFieldUpdatesShiftAndRelayouts() {
        KeyViz.setShapes(true)
        val s = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s)
        val view = View(latinIME)
        make(s, view)
        assertNotNull(KeyViz.frameForTest(kb, w, h), "a first picture")
        frame("first")
        val steady = KeyViz.pictureForTest()

        // field updates: a field ends and the next one starts (the keyboard hidden and shown, Enter, a switch of the app's field), with the picture asked for again each time
        for (round in 1..3) {
            KeyPriors.invalidate(KeyPriors.WHY_FIELD); frame("field changed $round")
            KeyViz.fieldClosed(); KeyViz.fieldOpened(); frame("field closed and opened $round")
            KeyViz.runForTest(view, kb, s, w, h); frame("field $round: request ran, publication still queued")
            shadowOf(Looper.getMainLooper()).idle(); frame("field $round: published")
            if (round == 1) assertNotNull(KeyViz.pictureForTest(), "the picture is not cleared by a field change")
        }
        assertNotNull(steady)

        // Shift and Caps Lock presses, also in the middle of a trace (mixed pictures: three retries, then given up)
        val gaveUp0 = KeyViz.mixedGaveUp.get()
        for (press in 1..6) {
            var n = 0
            KeyViz.traceTap = Runnable { if (++n == 300) AcroWord.update("LLM", CapsMode.OFF) }   // the press lands in the middle of the trace
            AcroWord.update("hello", CapsMode.OFF)
            KeyViz.changed(); frame("shift $press: changed")
            val before = KeyViz.pictureForTest()
            for (retry in 0..4) {   // more than the retries of one state: the last one is given up on
                n = 0; AcroWord.update("hello", CapsMode.OFF); KeyViz.fieldChanged(); KeyViz.cacheClear()   // (no cached picture: the trace must run and be mixed)   // each try starts from the unpressed state (and a request that is not "the same as the last") and is flipped in the middle of its trace
                val sp = snapshot(peaked('n'.code)); KeyPriors.publishForTest(sp)   // the field change made the earlier snapshot stale: one for the state as it is
                KeyViz.runForTest(view, kb, sp, w, h); frame("shift $press: render $retry")
                shadowOf(Looper.getMainLooper()).idle(); frame("shift $press: published $retry")
                n = 0
            }
            assertNotNull(before)
        }
        assertTrue(KeyViz.mixedGaveUp.get() > gaveUp0, "the test reached the give-up path; mixed ${KeyViz.mixedPictures.get()}; " + org.robolectric.shadows.ShadowLog.getLogs().filter { it.tag == "VbKeyViz" }.takeLast(5).joinToString(" // ") { it.msg.take(100) })
        KeyViz.traceTap = null

        // relayout: a new keyboard object with the same keys (Shift's layout, a redraw), and a new picture for it
        val old = KeyViz.pictureForTest()
        ks.reloadMainKeyboard(); frame("relayout")
        val s2 = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s2)
        KeyViz.runForTest(view, kb, s2, w, h); frame("relayout: request ran")
        shadowOf(Looper.getMainLooper()).idle(); frame("relayout: published")
        assertNotNull(old)
        assertAllFramesComplete()
    }

    @Test fun aGivenUpPictureLeavesTheLastValidOneOnScreen() {
        KeyViz.setShapes(true)
        val s = snapshot(peaked('n'.code)); KeyPriors.publishForTest(s)
        val view = View(latinIME)
        make(s, view)
        val shown = KeyViz.frameForTest(kb, w, h)
        assertNotNull(shown)
        AcroWord.update("hello", CapsMode.OFF)
        var n = 0
        KeyViz.traceTap = Runnable { if (++n == 300) AcroWord.update("LLM", CapsMode.OFF) }
        val g0 = KeyViz.mixedGaveUp.get()
        for (i in 0..5) {
            n = 0; AcroWord.update("hello", CapsMode.OFF); KeyViz.fieldChanged(); KeyViz.cacheClear()   // a Shift press lands in the middle of the trace
            KeyViz.runForTest(view, kb, s, w, h); shadowOf(Looper.getMainLooper()).idle()
        }
        KeyViz.traceTap = null
        assertTrue(KeyViz.mixedGaveUp.get() > g0, "given up; mixed ${KeyViz.mixedPictures.get()}; " + org.robolectric.shadows.ShadowLog.getLogs().filter { it.tag == "VbKeyViz" }.takeLast(6).joinToString(" // ") { it.msg.take(110) })
        assertSame(shown, KeyViz.frameForTest(kb, w, h), "the last valid picture is still the one on screen")
    }
}
