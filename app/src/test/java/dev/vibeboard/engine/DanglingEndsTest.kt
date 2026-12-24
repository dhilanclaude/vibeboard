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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * No line of the key-shape picture ends in mid-air (docs section 222). The picture draws the borders of the decision map that touch a rule key, traced from the function; where a drawn border
 * meets one that is not drawn (Shift against 123, Backspace against Enter) or a very thin piece of a region begins, the trace left an end a few px short of the line it belongs to (a line that
 * "ends in a point"). The lines as drawn ([KeyViz.tidied]) have every end on another line, on a far part of its own line, or beside the margin of the keyboard ("no key"), checked here over many
 * synthetic contexts (sure letters, mixes, word ends; no one's typing) on a 1080 px wide keyboard, in Free (the mode that shows the most) and Balanced, with "Key targets over function keys" on
 * and off. The decision is only asked, never changed. A real thin piece of a region (a needle) stays: its two borders are drawn and meet at its tip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class], qualifiers = "w360dp-h800dp-xxhdpi")
class DanglingEndsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, false) }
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

    /** sure letters at two strengths, then mixes of two to four keys and the end of a word (the space, with a comma or a period possible); deterministic */
    private fun contexts(n: Int): List<KeyPrior> {
        val out = ArrayList<KeyPrior>()
        val rnd = java.util.Random(12345)
        val codes = KeyPrior.CODES.filter { it in 'a'.code..'z'.code || it == 32 || it == ','.code || it == '.'.code }
        for (c in codes) for (p in listOf(0.5, 0.9)) out += prior(mapOf(c to 1.0), p)
        while (out.size < n) {
            if (out.size % 3 == 0) { out += prior(linkedMapOf(32 to 1.0, ','.code to rnd.nextDouble() * 0.5, '.'.code to rnd.nextDouble() * 0.7), 0.5 + 0.48 * rnd.nextDouble()); continue }
            val m = LinkedHashMap<Int, Double>()
            repeat(2 + rnd.nextInt(3)) { m[codes[rnd.nextInt(codes.size)]] = 0.2 + rnd.nextDouble() }
            out += prior(m, 0.4 + 0.58 * rnd.nextDouble())
        }
        return out.take(n)
    }

    private fun marginAt(dec: Decision, w: Int, h: Int, x: Double, y: Double): Boolean {
        for (rad in doubleArrayOf(5.0, 10.0)) for (k in 0 until 8) { val a = Math.PI * k / 4; val xx = (x + rad * Math.cos(a)).toInt(); val yy = (y + rad * Math.sin(a)).toInt(); if (xx !in 0 until w || yy !in 0 until h || dec.at(xx, yy) == 0) return true }
        return false
    }

    /** the ends of the drawn lines that touch nothing (no other line within 3 px, no far part of their own line) and are not at the edge of the view or beside "no key": where, and which line */
    private fun danglingEnds(b: RegionBorders, dec: Decision): List<String> {
        val r = 3.0; val out = ArrayList<String>()
        for ((i, l) in b.lines.withIndex()) {
            if (l.size < 2) continue
            for (atStart in booleanArrayOf(true, false)) {
                val px = (if (atStart) l.xs[0] else l.xs[l.size - 1]).toDouble(); val py = (if (atStart) l.ys[0] else l.ys[l.size - 1]).toDouble()
                if (px < 8 || py < 8 || px > b.w - 9 || py > b.h - 9) continue
                var touches = false
                for ((j, m) in b.lines.withIndex()) { if (j != i && m.size >= 2 && m.dist2(px, py) <= r * r) { touches = true; break } }
                if (!touches) {   // a far part of its own line (a loop, a needle folded back on itself)
                    var arc = 0.0; var q = if (atStart) 0 else l.size - 1; val st = if (atStart) 1 else -1
                    while (q + st in 0 until l.size) { val q2 = q + st; val ax = l.xs[q].toDouble(); val ay = l.ys[q].toDouble(); val dx = l.xs[q2] - ax; val dy = l.ys[q2] - ay
                        if (arc >= 12.0) { val l2 = dx * dx + dy * dy; val t = if (l2 <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0); if (hypot(px - (ax + t * dx), py - (ay + t * dy)) <= r) touches = true }
                        arc += hypot(dx, dy); q = q2 }
                }
                if (!touches && !marginAt(dec, b.w, b.h, px, py)) out += "line ${l.a}|${l.b} at (${px.toInt()},${py.toInt()})"
            }
        }
        return out
    }

    private class Tally(var pictures: Int = 0, var rawPictures: Int = 0, var rawEnds: Int = 0, var drawnPictures: Int = 0, var drawnEnds: Int = 0, var notMade: Int = 0, val examples: ArrayList<String> = ArrayList())

    private fun measure(mode: TapMode, fn: Boolean, n: Int): Tally {
        KeyPriors.setMode(mode); FnKeys.on = fn
        val t = Tally(); val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        for (pr in contexts(n)) {
            val snap = snapshot(pr); KeyPriors.publishForTest(snap)
            val hit = HitEngine.keyHitFor(kb); val ki = KeyViz.keyIndex(kb)
            val dec = KeyViz.decider(kb, 0, 0, hit, snap, ki)
            val raw = KeyViz.borders(kb, 0, 0, hit, snap, w, h)
            val pic = KeyViz.renderFast(kb, 0, 0, hit, snap, true, true, w, h, shapesOnly = true)
            if (pic == null) { t.notMade++; continue }
            t.pictures++
            val drawn = assertNotNull(pic.lines, "a shapes picture has its lines")
            val r = danglingEnds(raw, dec); val d = danglingEnds(drawn, dec)
            if (r.isNotEmpty()) t.rawPictures++; t.rawEnds += r.size
            if (d.isNotEmpty()) { t.drawnPictures++; if (t.examples.size < 5) t.examples += d.first() }; t.drawnEnds += d.size
            assertTrue(drawn.lines.size <= raw.lines.size && drawn.lines.size >= raw.lines.size - 3, "closing the ends drops at most a few stubs: ${raw.lines.size} -> ${drawn.lines.size}")
        }
        println("DANGLING $mode fn=$fn contexts=$n pictures=${t.pictures} notMade=${t.notMade}: lines ending in mid-air in the trace: ${t.rawEnds} ends in ${t.rawPictures} pictures; as drawn: ${t.drawnEnds} ends in ${t.drawnPictures}")
        return t
    }

    @Test fun noLineEndsInMidAirInFreeWithTheFunctionKeysOnAndOff() {
        var rawTotal = 0
        for (fn in listOf(false, true)) {
            val t = measure(TapMode.FREE, fn, 240)
            assertEquals(0, t.notMade, "every picture is made (FREE, fn=$fn)")
            assertEquals(0, t.drawnEnds, "FREE, key targets over function keys $fn: lines ending in mid-air as drawn: ${t.examples}")
            rawTotal += t.rawEnds
        }
        assertTrue(rawTotal > 0, "the trace itself does leave such ends in these contexts (else this test shows nothing): $rawTotal")
    }

    @Test fun theBorderOfShiftAgainst123AndOfBackspaceAgainstEnterIsDrawnToTheEdge() {
        // the comma's and the period's regions lie under the cells of Shift and Backspace along the printed row boundary and show a ledge there; the border it continues (Shift against 123, Backspace
        // against Enter) used to be left out, so the ledge ended at a corner with nothing beyond it. Every border between two different keys is drawn now: here that border, to the edge of the view.
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        fun label(kind: dev.vibeboard.engine.decode.FunctionKeys.Kind) = KeyViz.keyIndex(kb).keys.indexOfFirst { FnKeys.kindOf(it.code) == kind } + 1
        val shift = label(dev.vibeboard.engine.decode.FunctionKeys.Kind.SHIFT); val sym = label(dev.vibeboard.engine.decode.FunctionKeys.Kind.SYMBOLS)
        val back = label(dev.vibeboard.engine.decode.FunctionKeys.Kind.BACKSPACE); val enter = label(dev.vibeboard.engine.decode.FunctionKeys.Kind.ENTER)
        assertTrue(shift > 0 && sym > 0 && back > 0 && enter > 0, "the layout has Shift, 123, Backspace and Enter")
        for (fn in listOf(false, true)) for (mode in listOf(TapMode.FREE, TapMode.BALANCED)) {
            KeyPriors.setMode(mode); FnKeys.on = fn
            for (pr in contexts(40).filterIndexed { i, _ -> i % 4 == 0 }) {
                val snap = snapshot(pr); KeyPriors.publishForTest(snap)
                val pic = assertNotNull(KeyViz.renderFast(kb, 0, 0, HitEngine.keyHitFor(kb), snap, true, true, w, h, shapesOnly = true), "the picture is made")
                val lines = assertNotNull(pic.lines).lines
                fun reachesEdge(a: Int, b: Int, left: Boolean) = lines.any { l -> l.size >= 2 && setOf(l.a, l.b) == setOf(a, b) && (if (left) minOf(l.xs[0], l.xs[l.size - 1]) < 8f else maxOf(l.xs[0], l.xs[l.size - 1]) > w - 9f) }
                assertTrue(reachesEdge(shift, sym, true), "$mode fn=$fn: Shift against 123 is drawn to the left edge")
                assertTrue(reachesEdge(back, enter, false), "$mode fn=$fn: Backspace against Enter is drawn to the right edge")
            }
        }
    }

    @Test fun balancedNeverEndsMoreLinesInMidAirThanTheTraceDoes() {
        for (fn in listOf(false, true)) {
            val t = measure(TapMode.BALANCED, fn, 120)
            assertTrue(t.drawnEnds <= t.rawEnds, "BALANCED fn=$fn: as drawn ${t.drawnEnds} against ${t.rawEnds} in the trace")
        }
    }
}
