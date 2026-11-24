// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The two pictures of the key-target view agree where the context says nothing: with a uniform prior and the same learned offsets, the decision function
 * (centres = printed centre + offset, one shared width) and the personal hit regions (the printed cells moved by the offsets) give a touch the same key,
 * except along the slanted borders of staggered rows, at the space bar (its edge is not a rectangle that moves) and at the one-pitch neighbourhood.
 * Without the offsets the function's picture sits near the printed cells (this is what a snapshot made without them looked like). Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyShapeTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard(); ShadowInputMethodService.reset(); VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true; KeyPriors.resetForTest(); KeyViz.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues()); KeyPriors.enabled = true
    }
    private val kb: Keyboard get() = ks.keyboard!!

    private fun uniform(): KeyPrior { val n = KeyPrior.CODES.size; return KeyPrior(DoubleArray(n) { 1.0 / n }, 0.0, 1) }

    /** letters moved like a thumb typist's: the top row down, the bottom row up, a few keys sideways (fractions of the key width) */
    private fun table(pitch: Double): OffsetTable {
        val g = VbTouch.geometryFor(kb)!!
        val rowsY = kb.sortedKeys.filter { !it.isSpacer && it.code in 'a'.code..'z'.code }.map { it.y }.distinct().sorted()
        return OffsetTable(g.profile.signature, g.keyTable().map { k ->
            val key = kb.getKey(k.code)
            if (key == null || !Character.isLetterOrDigit(k.code)) return@map KeyOffset(k.code, 0f, 0f, 50)
            val r = rowsY.indexOf(key.y)
            var dx = 0.0; var dy = if (k.code in '0'.code..'9'.code) 0.25 else if (r == 0) 0.23 else if (r == 1) 0.08 else -0.32
            when (k.code.toChar()) { 'g', 'y', 'n' -> dx = 0.28; 't', 'b' -> dx = -0.28; 'k' -> { dx = 0.5; dy = 0.0 }; 'x' -> { dx = 0.0; dy = -0.5 } }
            KeyOffset(k.code, (dx * pitch).toFloat(), (dy * pitch).toFloat(), 50)
        }, emptyList())
    }

    /** share of the pixels (those that belong to some key) whose key differs between two maps */
    private fun differ(a: KeyViz.Labels, b: KeyViz.Labels, stock: KeyViz.Labels, w: Int, h: Int): Double {
        var n = 0; var tot = 0
        for (y in 0 until h) for (x in 0 until w) {
            if (stock.keyAt(x, y) == null && a.keyAt(x, y) == null && b.keyAt(x, y) == null) continue
            tot++; if (a.keyAt(x, y) !== b.keyAt(x, y)) n++
        }
        return n.toDouble() / tot
    }

    @Test fun withTheSameOffsetsAUniformPriorGivesNearlyThePersonalRegions() {
        val g = VbTouch.geometryFor(kb)!!
        val t = table(kb.mOccupiedWidth / 10.0)
        HitEngine.install(t)
        val hit = HitEngine.keyHitFor(kb)!!
        val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
        val kg = ShadowTouch.keyboardGeometry(g)
        fun snap(offsets: OffsetTable?) = KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, uniform(), TouchModel.simple(kg, 0.23, tailWeight = 0.04, tailScale = 3.0), kg, offsets = offsets)
        val stock = KeyViz.labels(kb, 0, 0, null, null, w, h, stockOnly = true)
        val hits = KeyViz.labels(kb, 0, 0, hit, null, w, h)
        for (m in listOf(TapMode.FREE, TapMode.PROTECTED)) {
            KeyPriors.setMode(m)
            val withOffsets = KeyViz.labels(kb, 0, 0, hit, snap(t), w, h)
            val without = KeyViz.labels(kb, 0, 0, hit, snap(null), w, h)
            val near = differ(hits, withOffsets, stock, w, h)
            val moved = differ(stock, withOffsets, stock, w, h)
            val unmoved = differ(stock, without, stock, w, h)
            assertTrue(near < 0.05, "$m: hit regions and the function with a uniform prior differ in ${100 * near} % of the pixels")
            assertTrue(moved > 0.08, "$m: the function with the learned offsets moves the picture off the printed cells (${100 * moved} %)")
            assertTrue(unmoved < 0.03, "$m: without the offsets the function's picture is the printed cells' (${100 * unmoved} %)")
        }
    }
}
