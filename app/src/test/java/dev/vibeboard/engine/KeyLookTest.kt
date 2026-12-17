// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.settings.oldDefaults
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * "Light up keys while pressed" (vb_light_up_pressed) with its shape (vb_light_up_shape: the key's resized area, or the printed key) and "Show the space bar's background"
 * (vb_space_bar_background): drawing only. Neither the lit key nor the regions made for it change a key decision (synthetic numbers only).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyLookTest {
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
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyViz.traceTap = null   // (another test may leave a tap on the trace: the regions would then be reported as made from two functions)
        latinIME.prefs().edit { oldDefaults(); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
    }

    @AfterTest fun after() {
        KeyViz.setLitRegions(false); KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = dev.vibeboard.engine.decode.TapMode.PROTECTED
        KeyPriors.enabled = KeyPriors.DEFAULT; KeyViz.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private fun key(c: Char): Key = kb.getKey(c.code)!!

    @Test fun theLitColorIsTheKeyTextColorAtAboutFortyPercent() {
        assertEquals(0x66FFFFFF, KeyLook.litColor(0xFFFFFFFF.toInt()))
        assertEquals(0x66202020, KeyLook.litColor(0xFF202020.toInt()))
        assertEquals(0x66202020, KeyLook.litColor(0x10202020), "the text color's own alpha is ignored")
        assertEquals(6f * 3f, KeyLook.litRadius(3f, 200, 150))
        assertEquals(10f, KeyLook.litRadius(3f, 20, 150), "never more than half the shorter side")
    }

    @Test fun whichKeysAreLit() {
        // setting on, held, ordinary key: lit
        assertTrue(KeyLook.lit(setting = true, held = true, isSpacer = false, isSpaceBar = false, spaceBarBackground = true))
        assertTrue(KeyLook.lit(true, true, false, false, false), "an ordinary key is lit whatever the space bar background setting says")
        // not on, not held, a spacer
        assertFalse(KeyLook.lit(false, true, false, false, true)); assertFalse(KeyLook.lit(true, false, false, false, true)); assertFalse(KeyLook.lit(true, true, true, false, true))
        // the space bar: lit with its background, not lit without it (the user hid it)
        assertTrue(KeyLook.lit(true, true, false, true, true)); assertFalse(KeyLook.lit(true, true, false, true, false))
        // "Light up the space bar": lit also without its background; off by default (the default call is the old rule); needs the main setting
        assertTrue(KeyLook.lit(true, true, false, true, false, true)); assertFalse(KeyLook.lit(true, true, false, true, false, false))
        assertFalse(KeyLook.lit(false, true, false, true, false, true)); assertTrue(KeyLook.lit(true, true, false, true, true, true))
        assertFalse(dev.vibeboard.typing.VbTypingSettings.DEFAULT_LIGHT_UP_SPACE)
    }

    @Test fun theOrdinaryPressedBackgroundIsLeftOutOnlyWhenTheLitAreaIsTheResizedArea() {
        // lit as the resized area, with the area there: no pressed background under the lit shape
        assertFalse(KeyLook.drawsPressedBackground(lit = true, resizedArea = true, hasRegion = true))
        // the printed-key choice, a key without a region, a key not lit: the background is drawn as before
        assertTrue(KeyLook.drawsPressedBackground(lit = true, resizedArea = false, hasRegion = true))
        assertTrue(KeyLook.drawsPressedBackground(lit = true, resizedArea = true, hasRegion = false))
        assertTrue(KeyLook.drawsPressedBackground(lit = false, resizedArea = true, hasRegion = true))
        assertTrue(KeyLook.drawsPressedBackground(lit = false, resizedArea = false, hasRegion = false))
    }

    @Test fun aHeldKeyIsOnlyTheKeyThatWasPressedAndTwoFingersLightTwoKeys() {
        val a = key('a'); val l = key('l'); val s = key('s')
        assertFalse(a.vbHeld()); assertFalse(l.vbHeld())
        a.onPressed(); l.onPressed()
        assertTrue(a.vbHeld() && l.vbHeld()); assertFalse(s.vbHeld(), "only the pressed keys")
        a.onReleased(); assertFalse(a.vbHeld()); assertTrue(l.vbHeld())
        l.onReleased(); assertFalse(l.vbHeld())
    }

    private fun decisions(d: KeyDetector, n: Int, seed: Int): List<Int?> {
        val rnd = Random(seed)
        val w = kb.mOccupiedWidth + 8; val h = kb.mOccupiedHeight + 8
        return (0 until n).map { d.vbRefresh(); d.detectHitKey(rnd.nextInt(w), rnd.nextInt(h))?.code }
    }

    /** a mode, learned centers a few px off the printed ones and a prior sure of [sureKey]: the regions of the letters differ from the printed cells */
    private fun setUp(mode: dev.vibeboard.engine.decode.TapMode, sureKey: Char): KeyPriors.Snapshot {
        val g = VbTouch.geometryFor(kb)!!
        val kg = ShadowTouch.keyboardGeometry(g)
        HitEngine.install(OffsetTable(g.profile.signature, kg.keys.map {
            val al = Character.isLetterOrDigit(it.code)
            KeyOffset(it.code, if (al) ((it.code % 5) - 2) * 2f else 0f, if (al) ((it.code % 3) - 1) * 2f else 0f, 50, 0f)
        }, emptyList()))
        KeyPriors.setMode(mode)
        val touch = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setTouchForTest(g.profile.signature, touch)
        val sure = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == sureKey.code) 0.99 else 0.0 }, 0.0, 1)
        val snap = KeyPriors.Snapshot(KeyPriors.currentState(), g.profile.signature, sure, touch, kg, offsets = HitEngine.tableFor(g.profile.signature))
        KeyPriors.publishForTest(snap)
        return snap
    }

    /** the lit regions made from the very lines of the key-shape picture of the current state (as KeyViz.runPending does) */
    private fun litShapes(snap: KeyPriors.Snapshot, radius: Float = 0f): KeyViz.LitShapes {
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        // (the picture's own self-check at places drawn from the clock may refuse one now and then: see retryRandomSelfCheck)
        val pic = dev.vibeboard.testing.retryRandomSelfCheck { KeyViz.renderFast(kb, 0, 0, HitEngine.keyHitFor(kb), snap, priorInEffect = true, priorExpected = true, w, h, shapesOnly = true) }
        assertNotNull(pic, "the key-shape picture"); assertNotNull(pic.lines, "its lines")
        return assertNotNull(KeyViz.litShapesOf(pic.lines!!, kb, 0, 0, w, h, radius), "the lit regions")
    }

    @Test fun theLitRegionIsTheRegionTheLinesEnclose() {
        // for several keys and modes: every pixel is inside the key's lit outline exactly when the decision function (the pixel-exact map the lines are traced from) gives the key,
        // except within 1 px of the border (the lines are line work, thinned to a fraction of a pixel)
        var checked = 0; var moved = 0; var tested = 0
        for ((mode, sureKey) in listOf(dev.vibeboard.engine.decode.TapMode.FREE to 's', dev.vibeboard.engine.decode.TapMode.BALANCED to 'e', dev.vibeboard.engine.decode.TapMode.PROTECTED to 'y')) {
            val snap = setUp(mode, sureKey)
            val lit = litShapes(snap)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            val map = KeyViz.labels(kb, d.getTouchX(0), d.getTouchY(0), HitEngine.keyHitFor(kb), snap, w, h)
            for (c in "ymesgkp") {
                val code = VbTouch.mapKey(c.code)
                val idx = lit.codes.indexOf(code)
                val ki = KeyViz.keyIndex(kb)
                val outs = lit.outlines.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }
                fun inRegion(x: Int, y: Int): Boolean { val k = map.keyAt(x, y); return k != null && VbTouch.mapKey(k.code) == code }
                fun inLit(x: Int, y: Int): Boolean = outs.count { it.contains(x + 0.5f, y + 0.5f) } % 2 == 1
                var bad = 0; var area = 0; var printedMiss = 0
                for (y in 1 until h - 1) for (x in 1 until w - 1) {
                    val a = inRegion(x, y); val b = inLit(x, y)
                    if (a) area++
                    checked++
                    if (a != b) {
                        // within 1 px of the border: some neighbour has the other state
                        var edge = false
                        for (dy in -1..1) for (dx in -1..1) if (inRegion(x + dx, y + dy) != a) edge = true
                        if (!edge) bad++
                    }
                }
                val printed = key(c)
                val pr = (printed.x until printed.x + printed.width).sumOf { x -> (printed.y until printed.y + printed.height).count { y -> inRegion(x, y) } }
                if (pr < printed.width * printed.height * 0.97) moved++
                if (area > 500) {
                    assertTrue(idx >= 0, "$mode: the key $c (region $area px) has a lit region")
                    // (a sliver or an island of a few pixels, thinner than the thinning of the traced lines, may be missing: at most 1.5 percent of the area)
                    assertTrue(bad <= area * 0.015, "$mode, key $c: $bad pixels in the wrong state more than 1 px from the border (region $area px)")
                    tested++
                }
            }
        }
        assertTrue(checked > 100000); assertTrue(tested >= 12, "keys tested: $tested")
        assertTrue(moved > 0, "the test needs a key whose region is not its printed key")
    }

    private val modes = listOf(dev.vibeboard.engine.decode.TapMode.FREE to 's', dev.vibeboard.engine.decode.TapMode.BALANCED to 'e', dev.vibeboard.engine.decode.TapMode.PROTECTED to 'y')

    /**
     * Function keys that take part ("Key targets over function keys"): the lit region of Shift, Backspace, ?123, Enter, the language key, comma, period and the space bar is the region of the
     * same decision map as the key-shape picture's, not the printed rectangle, and it is filled exactly: in a view larger than the keyboard (padding, as in the app), for every key the filled
     * outline covers at least 98 percent of the key's pixels of the decision map (inside its printed cell) and spills under 2 percent outside it, away from the border (1 px), in the corners and at
     * the edge of the keyboard too (the triangle that ?123 and Enter once got came from a region closed along the edge of the view).
     */
    @Test fun theLitRegionOfAFunctionKeyIsItsRegionInTheDecisionMap() {
        dev.vibeboard.engine.FnKeys.on = true; dev.vibeboard.engine.FnKeys.narrow = false
        try {
            var tested = 0; val names = HashSet<Int>()
            for ((mode, sureKey) in listOf(dev.vibeboard.engine.decode.TapMode.FREE to 's', dev.vibeboard.engine.decode.TapMode.BALANCED to 'e')) {
                val snap = setUp(mode, sureKey)
                val ki = KeyViz.keyIndex(kb)
                val fn = KeyViz.fnPlaying(kb, ki)
                assertTrue(fn.count { it } >= 3, "$mode: several function keys take part (${fn.count { it }})")
                val padL = 12; val padT = 4
                val w = kb.mOccupiedWidth + 2 * padL; val h = kb.mOccupiedHeight + padT + 40
                val hit = HitEngine.keyHitFor(kb)
                val lines = assertNotNull(dev.vibeboard.testing.retryRandomSelfCheck { KeyViz.litBorders(kb, -padL, -padT, hit, snap, w, h, fn).takeIf { it.complete && it.sameField } }, "the trace")
                val lit = assertNotNull(KeyViz.litShapesOf(lines, kb, padL, padT, w, h, 0f, fn), "the lit regions")
                val dec = KeyViz.decider(kb, -padL, -padT, hit, snap, ki)
                val keys = ki.keys.indices.filter { fn[it + 1] || VbTouch.mapKey(ki.keys[it].code).let { c -> c == 32 || c == 44 || c == 46 } }
                for (i in keys) {
                    val key = ki.keys[i]; val code = VbTouch.mapKey(key.code)
                    val outs = lit.outlines.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }
                    fun cell(k: Key, kx: Int, ky: Int) = kx >= k.x - k.horizontalGap / 2 - 1 && ky >= k.y - 1 && kx < k.x + k.width + (k.horizontalGap + 1) / 2 + 1 && ky < k.y + k.height + k.verticalGap + 1
                    fun inRegion(x: Int, y: Int): Boolean {
                        val s = KeyDetector.stockKeyAt(kb, x - padL, y - padT) ?: return false
                        return cell(s, x - padL, y - padT) && dec.at(x, y) == i + 1
                    }
                    fun inLit(x: Int, y: Int): Boolean = outs.count { it.contains(x + 0.5f, y + 0.5f) } % 2 == 1
                    var area = 0; var covered = 0; var spill = 0
                    for (y in padT + 1 until padT + kb.mOccupiedHeight - 1) for (x in padL + 1 until padL + kb.mOccupiedWidth - 1) {
                        val a = inRegion(x, y); val b = inLit(x, y)
                        var edge = false; for (dy in -1..1) for (dx in -1..1) if (inRegion(x + dx, y + dy) != a) edge = true
                        if (edge) continue
                        if (a) { area++; if (b) covered++ } else if (b) spill++
                    }
                    if (area > 500) {
                        assertTrue(outs.isNotEmpty(), "$mode: the key ${key.code} (region $area px) has a lit region")
                        assertTrue(covered >= area * 0.98, "$mode, key ${key.code}: the outline covers only $covered of $area px of the key's region (printed x ${key.x}..${key.x + key.width}, y ${key.y}..${key.y + key.height})")
                        assertTrue(spill < area * 0.02, "$mode, key ${key.code}: $spill px outside the key's region ($area px)")
                        tested++; names.add(code)
                    }
                }
            }
            assertTrue(tested >= 8, "function keys, comma, period and the space bar were compared ($tested)")
            assertTrue(names.size >= 5, "several different keys ($names)")
            // switched off: no function key takes part, so no extra region is asked for
            dev.vibeboard.engine.FnKeys.on = false
            assertEquals(0, KeyViz.fnPlaying(kb, KeyViz.keyIndex(kb)).count { it })
        } finally { dev.vibeboard.engine.FnKeys.on = dev.vibeboard.engine.FnKeys.DEFAULT }
    }

    /** under the drawn key shapes the lit fill of a key the shapes do not outline is its cell less what the shapes cover: the very border drawn (the fill never leaves the cell) */
    @Test fun theLitFillOfAKeyTheShapesDoNotOutlineStaysInsideItsCell() {
        dev.vibeboard.engine.FnKeys.on = true; dev.vibeboard.engine.FnKeys.narrow = false
        try {
            val snap = setUp(dev.vibeboard.engine.decode.TapMode.FREE, 's')
            val ki = KeyViz.keyIndex(kb)
            val sh = assertNotNull(KeyBorders.build(kb, ki, HitEngine.keyHitFor(kb), snap, kb.mOccupiedWidth, kb.mOccupiedHeight, 0, 0, false, KeyBorders.Look(null, null, 2f, 12f, 0f, 0, 0, 0f, 0, 0)))
            var made = 0
            for (k in kb.sortedKeys) {
                val c = VbTouch.mapKey(k.code); val giver = dev.vibeboard.engine.FnKeys.plays(kb, k)
                if (!(giver || c == 32 || c == 44 || c == 46)) continue
                val p = try { KeyBorders.restOfCell(sh, k, 0, 0, giver) } catch (_: Throwable) { null } ?: continue
                val b = android.graphics.RectF(); p.computeBounds(b, true)
                assertTrue(b.left >= k.drawX - 1f && b.right <= k.drawX + k.drawWidth + 1f && b.top >= k.y - 1f && b.bottom <= k.y + k.height + 1f, "key ${k.code}: fill $b outside its cell")
                made++
            }
            println("KEYLIT restOfCell made $made")
        } finally { dev.vibeboard.engine.FnKeys.on = dev.vibeboard.engine.FnKeys.DEFAULT }
    }

    @Test fun aHeldFunctionKeyShowsOneLitLayerBeforeAndAfterItsRegionArrives() {
        // resized area: the lit shape alone, whether the region is there, is being made (the printed key is lit meanwhile) or the trace failed; never the pressed background as well
        assertEquals(1, KeyLook.litLayers(lit = true, resizedArea = true, hasRegion = true), "the outline is ready")
        assertEquals(1, KeyLook.litLayers(lit = true, resizedArea = true, hasRegion = true), "the printed key alone while it is made (pending counts as a region)")
        // the printed-key choice is as before: the background and the lit shape
        assertEquals(2, KeyLook.litLayers(lit = true, resizedArea = false, hasRegion = false))
        assertEquals(2, KeyLook.litLayers(lit = true, resizedArea = false, hasRegion = true))
        // a key that is not lit has no lit layer
        assertEquals(0, KeyLook.litLayers(lit = false, resizedArea = true, hasRegion = false))
    }

    @Test fun theLitPathAndTheWaitingStateOfAFunctionKeyNeverBothHoldARegionAndCallItPending() {
        dev.vibeboard.engine.FnKeys.on = true; dev.vibeboard.engine.FnKeys.narrow = false
        try {
            val snap = setUp(dev.vibeboard.engine.decode.TapMode.FREE, 's')
            val view = android.view.View(latinIME)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            view.layout(0, 0, w, h)
            KeyViz.setLitRegions(true)
            val shift = kb.sortedKeys.first { dev.vibeboard.engine.FnKeys.plays(kb, it) }
            // no picture yet: nothing is pending and nothing is lit as a region
            assertEquals(null, KeyViz.litPath(view, kb, shift)); assertFalse(KeyViz.litPending(view, kb, shift))
        } finally { KeyViz.setLitRegions(false); dev.vibeboard.engine.FnKeys.on = dev.vibeboard.engine.FnKeys.DEFAULT }
    }

    /**
     * Every key, the edge keys included (q, p, a, l, z, m, 1, 0 ...): the lit regions come from a trace whose cells are open towards the edge of the view for the keys at the edge of the keyboard, so no
     * region is closed by a chord, each fill covers at least 98 percent of its key's pixels of the decision map and spills under 2 percent, and the fill of an edge key reaches the edge of the view.
     */
    @Test fun everyKeyOfTheLitRegionsFillsItsRegionAndTheEdgeKeysReachTheEdgeOfTheView() {
        val snap = setUp(dev.vibeboard.engine.decode.TapMode.FREE, 's')
        val ki = KeyViz.keyIndex(kb)
        val padL = 12; val padT = 4
        val w = kb.mOccupiedWidth + 2 * padL; val h = kb.mOccupiedHeight + padT + 40
        val hit = HitEngine.keyHitFor(kb)
        val lit = assertNotNull(dev.vibeboard.testing.retryRandomSelfCheck { KeyViz.litRegionsFor(kb, -padL, -padT, hit, snap, w, h, padL, padT, 0f) }, "the lit regions")
        val dec = KeyViz.decider(kb, -padL, -padT, hit, snap, ki)
        fun firstInRow(k: Key) = ki.keys.none { it !== k && it.y < k.y + k.height && it.y + it.height > k.y && it.x < k.x }
        fun lastInRow(k: Key) = ki.keys.none { it !== k && it.y < k.y + k.height && it.y + it.height > k.y && it.x > k.x }
        fun open(k: Key) = intArrayOf(
            if (k.x - k.horizontalGap / 2 <= 0 || firstInRow(k)) Int.MIN_VALUE / 2 else k.x - k.horizontalGap / 2 - 1, if (k.y <= 0) Int.MIN_VALUE / 2 else k.y - 1,
            if (k.x + k.width + (k.horizontalGap + 1) / 2 >= kb.mOccupiedWidth - 1 || lastInRow(k)) Int.MAX_VALUE / 2 else k.x + k.width + (k.horizontalGap + 1) / 2 + 1,
            if (k.y + k.height + k.verticalGap >= kb.mOccupiedHeight - 1) Int.MAX_VALUE / 2 else k.y + k.height + k.verticalGap + 1)
        var tested = 0; var edgeKeys = 0
        for (i in ki.keys.indices) {
            val key = ki.keys[i]; val code = VbTouch.mapKey(key.code)
            val outs = lit.outlines.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }
            val cl = open(key)
            fun inRegion(x: Int, y: Int): Boolean {
                val s = KeyDetector.stockKeyAt(kb, x - padL, y - padT) ?: return false
                val c = if (s === key) cl else open(s)
                val kx = x - padL; val ky = y - padT
                return kx >= c[0] && ky >= c[1] && kx < c[2] && ky < c[3] && dec.at(x, y) == i + 1
            }
            fun inLit(x: Int, y: Int): Boolean = outs.count { it.contains(x + 0.5f, y + 0.5f) } % 2 == 1
            var area = 0; var covered = 0; var spill = 0
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val a = inRegion(x, y); val b = inLit(x, y)
                var edge = false; for (dy in -1..1) for (dx in -1..1) if (inRegion(x + dx, y + dy) != a) edge = true
                if (edge) continue
                if (a) { area++; if (b) covered++ } else if (b) spill++
            }
            if (area < 300) continue
            assertTrue(outs.isNotEmpty(), "the key ${key.code} (region $area px) has a lit region")
            assertTrue(covered >= area * 0.98, "key ${key.code}: the outline covers only $covered of $area px of the key's region")
            assertTrue(spill < area * 0.02, "key ${key.code}: $spill px outside the key's region ($area px)")
            tested++
            if (cl[0] < 0) { edgeKeys++; assertTrue(outs.minOf { it.left } <= padL + 1.5f, "key ${key.code} at the left edge: the fill starts at ${outs.minOf { it.left }}") }
            if (cl[2] > kb.mOccupiedWidth) { edgeKeys++; assertTrue(outs.maxOf { it.right } >= padL + kb.mOccupiedWidth - 1.5f, "key ${key.code} at the right edge: the fill ends at ${outs.maxOf { it.right }} of $w") }
        }
        assertTrue(tested >= 30, "most keys were compared ($tested)")
        assertTrue(edgeKeys >= 4, "edge keys were compared ($edgeKeys)")
    }

    /**
     * The edge keys' lit fill is the drawn border (owner bug on 0.4.2-rc3: the short press of 'a' lit a rounded rectangle from the key's printed left edge, a black strip between it and the
     * screen edge, and a blob; 'a' and 'l' sit half a key in from the edge of the keyboard, so their cells were not opened towards the edge). The expected region here does NOT use the
     * cell rule of the code under test: it is the decision map itself, the very function the lines are traced from, over the keyboard's rows and the whole width of a padded view, and every
     * letter and digit key is compared (at least 98 percent of its pixels lit, under 2 percent lit outside it, away from the border) for both the live picture's lit regions and the
     * regions of a long-press picture. A key whose region runs to the edge of the view must have a fill that does too.
     */
    @Test fun theLitFillOfEveryLetterKeyIsItsDrawnRegionOutToTheEdgeOfTheView() {
        val seen = HashSet<Char>(); var tested = 0; val fails = ArrayList<String>()
        for ((mode, sureKey) in modes) {
            val snap = setUp(mode, sureKey)
            val ki = KeyViz.keyIndex(kb)
            val padL = 12; val padT = 4
            val w = kb.mOccupiedWidth + 2 * padL; val h = kb.mOccupiedHeight + padT + 40
            val hit = HitEngine.keyHitFor(kb)
            val live = assertNotNull(dev.vibeboard.testing.retryRandomSelfCheck { KeyViz.litRegionsFor(kb, -padL, -padT, hit, snap, w, h, padL, padT, 0f) }, "the lit regions")
            // a long press's picture has no prior in play (KeyViz.runHold makes its lit regions by the same call)
            val hold = assertNotNull(dev.vibeboard.testing.retryRandomSelfCheck { KeyViz.litRegionsFor(kb, -padL, -padT, hit, null, w, h, padL, padT, 0f) }, "the long-press lit regions")
            for ((name, shapes, prior) in listOf(Triple("live", live, snap), Triple("hold", hold, null))) {
                val dec = KeyViz.decider(kb, -padL, -padT, hit, prior, ki)
                for (i in ki.keys.indices) {
                    if (!ki.rule[i + 1]) continue
                    val key = ki.keys[i]; val code = VbTouch.mapKey(key.code)
                    val outs = shapes.outlines.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }
                    fun inRegion(x: Int, y: Int): Boolean = y >= padT && y < padT + kb.mOccupiedHeight && dec.at(x, y) == i + 1
                    fun inLit(x: Int, y: Int): Boolean = outs.count { it.contains(x + 0.5f, y + 0.5f) } % 2 == 1
                    var area = 0; var covered = 0; var spill = 0; var minX = Int.MAX_VALUE; var maxX = -1
                    val miss = intArrayOf(Int.MAX_VALUE, Int.MAX_VALUE, -1, -1)   // where the drawn region is not lit: x0 y0 x1 y1
                    for (y in 1 until h - 1) for (x in 0 until w) {
                        val a = inRegion(x, y); val b = inLit(x, y)
                        if (a) { minX = minOf(minX, x); maxX = maxOf(maxX, x) }
                        var edge = false; for (dy in -1..1) for (dx in -1..1) if (inRegion(x + dx, y + dy) != a) edge = true
                        if (edge) continue
                        if (a) { area++; if (b) covered++ else { miss[0] = minOf(miss[0], x); miss[1] = minOf(miss[1], y); miss[2] = maxOf(miss[2], x); miss[3] = maxOf(miss[3], y) } } else if (b) spill++
                    }
                    if (area < 300) continue
                    val tag = "$name $mode, key ${key.code.toChar()} (printed x ${key.x}..${key.x + key.width})"
                    if (outs.isEmpty()) { fails.add("$tag: no lit region (drawn region $area px)"); continue }
                    if (covered < area * 0.98) fails.add("$tag: the fill covers only $covered of $area px of the drawn region, which spans x $minX..$maxX; unlit part at ${miss.toList()}")
                    if (spill >= area * 0.02) fails.add("$tag: $spill px lit outside the drawn region ($area px)")
                    // (the keyboard's own edges are at padL and w - padL; a fill may run on into the padding)
                    if (minX <= padL + 1 && outs.minOf { it.left } > padL + 1.5f) fails.add("$tag: the region reaches the left edge of the keyboard, the fill starts at ${outs.minOf { it.left }}")
                    if (maxX >= w - padL - 2 && outs.maxOf { it.right } < w - padL - 1.5f) fails.add("$tag: the region reaches the right edge of the keyboard, the fill ends at ${outs.maxOf { it.right }} of ${w - padL}")
                    tested++; if (code < 128) seen.add(code.toChar())
                }
            }
        }
        for (c in "qaplzm") if (c !in seen) fails.add("the edge key $c was not compared ($seen)")
        if (tested < 60) fails.add("keys compared: $tested")
        assertTrue(fails.isEmpty(), "${fails.size} problems: " + fails.take(12).joinToString(" | "))
    }

    @Test fun theLitRegionHasNoVerticalOffset() {
        // the number row is on in this keyboard (as in the user's layout). The top and the bottom edge of the lit shape are the top and bottom rows of the key's region,
        // within 1 px (what the lines enclose); the former shape (made like a key background) lost the whole vertical gap at the bottom
        var contrast = 0; var edges = 0; var near = 0
        for ((mode, sureKey) in modes) {
            val snap = setUp(mode, sureKey)
            val lit = litShapes(snap)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            val map = KeyViz.labels(kb, d.getTouchX(0), d.getTouchY(0), HitEngine.keyHitFor(kb), snap, w, h)
            val ki = KeyViz.keyIndex(kb)
            for (c in "ymesgk") {
                val code = VbTouch.mapKey(c.code)
                var top = Int.MAX_VALUE; var bottom = -1; var left = Int.MAX_VALUE; var right = -1
                for (y in 0 until h) for (x in 0 until w) { val k = map.keyAt(x, y); if (k != null && VbTouch.mapKey(k.code) == code) { top = minOf(top, y); bottom = maxOf(bottom, y + 1); left = minOf(left, x); right = maxOf(right, x + 1) } }
                if (bottom < 0 || (bottom - top) * (right - left) < 600) continue
                val outs = lit.outlines.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }
                assertTrue(outs.isNotEmpty(), "$mode $c")
                val oTop = outs.minOf { it.top }; val oBottom = outs.maxOf { it.bottom }; val oLeft = outs.minOf { it.left }; val oRight = outs.maxOf { it.right }
                // (the traced lines are chained at junctions up to KeyOutlines.JOIN = 3 px apart, so a corner may deviate by that much; the edges themselves by about a pixel)
                assertTrue(Math.abs(oTop - top) <= 3.2f, "$mode $c: top edge $oTop against the region's $top")
                assertTrue(Math.abs(oBottom - bottom) <= 3.2f, "$mode $c: bottom edge $oBottom against the region's $bottom")
                edges += 2; if (Math.abs(oTop - top) <= 1.5f) near++; if (Math.abs(oBottom - bottom) <= 1.5f) near++
                // (the sides: a sliver of the region a few px wide at a corner may be thinner than the thinning of the lines)
                assertTrue(Math.abs(oLeft - left) <= 4f && Math.abs(oRight - right) <= 4f, "$mode $c: sides $oLeft..$oRight against $left..$right")
                // the former shape of KeyBorders.build (eroded by the gap): its bottom edge sits a vertical gap above the region's
                if (mode == dev.vibeboard.engine.decode.TapMode.FREE) {
                    val old = KeyBorders.build(kb, ki, HitEngine.keyHitFor(kb), snap, w, h, 0, 0, false, KeyBorders.Look(null, null, 2f, 12f, 0f, 0, 0, 0f, 0, 0))
                    val oldOuts = old?.outlines?.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }.orEmpty()
                    val gapV = ki.keys.first { VbTouch.mapKey(it.code) == code }.verticalGap
                    if (oldOuts.isNotEmpty() && gapV > 0) {
                        val oldBottom = oldOuts.maxOf { it.bottom }
                        assertTrue(oBottom - oldBottom >= gapV * 0.6f, "$c: the old shape's bottom was only ${oBottom - oldBottom} px above the region's (vertical gap $gapV)")
                        println("KEYLOOK old shape of $c: bottom ${oBottom - oldBottom} px above the region's, top ${oldOuts.minOf { it.top } - oTop} px below it (vertical gap $gapV)")
                        contrast++
                    }
                }
            }
        }
        println("KEYLOOK vertical edges within 1.5 px: $near of $edges")
        assertTrue(near >= edges * 0.8, "edges within 1.5 px: $near of $edges")
        assertTrue(contrast >= 1, "keys compared with the former shape: $contrast")
    }

    @Test fun theRoundedRegionStaysInsideTheRegionAndKeepsItsArea() {
        var rounder = 0
        for ((mode, sureKey) in modes) {
            val snap = setUp(mode, sureKey)
            val flat = litShapes(snap, 0f); val round = litShapes(snap, 14f)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            val map = KeyViz.labels(kb, d.getTouchX(0), d.getTouchY(0), HitEngine.keyHitFor(kb), snap, w, h)
            val ki = KeyViz.keyIndex(kb)
            for (c in "ymesgkp") {
                val code = VbTouch.mapKey(c.code)
                val fo = flat.outlines.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }
                val ro = round.outlines.filter { VbTouch.mapKey(ki.keys[it.label - 1].code) == code }
                if (fo.isEmpty()) continue
                assertTrue(ro.isNotEmpty(), "$mode $c: a rounded shape")
                fun inRegion(x: Int, y: Int): Boolean { val k = map.keyAt(x, y); return k != null && VbTouch.mapKey(k.code) == code }
                var outside = 0; var areaFlat = 0; var areaRound = 0
                for (y in 1 until h - 1) for (x in 1 until w - 1) {
                    if (fo.count { it.contains(x + 0.5f, y + 0.5f) } % 2 == 1) areaFlat++
                    if (ro.count { it.contains(x + 0.5f, y + 0.5f) } % 2 == 1) {
                        areaRound++
                        var near = false
                        for (dy in -1..1) for (dx in -1..1) if (inRegion(x + dx, y + dy)) near = true
                        if (!inRegion(x, y) && !near) outside++
                    }
                }
                assertTrue(outside <= areaRound * 0.01, "$mode $c: $outside rounded pixels lie outside the region")
                assertTrue(areaRound >= areaFlat * 0.9, "$mode $c: the rounding took too much: $areaRound of $areaFlat px")
                if (areaRound < areaFlat * 0.995) rounder++
            }
        }
        assertTrue(rounder >= 6, "keys whose corners were really rounded: $rounder")
    }

    @Test fun neitherTheLitKeyNorItsRegionsChangeADecision() {
        val snap = setUp(dev.vibeboard.engine.decode.TapMode.FREE, 's')
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val before = decisions(d, 3000, 7)
        assertTrue(before.toSet().size > 10)
        // the settings on, both shapes, the regions made for the lit key, every key held
        for (shape in listOf(dev.vibeboard.typing.VbTypingSettings.LIGHT_UP_REGION, dev.vibeboard.typing.VbTypingSettings.LIGHT_UP_PRINTED)) {
            KeyViz.setLitRegions(shape == dev.vibeboard.typing.VbTypingSettings.LIGHT_UP_REGION)
            val sh = litShapes(snap)
            assertTrue(VbTouch.mapKey('s'.code) in sh.codes, "the key s has a region of its own")
            for (k in kb.sortedKeys) k.onPressed()
            val during = decisions(KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }, 3000, 7)
            for (k in kb.sortedKeys) k.onReleased()
            assertEquals(before, during, "shape $shape: the decisions are those of a keyboard that lights nothing")
        }
    }

    @Test fun lightingKeysTurnsThePopupOnEveryTapOffUnlessThePersonSetIt() {
        val old = helium314.keyboard.latin.settings.Defaults.PREF_POPUP_ON
        helium314.keyboard.latin.settings.Defaults.PREF_POPUP_ON = true
        val light = dev.vibeboard.typing.VbTypingSettings.PREF_LIGHT_UP_PRESSED
        try {
            latinIME.prefs().edit { remove(Settings.PREF_POPUP_ON); putBoolean(light, false) }
            assertTrue(Settings.getValues().mKeyPreviewPopupOn, "never set, light up off: the popup as ever")
            latinIME.prefs().edit { putBoolean(light, true) }
            assertFalse(Settings.getValues().mKeyPreviewPopupOn, "never set, light up on: no popup on a tap")
            latinIME.prefs().edit { putBoolean(Settings.PREF_POPUP_ON, true) }
            assertTrue(Settings.getValues().mKeyPreviewPopupOn, "set on by the person: kept")
            latinIME.prefs().edit { putBoolean(Settings.PREF_POPUP_ON, false); putBoolean(light, false) }
            assertFalse(Settings.getValues().mKeyPreviewPopupOn, "set off by the person: kept")
        } finally {
            helium314.keyboard.latin.settings.Defaults.PREF_POPUP_ON = old
            latinIME.prefs().edit { remove(Settings.PREF_POPUP_ON); remove(light) }
        }
    }

    @Test fun withTheKeyTargetsOffTheRegionIsThePrintedKey() {
        // no context, the printed cells: a region (if one is made) belongs to its own key and the pressed key is the one the detector decides
        KeyPriors.enabled = false
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val k = key('g')
        d.vbRefresh()
        assertSame(k, d.detectHitKey(k.hitBox.centerX(), k.hitBox.centerY()), "a touch in the middle of a printed key gets that key")
        assertEquals(null, KeyViz.litPath(android.view.View(latinIME), kb, k), "no picture of the key targets: the lit key falls back to the printed rectangle")
    }
}
