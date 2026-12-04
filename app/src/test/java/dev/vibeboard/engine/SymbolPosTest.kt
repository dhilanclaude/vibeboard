// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.Counter
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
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
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * "Long-press symbols use": taps are decided as ever; a long press takes its symbol from the key the chosen rule gives for the touch-down point: the moving keys (the tap's
 * key; the default), the learned key positions without context (the decision function with the context term zero) or the printed cell. Checked at every pixel of the keyboard
 * with a prior that is sure of one letter, so that the context decision and the static decision differ near the borders. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class SymbolPosTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); SymbolPos.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); putString(KeyPriors.MODE_PREF, "free") }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
    }

    @AfterTest fun after() {
        latinIME.prefs().edit { remove(KeyPriors.MODE_PREF) }
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); SymbolPos.resetForTest(); HitEngine.reset()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private val sig get() = VbTouch.geometryFor(kb)!!.profile.signature
    private val kg get() = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)

    private fun sure(code: Int) = KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == code) 0.99 else 0.0 }, 0.0, 1)

    /** Free, a touch model, learned centers up to 4 px off the printed ones, and a prior sure of 's' published */
    private fun setUp(mode: TapMode = TapMode.FREE) {
        HitEngine.install(OffsetTable(sig, kg.keys.map {
            val al = Character.isLetterOrDigit(it.code)
            KeyOffset(it.code, if (al) ((it.code % 5) - 2) * 2f else 0f, if (al) ((it.code % 3) - 1) * 2f else 0f, 50, 0f)
        }, emptyList()))
        KeyPriors.setMode(mode)
        val touch = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.setTouchForTest(sig, touch)
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure('s'.code), touch, kg, offsets = HitEngine.tableFor(sig)))
    }

    private class Spot(val x: Int, val y: Int, val tap: Key, val learned: Key?, val printed: Key?)

    /** every pixel of the main area: the tap decision (the real touch path), the static decision and the printed cell */
    private fun spots(): List<Spot> {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val hit = HitEngine.keyHitFor(kb); val zero = KeyPriors.zeroFor(kb)
        val out = ArrayList<Spot>()
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) {
            d.vbRefresh()
            val tap = d.detectHitKey(x, y) ?: continue
            out += Spot(x, y, tap, KeyDetector.vbDecideAt(kb, hit, null, zero, x, y, null), KeyDetector.stockKeyAt(kb, x, y))
        }
        return out
    }

    private fun swappable(k: Key?) = SymbolPos.swappable(k)

    @Test fun theLongPressKeyUnderEachChoiceAndTapsUnchanged() {
        setUp()
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val tapsMoving = spots().map { it.tap }
        var contextVsStatic = 0; var staticVsPrinted = 0; var tapVsPrinted = 0
        for (choice in SymbolKeys.entries) {
            SymbolPos.choice = choice
            assertEquals(choice, SymbolPos.effective())
            val s = spots()
            assertEquals(tapsMoving.size, s.size)
            for (i in s.indices) assertSame(tapsMoving[i], s[i].tap, "$choice: the tap decision at (${s[i].x}, ${s[i].y}) must not depend on the choice")
            for (p in s) {
                if (choice == SymbolKeys.MOVING && !swappable(p.tap)) continue
                val pick = assertNotNull(d.vbSymbolPick(p.x, p.y, p.tap))
                val want = redirected(p, when (choice) { SymbolKeys.MOVING -> p.tap; SymbolKeys.LEARNED -> p.learned?.takeIf { usable(it) } ?: p.tap; SymbolKeys.PRINTED -> p.printed?.takeIf { usable(it) } ?: p.tap })
                sameOrGeneral(want, pick, "$choice at (${p.x}, ${p.y}): ${p.tap.code.toChar()} tapped")
                if (choice == SymbolKeys.MOVING) {
                    if (p.learned != null && swappable(p.learned) && p.learned !== p.tap) contextVsStatic++
                    if (p.learned != null && p.printed != null && swappable(p.learned) && swappable(p.printed) && p.learned !== p.printed) staticVsPrinted++
                    if (p.printed != null && swappable(p.printed) && p.printed !== p.tap) tapVsPrinted++
                }
            }
        }
        println("SYMBOLPOS pixels where the context decision and the static decision differ: $contextVsStatic, static vs printed: $staticVsPrinted, tap vs printed: $tapVsPrinted")
        assertTrue(contextVsStatic > 0, "the test needs touch points where the context decision and the static one differ")
        assertTrue(tapVsPrinted > 0)
    }

    @Test fun theContextFreeKeyDoesNotDependOnTheContext() {
        setUp()
        SymbolPos.choice = SymbolKeys.LEARNED
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val a = spots().map { p -> d.vbSymbolPick(p.x, p.y, p.tap)?.applied }
        val touch = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure('e'.code), touch, kg, offsets = HitEngine.tableFor(sig)))
        val b = spots().map { p -> d.vbSymbolPick(p.x, p.y, p.tap)?.applied }
        // the tap key may differ with the new context; the pick for the same tap key and point is the same
        var differ = 0
        val s = spots()
        for (i in s.indices) if (swappable(s[i].tap)) { val k = d.vbSymbolPick(s[i].x, s[i].y, s[i].tap)!!; if (!k.keyRedirect && k.applied !== (s[i].learned?.takeIf { swappable(it) } ?: s[i].tap)) differ++ }
        assertEquals(0, differ)
        assertTrue(b.isNotEmpty())
    }

    @Test fun offAndPrivateFieldsKeepTheTapsKey() {
        setUp()
        SymbolPos.choice = SymbolKeys.PRINTED
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val s = spots().first { swappable(it.tap) }
        assertNotNull(d.vbSymbolPick(s.x, s.y, s.tap))
        KeyPriors.setMode(TapMode.OFF)
        assertEquals(SymbolKeys.MOVING, SymbolPos.effective(), "key targets off: the choice is not in play")
        assertNull(d.vbSymbolPick(s.x, s.y, s.tap))
        assertTrue(SymbolPos.hintsMayFollow())
        KeyPriors.setMode(TapMode.FREE)
        VbCollect.startField(latinIME, EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }, Settings.getValues())
        KeyPriors.setMode(TapMode.FREE)
        assertEquals(SymbolKeys.MOVING, SymbolPos.effective(), "a password field: as before")
        assertNull(d.vbSymbolPick(s.x, s.y, s.tap))
    }

    @Test fun countersPerChoiceAndInShadow() {
        setUp()
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val stats = VbCollect.data()!!.stats
        val s = spots().filter { swappable(it.tap) }
        val diffLearned = s.first { it.learned != null && swappable(it.learned) && it.learned !== it.tap }
        // moving: the total counts, and the shadow of each rule
        SymbolPos.choice = SymbolKeys.MOVING
        SymbolPos.count(assertNotNull(d.vbSymbolPick(diffLearned.x, diffLearned.y, diffLearned.tap)), diffLearned.tap)
        assertEquals(1L, stats.counterTotal(Counter.SYMBOL_LP_TOTAL + "moving"))
        assertEquals(1L, stats.counterTotal(Counter.SYMBOL_LP_SHADOW + "learned"))
        assertEquals(0L, stats.counterTotal(Counter.SYMBOL_LP_DIFFERS + "learned"))
        // learned: the total and the difference
        SymbolPos.choice = SymbolKeys.LEARNED
        SymbolPos.count(assertNotNull(d.vbSymbolPick(diffLearned.x, diffLearned.y, diffLearned.tap)), diffLearned.tap)
        assertEquals(1L, stats.counterTotal(Counter.SYMBOL_LP_TOTAL + "learned"))
        assertEquals(1L, stats.counterTotal(Counter.SYMBOL_LP_DIFFERS + "learned"))
        assertEquals(1L, stats.counterTotal(Counter.SYMBOL_LP_SHADOW + "learned"), "no shadow count while the choice is in effect")
    }

    @Test fun holdFlagFollowsStartAndEndWithoutAView() {
        setUp()
        SymbolPos.choice = SymbolKeys.PRINTED
        assertNull(SymbolPos.hold)
        SymbolPos.holdStart(SymbolKeys.PRINTED); assertEquals(SymbolKeys.PRINTED, SymbolPos.hold)
        SymbolPos.holdEnd(); assertNull(SymbolPos.hold)
        SymbolPos.holdStart(SymbolKeys.MOVING); assertNull(SymbolPos.hold, "moving has no picture of its own")
    }

    /** [SymbolPos.usable]: a key a long press may take its menu from (the keys the targets decide between, the space bar, a key with popups) */
    private fun usable(k: Key?) = k != null && (swappable(k) || k.code == ' '.code || k.popupKeys != null)

    /** the space bar's long press on another key's printed cell is that key's long press (everything else as the rule gave it) */
    /** the key the rule gave, unless the general rule moved the press to a key with a long-press action (then: a key with an action, where the rule's key had none) */
    private fun sameOrGeneral(want: Key?, pick: SymbolPos.Pick, msg: String) {
        if (pick.keyRedirect) { assertTrue(SymbolPos.hasAction(pick.applied) && !(want != null && SymbolPos.hasAction(want)), "$msg: general rule: ${pick.applied.code} for ${want?.code}") }
        else assertSame(want, pick.applied, msg)
    }

    private fun hasAction(k: Key) = SymbolPos.hasAction(k)

    @Test fun theGeneralRuleDigitWithoutPopupGoesToTheNearestLetterAndOtherCasesStay() {
        setUp()
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val all = spots()
        val digits = all.filter { it.tap.code in '0'.code..'9'.code }
        println("GENERALRULE digit taps: ${digits.size}; digit keys without popups: ${digits.map { it.tap }.distinct().count { !hasAction(it) }}")
        for (choice in SymbolKeys.entries) {
            SymbolPos.choice = choice
            for (p in all) {
                val start = p.printed ?: continue
                val k = d.vbSymbolPick(p.x, p.y, p.tap) ?: continue
                if (k.spaceRedirect) continue
                val byRule = when (choice) { SymbolKeys.MOVING -> p.tap; SymbolKeys.LEARNED -> p.learned?.takeIf { usable(it) } ?: p.tap; SymbolKeys.PRINTED -> p.printed?.takeIf { usable(it) } ?: p.tap }
                val moved = hasAction(start) && !hasAction(byRule) && k.keyRedirect
                if (k.keyRedirect) assertTrue((hasAction(start) || hasAction(p.tap)) && !hasAction(byRule) && hasAction(k.applied), "$choice: redirect only from a key with no action, for a press that began on a key with one")
                // a press that began on a key without an action, or whose key has one: unchanged
                if ((!hasAction(start) && !hasAction(p.tap)) || hasAction(byRule)) { assertFalse(k.keyRedirect); assertSame(byRule, k.applied, "$choice at (${p.x}, ${p.y}): unchanged") }
                if (moved) assertTrue(k.applied.code != byRule.code)
            }
        }
        // a digit without a popup, tapped where a letter with popups was printed: the nearest key with an action
        SymbolPos.choice = SymbolKeys.MOVING
        val over = all.filter { it.tap.code in '0'.code..'9'.code && !hasAction(it.tap) && it.printed != null && hasAction(it.printed) }
        println("GENERALRULE spots where a digit without popup took a letter's printed cell: ${over.size}")
        for (p in over) { val k = assertNotNull(d.vbSymbolPick(p.x, p.y, p.tap)); assertTrue(k.keyRedirect && hasAction(k.applied) && k.applied.code !in '0'.code..'9'.code, "at (${p.x}, ${p.y})") }
        // a key with an action that the map gives is respected
        val kept = all.filter { it.tap.popupKeys != null && it.printed != null && it.printed.code != it.tap.code && hasAction(it.printed) }
        assertTrue(kept.isNotEmpty())
        for (p in kept) { val k = assertNotNull(d.vbSymbolPick(p.x, p.y, p.tap)); assertSame(p.tap, k.applied, "a map key with an action is respected"); assertFalse(k.keyRedirect) }
        // a press that began on a digit (printed cell) without an action: unchanged
        val fromDigit = all.filter { it.printed != null && it.printed.code in '0'.code..'9'.code && !hasAction(it.printed) && !hasAction(it.tap) }
        for (p in fromDigit) { val k = d.vbSymbolPick(p.x, p.y, p.tap); if (k != null) { assertFalse(k.keyRedirect); assertSame(p.tap, k.applied) } }
        // the search itself: nearest with an action on the printed map from a point in a digit cell without a popup
        val digitKey = kb.getKey('5'.code)
        if (digitKey != null && !hasAction(digitKey)) {
            val got = SymbolPos.nearestWithAction(digitKey.x + digitKey.width / 2, digitKey.y + digitKey.height / 2, kb.mOccupiedWidth, kb.mOccupiedHeight, kb.mMostCommonKeyHeight) { px, py -> KeyDetector.stockKeyAt(kb, px, py) }
            val g = assertNotNull(got); assertTrue(hasAction(g))
            assertTrue(Math.abs(g.y - digitKey.y) <= 2 * kb.mMostCommonKeyHeight, "the nearest key is next to the digit")
        }
    }

    /** the key of [map] with a menu that is closest to (x, y), by brute force over the pixels (step 2) */
    private fun bruteNearest(x: Int, y: Int, map: (Int, Int) -> Key?): Pair<Key, Double>? {
        var best: Key? = null; var bd = Double.MAX_VALUE
        for (py in 0 until kb.mOccupiedHeight step 2) for (px in 0 until kb.mOccupiedWidth step 2) {
            val k = map(px, py) ?: continue
            if (!hasAction(k)) continue
            val dd = Math.hypot((px - x).toDouble(), (py - y).toDouble())
            if (dd < bd) { bd = dd; best = k }
        }
        return best?.let { it to bd }
    }

    /**
     * The owner's case on rc7, corrected: a press decided as a letter (lit), held where the long-press key map gives a digit without a menu, goes to the CLOSEST key with a menu of THAT map
     * (not simply to the key that was pressed). Moving keeps the tap's key (it has a menu); learned and printed use their own maps.
     */
    @Test fun aPressDecidedAsALetterWhoseSpotTheMapGivesToADigitWithoutAMenuGoesToTheNearestMenuKeyOfThatMap() {
        setUp()
        val digits = ('0'..'9').mapNotNull { kb.getKey(it.code) }.filter { !hasAction(it) }
        assertTrue(digits.isNotEmpty(), "the layout has digits without a menu")
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val hit = HitEngine.keyHitFor(kb); val zero = KeyPriors.zeroFor(kb)
        val maps = mapOf<SymbolKeys, (Int, Int) -> Key?>(
            SymbolKeys.LEARNED to { px, py -> KeyDetector.vbDecideAt(kb, hit, null, zero, px, py, null) },
            SymbolKeys.PRINTED to { px, py -> KeyDetector.stockKeyAt(kb, px, py) })
        var differs = 0
        for (tapChar in listOf('t', 'p', 'q', 'z')) {
            val tap = kb.getKey(tapChar.code)!!
            assertTrue(hasAction(tap), "$tapChar has a menu")
            for ((choice, map) in maps) {
                SymbolPos.choice = choice
                for (digit in digits) {
                    val x = digit.x + digit.width / 2; val y = digit.y + digit.height / 2
                    if (map(x, y)?.let { hasAction(it) } != false) continue   // the map gives a key with a menu here: not the case under test
                    val k = assertNotNull(d.vbSymbolPick(x, y, tap), "$choice: a pick for $tapChar at ${digit.code.toChar()}")
                    val (want, dist) = assertNotNull(bruteNearest(x, y, map))
                    assertTrue(k.keyRedirect && k.decides() && hasAction(k.applied), "$choice: decided by the rule")
                    val got = nearestPoint(map, k.applied, x, y)?.first ?: 1e9
                    assertTrue(k.applied === want || got <= dist + 8, "$choice $tapChar at ${digit.code.toChar()}: got ${k.applied.code.toChar()} (${got}px), nearest ${want.code.toChar()} (${dist}px)")
                    if (k.applied !== tap) differs++
                }
            }
            // moving: the map is the tap decision, a key with a menu: unchanged
            SymbolPos.choice = SymbolKeys.MOVING
            val dg = digits.first(); val mv = assertNotNull(d.vbSymbolPick(dg.x + dg.width / 2, dg.y + dg.height / 2, tap))
            assertSame(tap, mv.applied); assertFalse(mv.keyRedirect)
        }
        assertTrue(differs > 0, "some press whose nearest menu key differs from the tap key")
        // a press decided as a digit without a menu, on that digit's own cell, printed on a digit: unchanged
        SymbolPos.choice = SymbolKeys.LEARNED
        val five = digits.first()
        val own = assertNotNull(d.vbSymbolPick(five.x + five.width / 2, five.y + five.height / 2, five))
        assertSame(five, own.applied); assertFalse(own.keyRedirect)
    }

    /** distance (px) from (x, y) to the closest pixel (step 2) where [map] gives [key] */
    private fun nearestPoint(map: (Int, Int) -> Key?, key: Key, x: Int, y: Int): Pair<Double, Int>? {
        var bd = Double.MAX_VALUE
        for (py in 0 until kb.mOccupiedHeight step 2) for (px in 0 until kb.mOccupiedWidth step 2) if (map(px, py) === key) bd = minOf(bd, Math.hypot((px - x).toDouble(), (py - y).toDouble()))
        return if (bd == Double.MAX_VALUE) null else bd to 0
    }

    @Test fun aPopupThatShowsNothingIsNoAction() {
        assertFalse(SymbolPos.hasShownPopup(null))
        assertFalse(SymbolPos.hasShownPopup(emptyArray()))
        assertTrue(SymbolPos.hasShownPopup(kb.getKey('t'.code)!!.popupKeys))
        assertEquals(kb.getKey('t'.code)!!.popupKeys != null, hasAction(kb.getKey('t'.code)!!))
    }

    private fun redirected(p: Spot, byRule: Key): Key = if (byRule.code == ' '.code && p.printed != null && usable(p.printed) && p.printed.code != ' '.code) p.printed else byRule

    @Test fun aLongPressTheSpaceBarsTargetsTookOnAnotherKeysPrintedCellIsThatKeysLongPress() {
        setUp()
        val touch = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure(' '.code), touch, kg, offsets = HitEngine.tableFor(sig)))
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val all = spots()
        val over = all.filter { it.tap.code == ' '.code && it.printed != null && it.printed.code != ' '.code && usable(it.printed) }
        val inside = all.filter { it.tap.code == ' '.code && it.printed?.code == ' '.code }
        assertTrue(over.size > 10, "the test needs points where the targets gave the space bar another key's cell")
        assertTrue(inside.isNotEmpty(), "and points inside the space bar's own cell")
        for (choice in SymbolKeys.entries) {
            SymbolPos.choice = choice
            for (p in over) {
                val k = assertNotNull(d.vbSymbolPick(p.x, p.y, p.tap))
                // learned keeps the context-free key where that is a key of its own (not the space bar); moving and printed end on the printed key
                val want = if (choice == SymbolKeys.LEARNED) p.learned?.takeIf { usable(it) && it.code != ' '.code } ?: p.printed else p.printed
                sameOrGeneral(want, k, "$choice at (${p.x}, ${p.y})")
                if (choice == SymbolKeys.MOVING) assertTrue(k.spaceRedirect && k.decides())
            }
            for (p in inside) { val k = assertNotNull(d.vbSymbolPick(p.x, p.y, p.tap)); 
                val want = when (choice) { SymbolKeys.MOVING -> p.tap; SymbolKeys.LEARNED -> p.learned?.takeIf { usable(it) } ?: p.tap; SymbolKeys.PRINTED -> p.printed!! }
                sameOrGeneral(want, k, "$choice: inside the space bar's own cell the rule's key as before"); assertFalse(k.spaceRedirect)
            }
        }
        // every other tap key keeps what the choice gave: no redirect, and under moving the pick does not decide
        SymbolPos.choice = SymbolKeys.MOVING
        for (p in all.filter { swappable(it.tap) }) { val k = assertNotNull(d.vbSymbolPick(p.x, p.y, p.tap)); sameOrGeneral(p.tap, k, "moving"); assertFalse(k.spaceRedirect); assertEquals(k.keyRedirect, k.decides()) }
        // learned: a context-free key that is the space bar, on a letter's printed cell, goes to the printed key too
        SymbolPos.choice = SymbolKeys.LEARNED
        for (p in all.filter { swappable(it.tap) && it.learned?.code == ' '.code && usable(it.printed) && it.printed!!.code != ' '.code })
            assertSame(p.printed, d.vbSymbolPick(p.x, p.y, p.tap)!!.applied, "learned gave the space bar")
    }

    /**
     * At a word end the key targets give the space bar a lot of area (a prior sure of a space), so that a tap on the printed m, n, b, v, c, x, z (and others) is a space. A long
     * press there must follow the SAME rule as every other key (the setting "Long-press symbols use"): "printed" opens the printed key's menu, "learned" the context-free key's,
     * "moving" the tap's key (the space bar: nothing, or the picker). It used to leave every press whose tap key was the space bar (or any key that is not a letter, digit, comma,
     * period) with its own key whatever the choice.
     */
    private fun eachChoiceFollowsTheRuleAtAWordEnd(fn: Boolean) {
        setUp()
        if (fn) latinIME.prefs().edit { putBoolean(FnKeys.PREF, true) }
        val touch = TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0, slip = 0.01)
        KeyPriors.publishForTest(KeyPriors.Snapshot(KeyPriors.currentState(), sig, sure(' '.code), touch, kg, offsets = HitEngine.tableFor(sig)))
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val spots = spots()
        val spaceOverLetter = spots.filter { it.tap.code == ' '.code && swappable(it.printed) }
        println("SPACELONG fn=$fn: points where a tap gives space and the printed key is a letter, digit, comma or period: ${spaceOverLetter.size} of ${spots.size}")
        assertTrue(spaceOverLetter.size > 10, "the test needs touch points at a word end where the space bar took a printed key's area")
        for (choice in SymbolKeys.entries) {
            SymbolPos.choice = choice
            for (p in spots) {
                val pick = d.vbSymbolPick(p.x, p.y, p.tap)
                val want = redirected(p, when (choice) { SymbolKeys.MOVING -> p.tap; SymbolKeys.LEARNED -> p.learned?.takeIf { usable(it) } ?: p.tap; SymbolKeys.PRINTED -> p.printed?.takeIf { usable(it) } ?: p.tap })
                if (choice == SymbolKeys.MOVING && !swappable(p.tap)) continue   // moving is the tap's key: no pick needed
                sameOrGeneral(want, assertNotNull(pick, "$choice at (${p.x}, ${p.y}): a pick for tap ${p.tap.code}"), "$choice at (${p.x}, ${p.y}): tap ${p.tap.code}, learned ${p.learned?.code}, printed ${p.printed?.code}")
            }
        }
        SymbolPos.choice = SymbolKeys.PRINTED
        for (p in spaceOverLetter) assertSame(p.printed, d.vbSymbolPick(p.x, p.y, p.tap)!!.applied, "printed: a long press on the printed key opens its menu even where a tap is the space bar")
        SymbolPos.choice = SymbolKeys.MOVING
        for (p in spaceOverLetter) assertSame(p.printed, d.vbSymbolPick(p.x, p.y, p.tap)!!.applied, "moving: the targets gave the space bar the printed key's cell: that key's long press")
        SymbolPos.choice = SymbolKeys.LEARNED
        val learnedDiffers = spaceOverLetter.count { swappable(it.learned) && it.learned !== it.tap }
        assertTrue(learnedDiffers > 0, "learned: the context-free key differs from the space bar at some of these points")
        for (p in spaceOverLetter) if (swappable(p.learned)) assertSame(p.learned, d.vbSymbolPick(p.x, p.y, p.tap)!!.applied, "learned")
    }

    @Test fun aSpaceBarTapAtAWordEndFollowsTheChoiceLikeEveryOtherKey() = eachChoiceFollowsTheRuleAtAWordEnd(false)

    @Test fun withKeyTargetsOverFunctionKeysTheSameRuleHolds() = eachChoiceFollowsTheRuleAtAWordEnd(true)
}
