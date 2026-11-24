// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The key-target view draws exactly what a tap gets: its map, at random points and for random priors, personal regions and a moved space edge, is the
 * real key detector's decision for a new touch there (synthetic numbers only).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyVizTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init {
        ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
    }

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
    private fun key(c: Char): Key = kb.getKey(c.code)!!
    private fun geometry() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    /** a prior with weight on a few random letters (and sometimes the space bar), the rest flat */
    private fun randomPrior(rnd: Random): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        val n = 1 + rnd.nextInt(4)
        val w = DoubleArray(KeyPrior.CODES.size)
        repeat(n) { val i = rnd.nextInt(KeyPrior.CODES.size); w[i] += rnd.nextDouble() }
        if (rnd.nextInt(3) == 0) { val i = KeyPrior.CODES.indexOf(32); if (i >= 0) w[i] += rnd.nextDouble() }
        val s = w.sum(); val p = 0.6 + 0.39 * rnd.nextDouble()
        val probs = DoubleArray(KeyPrior.CODES.size) { i -> (1 - p) * flat.prob(KeyPrior.CODES[i]) + p * w[i] / s }
        return KeyPrior(probs, 1 - p, 1)
    }

    private fun weighted(code: Int, p: Double): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        val probs = DoubleArray(KeyPrior.CODES.size) { i -> (1 - p) * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) p else 0.0 }
        return KeyPrior(probs, 1 - p, 1)
    }

    private fun snapshot(prior: KeyPrior, state: Long = KeyPriors.currentState()): KeyPriors.Snapshot {
        val kg = geometry()
        return KeyPriors.Snapshot(state, VbTouch.geometryFor(kb)!!.profile.signature, prior, TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0), kg)
    }

    /** personal regions: every letter moved by a random offset, the bottom-row letters with the space bar's edge moved up into them */
    private fun randomTable(rnd: Random): OffsetTable {
        val g = VbTouch.geometryFor(kb)!!
        val bottom = "zxcvbnm".map { it.code }.toSet()
        return OffsetTable(g.profile.signature, g.keyTable().map { k ->
            val letter = Character.isLetter(k.code)
            KeyOffset(k.code, if (letter) (rnd.nextFloat() - 0.5f) * 30f else 0f, if (letter) (rnd.nextFloat() - 0.5f) * 20f else 0f, 50,
                spaceEdge = if (k.code in bottom) 4f + rnd.nextFloat() * 20f else 0f)
        }, emptyList())
    }

    @Test fun theMapIsTheTapDecision() {
        val rnd = Random(20261123)
        var priorMoved = 0; var staticMoved = 0; var spaceGained = 0; var corePoints = 0; var checked = 0
        for (context in 0 until 12) {
            HitEngine.reset()
            if (context % 4 != 3) HitEngine.install(randomTable(rnd))      // every fourth context: no personal regions (stock cells + prior)
            KeyPriors.enabled = context % 6 != 5                            // and two with the key targets off: the static decision
            val cx = rnd.nextInt(-6, 7); val cy = rnd.nextInt(-6, 12)
            val d = KeyDetector().also { it.setKeyboard(kb, cx.toFloat(), cy.toFloat()) }
            val hit = HitEngine.keyHitFor(kb)
            val snap = snapshot(randomPrior(rnd))
            KeyPriors.publishForTest(snap)
            val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
            val inEffect = KeyPriors.wanted()
            val map = KeyViz.labels(kb, d.getTouchX(0), d.getTouchY(0), hit, if (inEffect) snap else null, w, h)
            val stock = KeyViz.labels(kb, d.getTouchX(0), d.getTouchY(0), null, null, w, h, stockOnly = true)
            for (i in 0 until 4000) {
                val x = rnd.nextInt(w); val y = rnd.nextInt(h)
                d.vbRefresh()                                               // a new touch: takes the snapshot if it is in play
                val tap = d.detectHitKey(x, y)
                assertSame(tap, map.keyAt(x, y), "context $context at ($x,$y): drawn ${map.keyAt(x, y)?.code} tap ${tap?.code}")
                assertSame(d.detectStockHitKey(x, y), stock.keyAt(x, y), "printed cell at ($x,$y)")
                checked++
                val st = d.detectStockHitKey(x, y) ?: continue
                val static = if (hit == null) st else hit.detect(d.getTouchX(x), d.getTouchY(y), st)
                if (tap !== static) priorMoved++
                if (static !== st) staticMoved++
                if (tap?.code == 32 && st.code != 32) spaceGained++
                // the core of a printed letter cell never moves with the prior
                if (Character.isLetter(st.code) && Math.abs(d.getTouchX(x) - st.hitBox.exactCenterX()) <= 0.2 * st.width
                    && Math.abs(d.getTouchY(y) - st.hitBox.exactCenterY()) <= 0.2 * st.height) { corePoints++; assertSame(if (KeyPriors.wanted()) st else static, tap, "core at ($x,$y)") }   // the decision function keeps the printed key in its core (the static regions play no part)
            }
        }
        assertEquals(12 * 4000, checked)
        assertTrue(priorMoved > 50, "the prior moved $priorMoved of $checked points")
        assertTrue(staticMoved > 50, "the regions moved $staticMoved points")
        assertTrue(spaceGained > 0, "the space edge took $spaceGained points")
        assertTrue(corePoints > 500, "core points $corePoints")
    }

    @Test fun everyPixelOfSixMapsIsTheTapDecision() {
        val rnd = Random(7)
        var pixels = 0; var differ = 0; var moved = 0
        for (context in 0 until 6) {
            HitEngine.reset(); HitEngine.install(randomTable(rnd))
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            KeyPriors.publishForTest(snapshot(if (context == 0) weighted('e'.code, 0.97) else randomPrior(rnd)))
            val hit = HitEngine.keyHitFor(kb)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val map = KeyViz.labels(kb, 0, 0, hit, KeyPriors.latest(), w, h)
            val static = KeyViz.labels(kb, 0, 0, hit, null, w, h)
            for (y in 0 until h) for (x in 0 until w) {
                d.vbRefresh(); pixels++
                if (d.detectHitKey(x, y) !== map.keyAt(x, y)) differ++
                if (map.keyAt(x, y) !== static.keyAt(x, y)) moved++
            }
        }
        assertEquals(0, differ, "pixels drawn differently from the tap decision, of $pixels")
        assertTrue(moved > 100, "the prior moved $moved pixels")
    }

    @Test fun withTheTargetsOffTheMapIsStaticAndTheDashedOneIsTheContextRule() {
        HitEngine.install(randomTable(Random(11)))
        KeyPriors.enabled = false; KeyViz.setEnabled(true)
        val snap = snapshot(weighted('e'.code, 0.97)); KeyPriors.publishForTest(snap)
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val hit = HitEngine.keyHitFor(kb)
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        val pic = KeyViz.render(kb, 0, 0, hit, snap, priorInEffect = false, priorExpected = true, w, h)
        val dashed = KeyViz.labels(kb, 0, 0, hit, snap, w, h)
        val rnd = Random(3)
        var differ = 0
        for (i in 0 until 3000) {
            val x = rnd.nextInt(w); val y = rnd.nextInt(h)
            d.vbRefresh(); val tap = d.detectHitKey(x, y)
            assertSame(tap, pic.effective.keyAt(x, y), "in effect at ($x,$y)")
            KeyPriors.enabled = true; d.vbRefresh()
            assertSame(d.detectHitKey(x, y), dashed.keyAt(x, y), "dashed (switch on) at ($x,$y)")
            if (dashed.keyAt(x, y) !== tap) differ++
            KeyPriors.enabled = false
        }
        assertTrue(differ > 0, "the context rule would move some points")
        assertTrue(pic.summary.altReach > 0, "dashed reach ${pic.summary.altReach}")
        assertEquals(pic.bitmap.width, w)
    }

    @Test fun thePreviewIsComputedButNoTouchUsesIt() {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val r = key('r'); val x = r.hitBox.left + 2; val y = r.hitBox.centerY()
        var computed = 0
        KeyPriors.runner = { it.run() }
        KeyPriors.compute = { q -> computed++; snapshot(weighted('e'.code, 0.97), q.stateId) }
        KeyPriors.enabled = false
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        assertEquals(0, computed, "switch and view off: nothing is computed")
        KeyViz.setEnabled(true)
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        assertEquals(1, computed, "view on: the prior is computed for the picture")
        d.vbRefresh()
        assertSame(r, d.detectHitKey(x, y), "but a tap with the switch off never uses it")
        // incognito: a private field, the machinery runs (nothing is kept): the prior is computed as anywhere else
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        VbCollect.refreshConfig(latinIME)
        KeyViz.setEnabled(true)                                         // (refreshConfig read the absent preference)
        assertTrue(KeyPriors.computeWanted())
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        assertEquals(2, computed, "incognito: computed")
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        // a password field: the machinery is off, no prior at all
        VbCollect.startField(latinIME, android.view.inputmethod.EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }, Settings.getValues())
        KeyViz.setEnabled(true)
        assertTrue(!KeyPriors.computeWanted())
        KeyPriors.stateChanged("", arrayOf("we", "have"))
        assertEquals(2, computed, "password field: nothing computed")
        VbCollect.startField(latinIME, android.view.inputmethod.EditorInfo(), Settings.getValues())
        KeyViz.setEnabled(false)
        assertTrue(!KeyPriors.preview)
    }

    @Test fun theSpaceBarCoreAndFunctionKeysInTheRealDetectorAndTheMap() {
        // a space is unlikely (a second space, a word start): the prior is on the letters above the bar's ends
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val snap = snapshot(weighted('x'.code, 0.999))
        KeyPriors.publishForTest(snap)
        val bar = snap.geometry.byCode[32]!!
        val top = bar.cy - bar.h / 2
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        val map = KeyViz.labels(kb, 0, 0, null, snap, w, h)
        var deep = 0; var others = 0
        for (y in 0 until h) for (x in 0 until w) {
            val stock = d.detectStockHitKey(x, y) ?: continue
            d.vbRefresh(); val tap = d.detectHitKey(x, y)
            assertSame(tap, map.keyAt(x, y), "map at ($x,$y)")
            if (stock.code == 32 && y >= top + 0.25 * bar.h) { deep++; assertSame(stock, tap, "deep in the space bar at ($x,$y)") }
            val c = VbTouch.mapKey(stock.code)
            if (!(c in 'a'.code..'z'.code || c in '0'.code..'9'.code || c == 32 || c == 44 || c == 46)) { others++; assertSame(stock, tap, "function key ${stock.code} at ($x,$y)") }   // comma and period are candidates of the decision function
        }
        assertTrue(deep > 500, "deep space taps $deep"); assertTrue(others > 500, "function key taps $others")
    }

    @Test fun aNewRegionsTableRedrawsTheOverlay() {
        // the personal regions are rebuilt off the main thread (HitEngine): the view must not wait for the next key to show them
        KeyViz.setEnabled(true)
        val before = KeyViz.changes.get()
        HitEngine.install(randomTable(Random(3)))
        assertTrue(KeyViz.changes.get() > before, "a redraw was asked for")
        KeyViz.setEnabled(false)
        val off = KeyViz.changes.get()
        HitEngine.install(randomTable(Random(4)))
        assertEquals(off, KeyViz.changes.get(), "with the view off nothing is asked")
    }

    @Test fun aRedrawOfTheSameKeysKeepsThePictureAndTheSameRegionsAreNotRecomputed() {
        // Shift or a reload gives another keyboard object with the same keys: the fingerprint (what the regions depend on) is the same
        val a = kb
        val fa = KeyViz.fingerprint(a)
        ks.reloadMainKeyboard()
        val b = kb
        assertEquals(fa, KeyViz.fingerprint(b))
        assertEquals(fa, KeyViz.fingerprint(a), "cached per keyboard")
        // a layout with other keys differs
        val other = a.sortedKeys.first { it.code == 'q'.code }
        assertTrue(fa.contains("|${'q'.code}:${other.hitBox.left},"), "keys are in the fingerprint")
    }

    @Test fun inAPrivateFieldTheLineSaysNothingIsKept() {
        val hit = HitEngine.keyHitFor(kb)
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        val snap = snapshot(weighted('e'.code, 0.97))
        val priv = KeyViz.render(kb, 0, 0, hit, snap, priorInEffect = true, priorExpected = true, w, h, privateField = true)
        assertTrue(priv.text.startsWith("Key-target overlay: Private field: nothing kept; Key targets PROTECTED"), priv.text)
        val off = KeyViz.render(kb, 0, 0, hit, null, priorInEffect = false, priorExpected = false, w, h, privateField = false)
        assertTrue(off.text.startsWith("Key-target overlay: No prior in this field: ") && ("printed keys" in off.text || "personal hit regions" in off.text), off.text)
        assertTrue("bold = in effect now" in off.text, off.text)
    }
}
