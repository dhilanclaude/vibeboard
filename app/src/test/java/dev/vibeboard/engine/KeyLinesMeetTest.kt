// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.Decision
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.RegionBorders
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
import kotlin.math.hypot
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The key-shape lines meet (docs section 226): with the emoji key on the keyboard, "Key targets over function keys" on and random learned numbers of the function keys, over synthetic contexts (the
 * space bar, comma, period and a few letters likely; no one's typing), no end of a drawn line misses the line it belongs to by more than [SEEN] px, and every border between two keys in the pixel map of
 * the decision has a drawn line. [DanglingEndsTest] runs without the emoji key and accepts misses of up to 3 px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class], qualifiers = "w360dp-h800dp-xxhdpi")
class KeyLinesMeetTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, true) }
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged(); ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); FnKeys.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); remove(FnKeys.PREF) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    @AfterTest fun after() {
        ContextWeight.setCustom(null)
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset(); FnKeys.resetForTest()
        latinIME.prefs().edit { remove(FnKeys.PREF); remove(Settings.PREF_SHOW_EMOJI_KEY) }
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
    }

    private val kb: Keyboard get() = ks.keyboard!!

    private fun snapshot(prior: KeyPrior): KeyPriors.Snapshot {
        val kg = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
        return KeyPriors.Snapshot(KeyPriors.currentState(), VbTouch.geometryFor(kb)!!.profile.signature, prior, TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.015), kg)
    }

    private fun prior(weights: Map<Int, Double>, p: Double): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        val tot = weights.values.sum()
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> val c = KeyPrior.CODES[i]; (1 - p) * flat.prob(c) + p * (weights[c] ?: 0.0) / tot }, 1 - p, 1)
    }

    private fun contexts(n: Int): List<KeyPrior> {
        val r = java.util.Random(5); val letters = "zxcvbnmasdfgl".map { it.code }
        return List(n) {
            val m = LinkedHashMap<Int, Double>(); m[44] = r.nextDouble(); m[32] = r.nextDouble(); m[46] = r.nextDouble()
            repeat(1 + r.nextInt(4)) { m[letters[r.nextInt(letters.size)]] = r.nextDouble() * r.nextDouble() }
            prior(m, 0.3 + 0.69 * r.nextDouble())
        }
    }

    private fun learned(r: java.util.Random): Map<String, Long> {
        val c = HashMap<String, Long>()
        for (id in listOf("emojikey", "symbols", "shift", "enter", "backspace")) {
            c["$id.start.intended"] = r.nextInt(120).toLong(); c["$id.inside.intended"] = r.nextInt(60).toLong()
            val n = 5L + r.nextInt(80); c["$id.aim_n"] = n
            for (side in listOf("right", "left", "down")) c["$id.aim_$side"] = r.nextInt(300) * n
        }
        for (k in listOf("", "emojikey.")) { c["${k}all.start"] = 600; c["${k}all.inside"] = 2000 }
        return c.mapKeys { FnKeys.PREFIX + it.key }
    }

    private fun marginAt(dec: Decision, x: Double, y: Double) = (0 until 8).any { k -> dec.at((x + 10 * Math.cos(k * Math.PI / 4)).toInt(), (y + 10 * Math.sin(k * Math.PI / 4)).toInt()) == 0 }

    /** how far the end [atStart] of [l] is from the nearest other line, or from a part of [l] itself at least 12 px along it (a loop, a needle) */
    private fun miss(b: RegionBorders, l: RegionBorders.Line, atStart: Boolean): Double {
        val i = if (atStart) 0 else l.size - 1; val x = l.xs[i].toDouble(); val y = l.ys[i].toDouble()
        var d = b.lines.filter { it !== l }.minOfOrNull { Math.sqrt(it.dist2(x, y)) } ?: Double.MAX_VALUE
        var arc = 0.0; var q = i; val st = if (atStart) 1 else -1
        while (q + st in 0 until l.size) {
            val s = RegionBorders.Line(0, 1, floatArrayOf(l.xs[q], l.xs[q + st]), floatArrayOf(l.ys[q], l.ys[q + st]))
            if (arc >= 12.0) d = minOf(d, Math.sqrt(s.dist2(x, y)))
            arc += hypot((s.xs[1] - s.xs[0]).toDouble(), (s.ys[1] - s.ys[0]).toDouble()); q += st
        }
        return d
    }

    /** the pixels within 3 px of a line of [b] */
    private fun near(b: RegionBorders, w: Int, h: Int): BooleanArray {
        val m = BooleanArray(w * h)
        for (l in b.lines) for (i in 0 until l.size - 1) {
            val n = maxOf(1, 2 * hypot((l.xs[i + 1] - l.xs[i]).toDouble(), (l.ys[i + 1] - l.ys[i]).toDouble()).toInt())
            for (k in 0..n) { val x = Math.round(l.xs[i] + (l.xs[i + 1] - l.xs[i]) * k / n); val y = Math.round(l.ys[i] + (l.ys[i + 1] - l.ys[i]) * k / n)
                for (yy in maxOf(0, y - 3)..minOf(h - 1, y + 3)) for (xx in maxOf(0, x - 3)..minOf(w - 1, x + 3)) m[yy * w + xx] = true }
        }
        return m
    }

    @Test fun theLinesMeetAndNoBorderIsMissing() {
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight; val ki = KeyViz.keyIndex(kb)
        assertTrue(ki.keys.any { FnKeys.kindOf(it.code) == dev.vibeboard.engine.decode.FunctionKeys.Kind.EMOJI }, "the layout has the emoji key")
        for (mode in listOf(TapMode.FREE, TapMode.BALANCED)) {
            KeyPriors.setMode(mode); FnKeys.on = true
            val r = java.util.Random(9); val apart = ArrayList<String>(); val missing = ArrayList<String>()
            for ((n, pr) in contexts(300).withIndex()) {
                FnKeys.load(learned(r))
                val snap = snapshot(pr); KeyPriors.publishForTest(snap); val hit = HitEngine.keyHitFor(kb)
                val dec = KeyViz.decider(kb, 0, 0, hit, snap, ki)
                val b = KeyViz.tidied(KeyViz.borders(kb, 0, 0, hit, snap, w, h), kb, 0, 0, hit, snap, ki, false)
                for (l in b.lines) for (s in booleanArrayOf(true, false)) {
                    val i = if (s) 0 else l.size - 1; val x = l.xs[i].toDouble(); val y = l.ys[i].toDouble()
                    if (x < 12 || y < 12 || x > w - 13 || y > h - 13) continue
                    val d = miss(b, l, s)
                    if (d > SEEN && !marginAt(dec, x, y)) apart += "#$n ${l.a}|${l.b} at (${x.toInt()},${y.toInt()}) by %.1f px".format(d)
                }
                if (n >= 100) continue        // the pixel map is slow: the first ones (the sharp corner beside the right edge of the view is among them)
                val m = near(b, w, h); val g = IntArray(w * h) { dec.at(it % w, it / w) }; var c = 0; var at = ""
                for (y in 0 until h - 1) for (x in 0 until w - 1) { val p = y * w + x
                    if (!m[p] && ((g[p] != g[p + 1] && g[p + 1] != 0) || (g[p] != g[p + w] && g[p + w] != 0)) && g[p] != 0) { c++; at = "($x,$y)" } }
                if (c > 0) missing += "#$n $c px, at $at"
            }
            assertEquals(emptyList(), apart, "$mode: ends that miss the line they belong to")
            assertEquals(emptyList(), missing, "$mode: borders without a line")
        }
    }

    private companion object { const val SEEN = 1.5 }
}
