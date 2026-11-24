// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.Cov2
import dev.vibeboard.engine.decode.KeyParams
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One touch model everywhere: with Protected or Free and no prior in play (none computed yet for the state, a field where the machinery is off) a
 * tap gets the same decision function with the context term zero, and so does the key-target view; with a flat prior the function with context
 * decides every pixel the same (the map does not jump when the prior arrives); Off is the personal hit regions pixel for pixel; "Erase collected
 * data" drops the touch model the no-context function holds. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyZeroFieldTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset() }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    /** a touch model with a vertical width 1.3 times the horizontal one (letter pitches 0.22 x 0.286) */
    private fun touch(): TouchModel = TouchModel(kg, kg.keys.map { KeyParams(it.code, 0.0, 0.0, Cov2(0.22 * 0.22, 0.0, 0.286 * 0.286), 50.0) }, 0.04, 3.0, 0.002)

    /** learned offsets up to 3 px and a space edge of 6 px in every letter column above the bar */
    private fun table(rnd: Random) = OffsetTable(sig, kg.keys.map {
        val al = Character.isLetterOrDigit(it.code)
        KeyOffset(it.code, if (al) (rnd.nextInt(7) - 3).toFloat() else 0f, if (al) (rnd.nextInt(7) - 3).toFloat() else 0f, 50, if (Character.isLetter(it.code)) 6f else 0f)
    }, emptyList())

    private fun hitOnly(hit: KeyHit?, x: Int, y: Int): Key? {
        val stock = KeyDetector.stockKeyAt(kb, x, y) ?: return null
        return if (hit == null) stock else HitGuard.detectQuiet(hit, x, y, stock)
    }

    @Test fun offIsThePersonalHitRegionsPixelForPixel() {
        HitEngine.install(table(Random(1)))
        KeyPriors.setTouchForTest(sig, touch())
        KeyPriors.setMode(TapMode.OFF)
        assertNull(KeyPriors.zeroFor(kb), "Off has no decision function")
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val hit = HitEngine.keyHitFor(kb)
        assertNotNull(hit)
        var differ = 0; var n = 0
        for (y in 0 until kb.mOccupiedHeight) for (x in 0 until kb.mOccupiedWidth) { d.vbRefresh(); n++; if (d.detectHitKey(x, y) !== hitOnly(hit, x, y)) differ++ }
        assertEquals(0, differ, "of $n pixels")
    }

    @Test fun withNoPriorATapGetsTheSameFunctionWithoutContextAndTheViewDrawsIt() {
        for (mode in listOf(TapMode.PROTECTED, TapMode.FREE)) {
            HitEngine.reset(); HitEngine.install(table(Random(2)))
            KeyPriors.setTouchForTest(sig, touch())
            KeyPriors.setMode(mode)
            val z = assertNotNull(KeyPriors.zeroFor(kb))
            assertEquals(0.22, z.sigma, 1e-9); assertEquals(0.286, z.sigmaY, 1e-9)
            assertTrue(z.spaceColumns().isNotEmpty(), "the learned space edge is inside the function")
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            val hit = HitEngine.keyHitFor(kb)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val view = KeyViz.labels(kb, 0, 0, hit, null, w, h)
            // the function with a flat prior: the same decisions (the terms are all equal), so the map does not jump when a prior arrives
            val n = KeyPrior.CODES.size
            val flat = KeyPriors.Snapshot(1L, sig, KeyPrior(DoubleArray(n) { 1.0 / n }, 1.0, 0), touch(), kg, offsets = HitEngine.tableFor(sig))
            var differ = 0; var viewDiffer = 0; var jump = 0; var notHit = 0; var px = 0
            for (y in 0 until h) for (x in 0 until w) {
                d.vbRefresh(); px++
                val tap = d.detectHitKey(x, y)
                val stock = KeyDetector.stockKeyAt(kb, x, y) ?: continue
                val dz = KeyPriors.decideZero(z, kb, x, y, hitOnly(hit, x, y)!!, stock, null)
                if (tap !== dz) differ++
                if (view.keyAt(x, y) !== tap) viewDiffer++
                if (KeyPriors.decide(flat, kb, x, y, hitOnly(hit, x, y)!!, stock) !== dz) jump++
                if (tap !== hitOnly(hit, x, y)) notHit++
            }
            assertEquals(0, differ, "$mode: taps not decided by the no-context function, of $px pixels")
            assertEquals(0, viewDiffer, "$mode: pixels the view draws differently from the tap")
            assertEquals(0, jump, "$mode: pixels where a flat prior decides differently")
            println("ONEFIELD app $mode: $px pixels, no-context function == tap == view == flat prior; differs from the hit regions at $notHit pixels")
        }
    }

    @Test fun aFieldWithoutTheMachineryUsesTheFunctionWithoutContext() {
        HitEngine.install(table(Random(3)))
        KeyPriors.setTouchForTest(sig, touch())
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }, Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)   // (the field start reads the setting from the preferences)
        assertTrue(!KeyPriors.wanted(), "no prior in a password field")
        val z = assertNotNull(KeyPriors.zeroFor(kb))
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val hit = HitEngine.keyHitFor(kb)
        var differ = 0
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) {
            d.vbRefresh()
            val stock = KeyDetector.stockKeyAt(kb, x, y) ?: continue
            if (d.detectHitKey(x, y) !== KeyPriors.decideZero(z, kb, x, y, hitOnly(hit, x, y)!!, stock, null)) differ++
        }
        assertEquals(0, differ)
    }

    @Test fun eraseDropsTheTouchModelOfTheFunctionWithoutContext() {
        KeyPriors.setTouchForTest(sig, touch())
        KeyPriors.setMode(TapMode.PROTECTED)
        assertNotNull(KeyPriors.zeroFor(kb))
        KeyPriors.forget()
        assertTrue(!KeyPriors.hasTouchForTest(sig))
        assertNull(KeyPriors.zeroFor(kb), "after the erase: none until a prior is computed from the statistics that are left")
    }
}
