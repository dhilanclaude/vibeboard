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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * "Pause key resizing" and the moving labels: while the key targets are held still no label moves, whatever happens (a Shift or Caps Lock, a prior published or a state
 * change, a learned-center or touch-model update, a computation that was already running), and a toggle in either direction puts the labels of the new state on screen in
 * the next frame, not at the next key. Also: a picture traced for the other state of the hold is never committed. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyLabelPauseTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); KeyViz.cacheClear()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
        AcroWord.trust = true; AcroWord.update("hello", CapsMode.OFF)
    }

    @AfterTest fun after() {
        KeyViz.beforeCommitForTest = null
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset(); KeyViz.cacheClear()
        AcroWord.trust = AcroWord.DEFAULT; AcroWord.update("", CapsMode.OFF)
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
    private fun touch(sigma: Double = 0.25) = TouchModel.simple(kg, sigma, tailWeight = 0.04, tailScale = 3.0)

    private fun peaked(code: Int): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.05 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) 0.95 else 0.0 }, 0.05, 1)
    }

    private fun publishPeaked(code: Int): KeyPriors.Snapshot {
        val s = KeyPriors.Snapshot(KeyPriors.currentState(), sig, peaked(code), touch(), kg)
        KeyPriors.publishForTest(s)
        return s
    }

    private val view get() = ks.mainKeyboardView!!

    /** owner-like: free targets, moving labels on, an attached keyboard view, a touch model and a published prior */
    private fun primed(): KeyPriors.Snapshot {
        KeyLabels.setEnabled(true)
        KeyPriors.setTouchForTest(sig, touch())
        KeyLabels.attach(view)
        return publishPeaked('v'.code)
    }

    private fun idle() { shadowOf(Looper.getMainLooper()).idle() }

    /** waits for the label worker and the main thread to finish whatever was asked (the worker is a real thread) */
    private fun settle(until: () -> Boolean = { true }) {
        val end = System.currentTimeMillis() + 4000
        idle()
        while (System.currentTimeMillis() < end) { Thread.sleep(15); idle(); if (until()) { Thread.sleep(60); idle(); return } }
    }

    private fun copy(m: Map<Int, FloatArray>): Map<Int, List<Float>> = m.filter { (_, v) -> Math.abs(v[0]) >= 0.25f || Math.abs(v[1]) >= 0.25f }.mapValues { it.value.toList() }
    private fun shown() = copy(KeyLabels.currentForTest())

    private fun expect(field: dev.vibeboard.engine.decode.TapField): Map<Int, List<Float>> =
        copy(KeyLabels.centroids(kb, field, view.keyDetectorCorrectionX(), view.keyDetectorCorrectionY()))

    private fun contextExpected(snap: KeyPriors.Snapshot) = expect(snap.field(KeyPriors.mode, KeyPriors.touchTail, KeyPriors.acroNow(kb)))
    private fun heldExpected() = expect(assertNotNull(KeyPriors.zeroFor(kb)))

    private fun assertLabels(a: Map<Int, List<Float>>, b: Map<Int, List<Float>>, what: String) {
        assertEquals(a.keys, b.keys, "$what: the same labels have moved")
        for ((c, v) in a) for (i in 0..1) assertTrue(Math.abs(v[i] - b[c]!![i]) < 0.05f, "$what: label ${c.toChar()} at ${v} against ${b[c]}")
    }

    private fun start(): Pair<KeyPriors.Snapshot, Map<Int, List<Float>>> {
        val snap = primed()
        KeyLabels.changed(); settle { KeyLabels.currentForTest().isNotEmpty() }
        val live = shown()
        assertTrue(live.isNotEmpty(), "a peaked prior moves some labels (else the test proves nothing)")
        assertLabels(contextExpected(snap), live, "moving")
        assertTrue(contextExpected(snap) != heldExpected(), "the held layout differs from the moving one")
        return snap to live
    }

    @Test fun aToggleOfTheHoldPutsTheLabelsOfTheNewStateOnScreenAtOnceBothWays() {
        val (snap, live) = start()
        for (s in listOf(KeyPriors.PauseState.ONE_SHOT, KeyPriors.PauseState.LOCKED)) {
            KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
            assertLabels(live, shown(), "$s: before (the moving labels are back)")   // OFF: immediately, no settle
            KeyPriors.setPauseState(s)
            assertLabels(heldExpected(), shown(), "$s: held, in the same call (no worker, no key needed)")
            KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
            assertLabels(contextExpected(snap), shown(), "$s: released, in the same call")
        }
    }

    @Test fun aToggleWhileTheLabelWorkerIsStillComputingDiscardsItsStaleResult() {
        val (snap, _) = start()
        // an ask is on its way to the worker (the owner's finger lands the same moment) ...
        KeyLabels.changed()
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        settle()
        assertLabels(heldExpected(), shown(), "held: nothing the worker computed before the toggle was committed")
        KeyLabels.changed()
        KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        settle()
        assertLabels(contextExpected(snap), shown(), "released: likewise")
    }

    @Test fun nothingMovesWhileHeldWhateverHappens() {
        val (_, _) = start()
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        val held = shown()
        assertLabels(heldExpected(), held, "held")
        // a prior published for a later state, a new state, redraws asked by the shapes and the strip
        publishPeaked('q'.code); KeyPriors.invalidate(); KeyLabels.changed(); KeyViz.changed(); settle()
        assertLabels(held, shown(), "a prior and a new state")
        publishPeaked('p'.code); KeyLabels.changed(); settle()
        assertLabels(held, shown(), "a second prior")
    }

    @Test fun aShiftOrCapsLockWhileHeldDoesNotBringTheLastPriorBack() {
        val (_, _) = start()
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        val held = shown()
        // the word becomes acronym-like (second Shift capital, Caps Lock): before the fix the labels were made from the last prior, because none exists for the state
        AcroWord.update("AB", CapsMode.OFF)
        KeyLabels.changed(); settle()
        assertLabels(held, shown(), "the second capital")
        AcroWord.update("hello", CapsMode.OFF)
        KeyLabels.changed(); settle()
        assertLabels(held, shown(), "the word ends")
    }

    @Test fun learnedCentersAndTheTouchModelDoNotMoveTheHeldLayoutUntilItIsReleased() {
        val (snap, _) = start()
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        val zf = assertNotNull(KeyPriors.zeroFor(kb))
        val held = shown()
        // the learner saved new centers / the touch model was rebuilt: the context-free function of a live layout changes, a held one does not
        KeyPriors.setTouchForTest(sig, touch(0.6))
        publishPeaked('v'.code)
        assertSame(zf, assertNotNull(KeyPriors.zeroFor(kb)), "the held function is the one of the moment the hold began")
        KeyLabels.changed(); settle()
        assertLabels(held, shown(), "held: the labels stay")
        KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        assertNotSame(zf, KeyPriors.zeroFor(kb), "released: the live function, with the update")
        assertLabels(contextExpected(snap), shown(), "released: moving again")
    }

    @Test fun aLayoutWithoutCentersWhenTheHoldBeginsGetsNoneUntilItIsReleased() {
        KeyLabels.setEnabled(true); KeyLabels.attach(view)
        KeyPriors.setTouchForTest(sig, null)                      // a fresh process: no touch model, no centers yet
        KeyLabels.changed(); settle()
        assertNull(KeyPriors.zeroFor(kb)); assertTrue(shown().isEmpty(), "printed labels")
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        KeyPriors.setTouchForTest(sig, touch())                   // the first prior arrives during the hold
        KeyLabels.changed(); KeyViz.changed(); settle()
        assertNull(KeyPriors.zeroFor(kb), "held: the layout keeps what it had when the hold began (the taps use the hit regions)")
        assertTrue(shown().isEmpty(), "held: the labels do not jump to the new centers in the middle of the hold")
        KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        assertNotNull(KeyPriors.zeroFor(kb), "released: the centers are there")
    }

    @Test fun aHeldFunctionIsKeptForOneShotAndLockedAndDroppedWhenReleased() {
        start()
        KeyPriors.setPauseState(KeyPriors.PauseState.ONE_SHOT)
        val a = assertNotNull(KeyPriors.zeroFor(kb))
        KeyPriors.setTouchForTest(sig, touch(0.7))
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)   // a double tap: still the same hold
        assertSame(a, KeyPriors.zeroFor(kb), "ONE_SHOT to LOCKED keeps the function")
        KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        assertNotSame(a, KeyPriors.zeroFor(kb), "a new hold takes the layout as it is then")
    }

    @Test fun aPictureTracedForTheOtherStateOfTheHoldIsNeverCommitted() {
        KeyViz.setShapes(true)
        val snap = publishPeaked('n'.code)
        val v = View(latinIME)
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        // control: no toggle, the picture is committed
        KeyViz.fieldChanged()
        for (i in 0 until 6) { KeyViz.runForTest(v, kb, snap, w, h); idle(); if (KeyViz.pictureForTest() != null) break }
        assertNotNull(KeyViz.pictureForTest(), "control: a picture is committed")
        KeyViz.fieldChanged(); KeyViz.resetForTest(); KeyViz.setShapes(true); KeyViz.cacheClear()
        // the hold is toggled while the picture is being traced
        var toggled = false
        KeyViz.beforeCommitForTest = { if (!toggled) { toggled = true; KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED) } }
        for (i in 0 until 6) { KeyViz.runForTest(v, kb, snap, w, h); idle(); if (toggled) break }
        assertTrue(toggled, "the trace reached its commit")
        assertNull(KeyViz.pictureForTest(), "nothing of the old state's trace was committed after the toggle")
        assertEquals(0, KeyViz.cacheSizeForTest(), "and none was cached")
    }
}
