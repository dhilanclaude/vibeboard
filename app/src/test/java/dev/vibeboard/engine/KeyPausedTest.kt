// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.settings.VbSearch
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.defaultClipboardToolbarPref
import helium314.keyboard.latin.utils.defaultPinnedToolbarPref
import helium314.keyboard.latin.utils.defaultToolbarPref
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsContainer
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Pause key resizing" (the strip's button): while paused every tap, the key shapes and the moving labels use the decision function without context
 * (what a field without a prior uses), resuming brings the context back, the next different field ends the pause, and the button's setting is off by
 * default and found by the settings search. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyPausedTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "protected") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.PROTECTED)
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    private fun touch() = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0)

    private fun peaked(code: Int): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.05 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) 0.95 else 0.0 }, 0.05, 1)
    }

    private fun publishPeaked(code: Int): KeyPriors.Snapshot {
        val s = KeyPriors.Snapshot(KeyPriors.currentState(), sig, peaked(code), touch(), kg)
        KeyPriors.publishForTest(s)
        return s
    }

    /** the key every sampled point gets through a new touch of the key detector */
    private fun tapMap(): List<Key?> {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) { d.vbRefresh(); out.add(d.detectHitKey(x, y)) }
        return out
    }

    /** the decision function without context at the same points */
    private fun zeroMap(): List<Key?> {
        val z = assertNotNull(KeyPriors.zeroFor(kb))
        val out = ArrayList<Key?>()
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) {
            val stock = KeyDetector.stockKeyAt(kb, x, y)
            out.add(if (stock == null) null else KeyPriors.decideZero(z, kb, x, y, stock, stock, null))
        }
        return out
    }

    private fun differ(a: List<Key?>, b: List<Key?>) = a.indices.count { a[it] !== b[it] }

    @Test fun pausingMakesEveryTapTheDecisionWithoutContextAndResumingRestoresTheContext() {
        KeyPriors.setTouchForTest(sig, touch())
        val snap = publishPeaked('v'.code)
        assertTrue(KeyPriors.wanted() && !KeyPriors.paused)
        assertTrue(KeyPriors.usable(kb) === snap)
        val zero = zeroMap()
        val active = tapMap()
        assertTrue(differ(active, zero) > 0, "a peaked prior must change some taps (else the test proves nothing)")

        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        assertTrue(KeyPriors.paused)
        assertNull(KeyPriors.usable(kb)); assertNull(KeyPriors.usableSecond(kb)); assertNull(KeyPriors.snapshotFor(snap.stateId, sig))
        assertEquals(0, differ(tapMap(), zero), "paused: a tap is decided by the function without context")
        // the key-target view and the labels draw the same map: no snapshot for them
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        val view = KeyViz.labels(kb, 0, 0, HitEngine.keyHitFor(kb), KeyPriors.snapshotFor(snap.stateId, sig), w, h)
        var viewDiffer = 0
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        for (y in 0 until h step 3) for (x in 0 until w step 3) { d.vbRefresh(); if (view.keyAt(x, y) !== d.detectHitKey(x, y)) viewDiffer++ }
        assertEquals(0, viewDiffer, "paused: the picture is the tap map")

        KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        assertFalse(KeyPriors.paused)
        assertTrue(KeyPriors.usable(kb) === snap)
        assertEquals(0, differ(tapMap(), active), "resumed: the context is back")
    }

    private var nowNs = 5_000_000_000L
    private fun fakeClock() { nowNs = 5_000_000_000L; KeyPriors.clock = { nowNs } }
    private fun advanceMs(ms: Long) { nowNs += ms * 1_000_000L }
    private val S = KeyPriors.PauseState.entries

    @Test fun threeStatesLikeShiftSingleTapOneShotDoubleTapLockedTapOff() {
        fakeClock()
        assertEquals(android.view.ViewConfiguration.getDoubleTapTimeout().toLong(), KeyPriors.doubleTapMs(), "the system's double-tap timeout, as Shift uses")
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState); assertFalse(KeyPriors.paused)
        KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState); assertTrue(KeyPriors.paused && KeyPriors.isStatic)
        advanceMs(KeyPriors.doubleTapMs() - 50); KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.LOCKED, KeyPriors.pauseState, "a second tap within the double-tap timeout locks")
        advanceMs(10_000); KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState, "a tap on LOCKED returns to OFF")
        advanceMs(10); KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState, "and the next tap is a first tap again")
    }

    @Test fun aSecondTapAfterTheTimeoutIsTwoSingleTaps() {
        fakeClock()
        KeyPriors.tapPauseButton(); assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState)
        advanceMs(KeyPriors.doubleTapMs() + 50)
        KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState, "ONE_SHOT, then a later tap: off (not locked)")
        KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState)
    }

    @Test fun listenersHearEveryChangeAndOnlyChanges() {
        fakeClock()
        val seen = ArrayList<KeyPriors.PauseState>()
        val l = Runnable { seen.add(KeyPriors.pauseState) }
        KeyPriors.addPauseListener(l)
        KeyPriors.tapPauseButton(); advanceMs(100); KeyPriors.tapPauseButton(); KeyPriors.tapPauseButton()
        assertEquals(listOf(KeyPriors.PauseState.ONE_SHOT, KeyPriors.PauseState.LOCKED, KeyPriors.PauseState.OFF), seen)
        KeyPriors.setPauseState(KeyPriors.PauseState.OFF); assertEquals(3, seen.size, "no change, no call")
        KeyPriors.removePauseListener(l)
        KeyPriors.tapPauseButton(); assertEquals(3, seen.size)
    }

    @Test fun oneShotEndsInADifferentFieldLockedStaysAcrossFields() {
        fakeClock()
        VbCollect.startField(latinIME, EditorInfo().apply { packageName = "synthetic.one"; fieldId = 7; inputType = 1 }, Settings.getValues())
        KeyPriors.tapPauseButton()
        VbCollect.startField(latinIME, EditorInfo().apply { packageName = "synthetic.one"; fieldId = 7; inputType = 1 }, Settings.getValues())
        assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState, "the same field started again keeps ONE_SHOT")
        VbCollect.startField(latinIME, EditorInfo().apply { packageName = "synthetic.one"; fieldId = 8; inputType = 1 }, Settings.getValues())
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState, "another field of the same app ends ONE_SHOT")
        KeyPriors.tapPauseButton(); advanceMs(100); KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.LOCKED, KeyPriors.pauseState)
        VbCollect.startField(latinIME, EditorInfo().apply { packageName = "synthetic.two"; fieldId = 9; inputType = 1 }, Settings.getValues())
        VbCollect.startField(latinIME, EditorInfo().apply { packageName = "synthetic.three"; fieldId = 1; inputType = 129 }, Settings.getValues())
        assertEquals(KeyPriors.PauseState.LOCKED, KeyPriors.pauseState, "LOCKED stays across fields (and apps) until tapped again")
        KeyPriors.tapPauseButton(); assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState)
    }

    @Test fun turningKeyTargetsOffEndsEveryHold() {
        KeyPriors.setPauseState(KeyPriors.PauseState.ONE_SHOT)
        KeyPriors.setMode(TapMode.FREE); assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState)
        KeyPriors.setMode(TapMode.OFF); assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState)
        KeyPriors.setMode(TapMode.PROTECTED)
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        KeyPriors.setMode(TapMode.OFF); assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState)
    }

    /** a real press through the keyboard view: down and up at (x, y) of the keyboard; returns the text typed after "xy" */
    private fun press(x: Float, y: Float): String {
        ShadowInputMethodService.reset()
        ShadowInputMethodService.text = "xy"; ShadowInputMethodService.selectionStart = 2; ShadowInputMethodService.selectionEnd = 2
        val view = ks.mainKeyboardView!!
        fun ev(action: Int, t: Long): MotionEvent {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
            val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x + view.paddingLeft; this.y = y + view.paddingTop; pressure = 0.4f })
            return MotionEvent.obtain(t - 20, t, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        }
        pressT += 400
        view.onTouchEvent(ev(MotionEvent.ACTION_DOWN, pressT)); pressT += 60
        view.onTouchEvent(ev(MotionEvent.ACTION_UP, pressT))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        return ShadowInputMethodService.text.toString().removePrefix("xy")
    }
    private var pressT = 10_000L

    /** a point where the peaked prior (on 'v') decides another letter key than the decision without context, and the two letters */
    private fun contested(): Triple<Float, Float, Pair<Char, Char>> {
        val z = assertNotNull(KeyPriors.zeroFor(kb))
        for (y in 0 until kb.mOccupiedHeight step 3) for (x in 0 until kb.mOccupiedWidth step 3) {
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }; d.vbRefresh()
            val a = d.detectHitKey(x, y) ?: continue
            val stock = KeyDetector.stockKeyAt(kb, x, y) ?: continue
            val s = KeyPriors.decideZero(z, kb, x, y, stock, stock, null)
            if (a !== s && a.code > 0 && s.code > 0 && Character.isLetter(a.code) && Character.isLetter(s.code)) return Triple(x.toFloat(), y.toFloat(), a.code.toChar() to s.code.toChar())
        }
        throw AssertionError("no contested point")
    }

    private fun primed() { ks.reloadMainKeyboard(); KeyPriors.setTouchForTest(sig, touch()); publishPeaked('v'.code) }

    @Test fun oneShotMakesExactlyOnePressStaticThenTheContextIsBack() {
        fakeClock()
        primed()
        val (x, y, c) = contested(); val (active, static) = c
        assertEquals(active.toString(), press(x, y).takeLast(1), "baseline: the context decides")
        primed()
        KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState)
        assertEquals(static.toString(), press(x, y).takeLast(1), "ONE_SHOT: the next press is static")
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState, "and its completion ends the one-shot")
        primed()
        assertEquals(active.toString(), press(x, y).takeLast(1), "the press after that is context-aware again")
    }

    @Test fun aModifierPressDoesNotUseUpTheOneShot() {
        fakeClock()
        primed()
        val (x, y, c) = contested()
        KeyPriors.tapPauseButton()
        val shift = assertNotNull(kb.getKey(helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.SHIFT))
        press(shift.x + shift.width / 2f, shift.y + shift.height / 2f)
        assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState, "shift (a modifier) is not the press the one-shot is for")
        ks.reloadMainKeyboard(); primed()
        assertEquals(c.second.toString(), press(x, y).takeLast(1), "the next letter is static")
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState)
    }

    @Test fun lockedStaysStaticAcrossPressesAndFieldsUntilTapped() {
        fakeClock()
        primed()
        val (x, y, c) = contested()
        KeyPriors.tapPauseButton(); advanceMs(80); KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.LOCKED, KeyPriors.pauseState)
        for (i in 1..3) {
            primed()
            assertEquals(c.second.toString(), press(x, y).takeLast(1), "LOCKED: press $i is static")
            assertEquals(KeyPriors.PauseState.LOCKED, KeyPriors.pauseState)
        }
        VbCollect.startField(latinIME, EditorInfo().apply { packageName = "synthetic.other"; fieldId = 3; inputType = 1 }, Settings.getValues())
        primed()
        assertEquals(c.second.toString(), press(x, y).takeLast(1), "still static in another field")
        advanceMs(5_000); KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState)
        primed()
        assertEquals(c.first.toString(), press(x, y).takeLast(1), "tapped again: the context is back")
    }

    @Test fun theDrawingDoesNotWaitForAPriorWhileTheKeyTargetsAreHeld() {
        val computing = KeyPriors.computeWanted()
        assertEquals(computing, KeyViz.priorExpected(), "moving: a prior is expected when one is computed")
        for (s in listOf(KeyPriors.PauseState.ONE_SHOT, KeyPriors.PauseState.LOCKED)) {
            KeyPriors.setPauseState(s)
            assertFalse(KeyViz.priorExpected(), "$s: none is computed, the static picture is drawn at once")
        }
        KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        assertEquals(computing, KeyViz.priorExpected())
    }

    @Test fun theThreeStatesKeepOneIconAndDifferByTheKeysLookAndText() {
        val icons = S.map { PauseButton.icon(it) }; val texts = S.map { latinIME.getString(PauseButton.text(it)) }
        assertEquals(1, icons.toSet().size, "one icon, the diagonal arrows, in every state")
        assertEquals(helium314.keyboard.latin.R.drawable.ic_vb_key_targets, icons[0])
        assertNotNull(androidx.core.content.ContextCompat.getDrawable(latinIME, icons[0]))
        assertEquals(3, texts.toSet().size, "three descriptions"); assertTrue(texts.none { it.isBlank() })
        assertEquals(3, S.map { PauseButton.look(it) }.toSet().size, "three looks: dimmed, full color, full color on a highlight")
        assertFalse(PauseButton.bright(KeyPriors.PauseState.OFF)); assertTrue(PauseButton.bright(KeyPriors.PauseState.ONE_SHOT) && PauseButton.bright(KeyPriors.PauseState.LOCKED))
        assertTrue(PauseButton.highlighted(KeyPriors.PauseState.LOCKED)); assertFalse(PauseButton.highlighted(KeyPriors.PauseState.ONE_SHOT) || PauseButton.highlighted(KeyPriors.PauseState.OFF))
    }

    @Test fun shapesAndLabelsFollowEveryStateAtOnce() {
        KeyPriors.setTouchForTest(sig, touch())
        val snap = publishPeaked('v'.code)
        for (s in listOf(KeyPriors.PauseState.ONE_SHOT, KeyPriors.PauseState.LOCKED)) {
            KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
            assertTrue(KeyPriors.snapshotFor(snap.stateId, sig) === snap)
            KeyPriors.setPauseState(s)
            assertNull(KeyPriors.snapshotFor(snap.stateId, sig), "$s: the shapes and the labels draw the static layout at once")
            assertNull(KeyPriors.usable(kb))
        }
    }

    @Test fun theSettingIsOffByDefaultAndInTheSettingsSearch() {
        assertFalse(KeyPriors.PAUSE_KEY_DEFAULT)
        assertFalse(latinIME.prefs().getBoolean(KeyPriors.PAUSE_KEY_PREF, KeyPriors.PAUSE_KEY_DEFAULT))
        assertTrue(VbSearch.entries.any { it.key == KeyPriors.PAUSE_KEY_PREF })
        assertTrue(KeyPriors.PAUSE_KEY_PREF in SettingsContainer(latinIME).keys)
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState, "nothing is held after a start")
    }

    @Test fun theToolbarKeyIsPinnedByItsSettingNotListedAndHasIconAndTexts() {
        val k = ToolbarKey.KEY_TARGETS_PAUSE
        for (list in listOf(defaultToolbarPref, defaultPinnedToolbarPref, defaultClipboardToolbarPref)) assertFalse(list.contains(k.name), "not in a list the user edits")
        assertNotNull(KeyboardIconsSet.instance.getNewDrawable(k.name, latinIME))
        assertTrue(latinIME.getString(helium314.keyboard.latin.R.string.key_targets_pause).isNotBlank())
    }
}
