// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.FunctionKeys
import dev.vibeboard.engine.decode.KeyOutlines
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyPriorParams
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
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
import kotlin.test.assertTrue

/** "Key targets over function keys" on the real keyboard (synthetic priors): off it changes nothing, on only the function keys' cells, and the picture is the decision. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class FnKeysTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private var t = 500_000L

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @BeforeTest fun reset() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, true) }   // an install made before generation 2 has it off
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged(); ks.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        HitEngine.reset(); HitEngine.enabled = true
        KeyPriors.resetForTest(); KeyViz.resetForTest(); KeyLabels.resetForTest(); FnKeys.resetForTest()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false); remove(FnKeys.PREF) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.setMode(TapMode.BALANCED)
    }

    @AfterTest fun after() {
        KeyPriors.resetForTest(); KeyPriors.setMode(KeyPriors.DEFAULT_MODE); KeyPriors.mode = TapMode.PROTECTED
        KeyViz.resetForTest(); KeyLabels.resetForTest(); HitEngine.reset(); FnKeys.resetForTest(); latinIME.prefs().edit { remove(FnKeys.PREF); remove(Settings.PREF_SHOW_EMOJI_KEY) }
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
    }

    private val kb: Keyboard get() = ks.keyboard!!
    private fun key(code: Int): Key = kb.sortedKeys.first { it.code == code }
    private fun peaked(code: Int): KeyPrior {
        val flat = KeyPrior.flat(KeyPriorParams())
        return KeyPrior(DoubleArray(KeyPrior.CODES.size) { i -> 0.05 * flat.prob(KeyPrior.CODES[i]) + if (KeyPrior.CODES[i] == code) 0.95 else 0.0 }, 0.05, 1)
    }
    private fun snapshot(prior: KeyPrior): KeyPriors.Snapshot {
        val kg = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
        return KeyPriors.Snapshot(KeyPriors.currentState(), VbTouch.geometryFor(kb)!!.profile.signature, prior, TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0), kg)
    }
    private fun map(): Map<Pair<Int, Int>, Key> {
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val out = HashMap<Pair<Int, Int>, Key>()
        for (y in 0 until kb.mOccupiedHeight step 2) for (x in 0 until kb.mOccupiedWidth step 2) { d.vbRefresh(); d.detectHitKey(x, y)?.let { out[x to y] = it } }
        return out
    }
    private fun stock(x: Int, y: Int) = KeyDetector.stockKeyAt(kb, x, y)!!

    @Test fun offByDefaultAndTheKeyIsStable() { assertFalse(FnKeys.DEFAULT); assertEquals("vb_function_key_targets", FnKeys.PREF); assertFalse(FnKeys.on) }

    @Test fun theSettingIsRead() {
        latinIME.prefs().edit { putBoolean(FnKeys.PREF, true) }
        VbCollect.refreshConfig(latinIME)
        assertTrue(FnKeys.on)
        latinIME.prefs().edit { putBoolean(FnKeys.PREF, false) }
        VbCollect.refreshConfig(latinIME)
        assertFalse(FnKeys.on)
    }

    @Test fun theChoiceIsAllByDefaultAndTheKeyIsStable() {
        assertEquals("all", FnKeys.SET_DEFAULT); assertEquals("vb_function_key_targets_set", FnKeys.SET_PREF); assertFalse(FnKeys.narrow)
        assertEquals("all", FnKeys.setFrom(null)); assertEquals("all", FnKeys.setFrom("anything else")); assertEquals("narrow", FnKeys.setFrom("narrow"))
        assertEquals(setOf(FunctionKeys.Kind.SYMBOLS, FunctionKeys.Kind.ENTER, FunctionKeys.Kind.EMOJI), FnKeys.NARROW_KINDS)
        for (k in FunctionKeys.Kind.entries) assertTrue(FnKeys.inSet(k), "all: $k")
        latinIME.prefs().edit { putBoolean(FnKeys.PREF, true); putString(FnKeys.SET_PREF, "narrow") }
        VbCollect.refreshConfig(latinIME)
        assertTrue(FnKeys.on); assertTrue(FnKeys.narrow)
        assertEquals(FunctionKeys.Kind.entries.filter { FnKeys.inSet(it) }.toSet(), FnKeys.NARROW_KINDS)
        latinIME.prefs().edit { remove(FnKeys.SET_PREF) }
        VbCollect.refreshConfig(latinIME)
        assertFalse(FnKeys.narrow)
        latinIME.prefs().edit { remove(FnKeys.SET_PREF) }
    }

    @Test fun theNarrowChoiceLeavesShiftBackspaceAndTheLanguageKeyTheirWholeKeys() {
        val took = HashSet<Int>()
        for (c in "x a.m".map { it.code } + ','.code) {
            KeyPriors.publishForTest(snapshot(peaked(c)))
            FnKeys.on = true; FnKeys.narrow = false; val all = map()
            FnKeys.narrow = true; val narrow = map()
            for ((p, k) in all) {
                val s = stock(p.first, p.second)
                val kind = FnKeys.kindOf(s.code)
                if (kind == null || kind in FnKeys.NARROW_KINDS) assertEquals(k, narrow[p], "the narrow choice changed $p (${s.code})")
                else { assertEquals(s, narrow[p], "a key the narrow choice leaves alone lost area at $p"); if (all[p] !== s) took.add(s.code) }
            }
            FnKeys.on = false; val offNarrow = map(); FnKeys.narrow = false; val off = map()
            assertEquals(off, offNarrow, "with the option off the choice changes nothing")
        }
        assertTrue(took.isNotEmpty(), "with all, some key outside the narrow set must have lost area here, else this test shows nothing")
    }

    @Test fun thePictureFollowsTheNarrowChoice() {
        FnKeys.on = true; FnKeys.narrow = true
        for (c in listOf(32, 'x'.code, 'm'.code)) {
            val s = snapshot(peaked(c)); KeyPriors.publishForTest(s)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            val ov = KeyViz.labels(kb, 0, 0, HitEngine.keyHitFor(kb), s, w, h)
            var differ = 0
            for (y in 0 until h) for (x in 0 until w) { d.vbRefresh(); if (d.detectHitKey(x, y) !== ov.keyAt(x, y)) differ++ }
            assertEquals(0, differ, "narrow: overlay pixels different from the tap decision")
        }
        FnKeys.narrow = false; val a = KeyViz.ruleKey(kb); FnKeys.narrow = true; assertTrue(a != KeyViz.ruleKey(kb), "the cached picture is keyed by the choice")
    }

    @Test fun onlyTheFunctionKeysCellsChangeAndOnlyWithTheOptionOn() {
        assertTrue(kb.sortedKeys.any { it.code == KeyCode.EMOJI }, "the layout has an emoji key")
        val took = HashSet<Int>()
        for (mode in listOf(TapMode.PROTECTED, TapMode.BALANCED, TapMode.FREE)) for (c in "x a.m".map { it.code } + ','.code) {
            KeyPriors.setMode(mode)
            KeyPriors.publishForTest(snapshot(peaked(c)))
            FnKeys.on = false; val off = map()
            FnKeys.on = true; val on = map()
            for ((p, k) in off) {
                val s = stock(p.first, p.second)
                if (FnKeys.kindOf(s.code) == null) assertEquals(k, on[p], "$mode: a cell that is no function key's changed at $p")
                else {
                    assertEquals(s, k, "$mode: off, a function key lost $p")
                    if (on[p] !== s) { took.add(s.code); assertTrue(VbTouch.mapKey(on[p]!!.code).let { Character.isLetter(it) || it == 32 || it == 44 || it == 46 }) }
                }
            }
            for (s in kb.sortedKeys) if (FnKeys.kindOf(s.code) != null) { val m = s.x + s.width / 2 to s.y + s.height / 2; assertEquals(s, on[m.first / 2 * 2 to m.second / 2 * 2], "$mode: the middle of ${s.code}") }
        }
        assertTrue(took.containsAll(listOf(KeyCode.EMOJI, KeyCode.SHIFT, KeyCode.DELETE, KeyCode.SYMBOL_ALPHA)), "function keys that lost area: $took")
    }

    @Test fun withoutAPriorNothingChanges() {
        FnKeys.on = false; val off = map()
        FnKeys.on = true
        assertEquals(off, map())
    }

    @Test fun thePictureIsTheDecision() {
        FnKeys.on = true
        for (c in listOf(32, 'x'.code, 'm'.code)) {
            val s = snapshot(peaked(c)); KeyPriors.publishForTest(s)
            val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
            val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
            val ov = KeyViz.labels(kb, 0, 0, HitEngine.keyHitFor(kb), s, w, h)
            var differ = 0
            for (y in 0 until h) for (x in 0 until w) { d.vbRefresh(); if (d.detectHitKey(x, y) !== ov.keyAt(x, y)) differ++ }
            assertEquals(0, differ, "overlay pixels different from the tap decision")
            assertTrue(KeyViz.borders(kb, 0, 0, HitEngine.keyHitFor(kb), s, w, h).lines.isNotEmpty())
        }
        // with key borders: a function key's pixel goes to the letter it was given to, a key that is no function key's as before
        val movers = { l: Int -> l == 1 }; val gives = { l: Int -> l == 2 }
        assertEquals(1, KeyOutlines.partition(2, 1, movers, gives)); assertEquals(3, KeyOutlines.partition(3, 1, movers, gives)); assertEquals(2, KeyOutlines.partition(2, 3, movers, gives))
    }

    private fun event(action: Int, x: Float, y: Float, time: Long): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.4f })
        return MotionEvent.obtain(time - 20, time, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    }
    private fun touch(x: Int, y: Int, prior: KeyPrior?) {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        if (prior != null) KeyPriors.publishForTest(snapshot(prior))
        val view = ks.mainKeyboardView!!
        t += 2000
        view.onTouchEvent(event(MotionEvent.ACTION_DOWN, x + view.paddingLeft.toFloat(), y + view.paddingTop.toFloat(), t)); t += 30
        view.onTouchEvent(event(MotionEvent.ACTION_UP, x + view.paddingLeft.toFloat(), y + view.paddingTop.toFloat(), t))
        ShadowLooper.runUiThreadTasks()
    }
    private fun counter(name: String) = VbCollect.data()!!.stats.counterTotal(FnKeys.PREFIX + name)

    @Test fun aTapOnTheEdgeOfTheEmojiKeyTypesTheLikelySpaceAndOneInTheMiddleIsEmoji() {
        FnKeys.on = true
        val e = key(KeyCode.EMOJI); val bar = key(32)
        val x = if (bar.x > e.x) e.x + e.width - 1 else e.x + 1
        val y = e.y + e.height / 2
        ShadowInputMethodService.text = "xy"; ShadowInputMethodService.selectionStart = 2; ShadowInputMethodService.selectionEnd = 2
        touch(x, y, peaked(32))
        assertTrue(ShadowInputMethodService.text.startsWith("xy "), "'${ShadowInputMethodService.text}'")
        assertEquals(KeyboardElement.ALPHABET, kb.mId.element.let { if (it.isAlphabet) KeyboardElement.ALPHABET else it })
        assertEquals(1L, counter("all.inside")); assertEquals(1L, counter("emojikey.all.inside"), "the emoji key's own count of first decisions (section 214)")
        // the next key stays: the touch was a slip
        val a = key('a'.code); touch(a.x + a.width / 2, a.y + a.height / 2, peaked('a'.code))
        assertEquals(1L, counter("emojikey.inside.taken_kept"))
    }

    @Test fun aShiftUndoneAtOnceIsCountedAsASlipAndLearnedFrom() {
        FnKeys.on = true
        val s = key(KeyCode.SHIFT); val x = s.x + s.width / 2; val y = s.y + s.height / 2
        touch(x, y, peaked('e'.code)); touch(x, y, peaked('e'.code))
        val z = key('z'.code); touch(z.x + z.width / 2, z.y + z.height / 2, peaked('z'.code))
        assertEquals(1L, counter("shift.inside.slip"), VbCollect.data()!!.stats.counterSums(FnKeys.PREFIX).toString())
        val before = FnKeys.rates.share(dev.vibeboard.engine.decode.FunctionKeys.Kind.SHIFT, false)
        VbCollect.data()!!.stats.count(1, FnKeys.PREFIX + "all.inside", 5000)
        FnKeys.load(VbCollect.data()!!.stats.counterSums(FnKeys.PREFIX))
        assertTrue(FnKeys.rates.share(dev.vibeboard.engine.decode.FunctionKeys.Kind.SHIFT, false) < before)
    }

    @Test fun offNothingIsCounted() {
        val e = key(KeyCode.SHIFT); touch(e.x + e.width / 2, e.y + e.height / 2, peaked('e'.code))
        assertTrue(VbCollect.data()!!.stats.counterSums(FnKeys.PREFIX).isEmpty())
    }

    // ---- the emoji key's top: the key above learns from the slips that go up, and the key follows where it is pressed (docs: "The emoji key can get shorter")

    /** the letter right above the emoji key (its neighbor above in this layout) */
    private fun aboveEmoji(): Key { val e = key(KeyCode.EMOJI); return kb.sortedKeys.first { Character.isLetter(it.code) && it.y + it.height <= e.y && it.y + it.height + kb.mVerticalGap + 2 >= e.y && it.x <= e.x + e.width / 2 && it.x + it.width >= e.x + e.width / 2 } }
    private fun pressEmoji(s: KeyPriors.Snapshot, y: Int, vararg after: Int) {
        val e = key(KeyCode.EMOJI)
        FnKeys.noteDown(s, kb, e.x + e.width / 2, y, e, e)
        FnKeys.onCode(KeyCode.EMOJI, false) { 0 }
        for (c in after) FnKeys.onCode(c, false) { 0 }
    }

    @Test fun aSlipOntoTheEmojiKeyTowardTheKeyAboveIsCountedAsGoingUpAndAMeantPressSaysWhereItLands() {
        FnKeys.on = true
        val s = snapshot(peaked('e'.code)); KeyPriors.publishForTest(s)
        val e = key(KeyCode.EMOJI); val up = aboveEmoji()
        pressEmoji(s, e.y + 3, KeyCode.ALPHA, up.code, 'e'.code)   // the top edge, switched back at once, then the letter above
        assertEquals(1L, counter("emojikey.inside.slip")); assertEquals(1L, counter("emojikey.up"), VbCollect.data()!!.stats.counterSums(FnKeys.PREFIX).toString())
        assertTrue(counter("emojikey.expected_up") > 0)
        pressEmoji(s, e.y + 3, KeyCode.ALPHA, 32, 'e'.code)   // toward the space bar: a slip, not up
        assertEquals(2L, counter("emojikey.inside.slip")); assertEquals(1L, counter("emojikey.up"))
        pressEmoji(s, e.y + e.height * 3 / 4, 0x1F600, 'e'.code)   // used: meant, low on the key
        assertEquals(1L, counter("emojikey.aim_n")); assertTrue(counter("emojikey.aim_down") > 0); assertEquals(0L, counter("emojikey.aim_up"))
    }

    // ---- docs section 213: the emoji key competes as a key in its own cell, around the center its meant presses learned

    /** the map with the function-key counters [c] loaded (nothing else: the detector's own presses, which map() makes, would change every key's share) */
    private fun mapWith(c: Map<String, Long>): Map<Pair<Int, Int>, Key> { FnKeys.load(c.mapKeys { FnKeys.PREFIX + it.key }); return map() }

    @Test fun aLowAimTakesFromTheEmojiKeysTopAndNothingElseChanges() {
        FnKeys.on = true
        val up = aboveEmoji()
        KeyPriors.publishForTest(snapshot(peaked('e'.code)))
        val before = mapWith(mapOf("emojikey.aim_n" to 60L))
        val after = mapWith(mapOf("emojikey.aim_n" to 60L, "emojikey.aim_down" to 60L * 250))
        assertTrue(FnKeys.rates.centre(dev.vibeboard.engine.decode.FunctionKeys.Kind.EMOJI)[1] > 0.15)
        var gained = 0
        for ((q, k) in after) {
            val was = before[q]
            if (was === k) continue
            assertEquals(KeyCode.EMOJI, stock(q.first, q.second).code, "only the emoji key's cell changes, at $q: was ${was?.code} now ${k.code}")
            if (k === up) gained++
        }
        assertTrue(gained > 0, "the key above took part of the emoji key's top")
    }

    @Test fun anAimToOneSideMovesTheEmojiKeysRegionThere() {
        FnKeys.on = true
        KeyPriors.publishForTest(snapshot(peaked('e'.code)))
        val e = key(KeyCode.EMOJI)
        fun leftRight(m: Map<Pair<Int, Int>, Key>): IntArray { val r = IntArray(2)
            for ((q, k) in m) if (k.code == KeyCode.EMOJI && stock(q.first, q.second).code == KeyCode.EMOJI) r[if (q.first < e.x + e.width / 2) 0 else 1]++
            return r }
        val mid = leftRight(mapWith(mapOf("emojikey.aim_n" to 60L)))
        val right = leftRight(mapWith(mapOf("emojikey.aim_n" to 60L, "emojikey.aim_right" to 60L * 250)))
        val left = leftRight(mapWith(mapOf("emojikey.aim_n" to 60L, "emojikey.aim_left" to 60L * 250)))
        assertTrue(right[0] < mid[0] && right[1] >= mid[1], "pressed right of its middle, it keeps its right and gives up its left: ${mid.toList()} -> ${right.toList()}")
        assertTrue(left[1] < mid[1] && left[0] >= mid[0], "pressed left of its middle, the other way: ${mid.toList()} -> ${left.toList()}")
    }

    @Test fun learnedEdgesAndSlipsUpNoLongerMoveTheEmojiKeyAndThePictureIsTheDecision() {
        FnKeys.on = true
        val s = snapshot(peaked('e'.code)); KeyPriors.publishForTest(s)
        val before = mapWith(emptyMap())
        val after = mapWith(mapOf("emojikey.edge.top0.slip" to 6L, "emojikey.edge.top1.slip" to 5L, "emojikey.edge.top1.meant" to 1L, "emojikey.edge.right0.slip" to 4L,
            "emojikey.up" to 40L, "emojikey.expected_up" to 2000L))
        assertTrue(FnKeys.rates.inset(dev.vibeboard.engine.decode.FunctionKeys.Kind.EMOJI) != null, "the insets are still learned (the other function keys use them)")
        for ((q, k) in after) assertTrue(before[q] === k, "the emoji key follows only its share and its center, at $q: was ${before[q]?.code} now ${k.code}")
        // the middle stays the emoji key's
        val e = key(KeyCode.EMOJI); assertEquals(e, after[(e.x + e.width / 2) / 2 * 2 to (e.y + e.height / 2) / 2 * 2])
        // the picture is the decision
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val ov = KeyViz.labels(kb, 0, 0, HitEngine.keyHitFor(kb), s, w, h)
        var differ = 0
        for (y in 0 until h) for (x in 0 until w) { d.vbRefresh(); if (d.detectHitKey(x, y) !== ov.keyAt(x, y)) differ++ }
        assertEquals(0, differ, "overlay pixels different from the tap decision")
    }

    @Test fun aMeantPressSaysWhereItLandsAcross() {
        FnKeys.on = true
        val s = snapshot(peaked('e'.code)); KeyPriors.publishForTest(s)
        val e = key(KeyCode.EMOJI)
        FnKeys.noteDown(s, kb, e.x + e.width * 3 / 4, e.y + e.height / 2, e, e)
        FnKeys.onCode(KeyCode.EMOJI, false) { 0 }
        for (c in intArrayOf(0x1F600, 'e'.code)) FnKeys.onCode(c, false) { 0 }
        assertEquals(1L, counter("emojikey.aim_n")); assertTrue(counter("emojikey.aim_right") > 0); assertEquals(0L, counter("emojikey.aim_left"))
    }

    @Test fun aSlipOntoTheEmojiKeysTopIsCountedInItsBand() {
        FnKeys.on = true
        val s = snapshot(peaked('e'.code)); KeyPriors.publishForTest(s)
        val e = key(KeyCode.EMOJI); val up = aboveEmoji()
        pressEmoji(s, e.y + 2, KeyCode.ALPHA, up.code, 'e'.code)   // the very top, switched back at once, then the letter above
        assertEquals(1L, counter("emojikey.edge.top0.slip"), VbCollect.data()!!.stats.counterSums(FnKeys.PREFIX).toString())
        pressEmoji(s, e.y + e.height / 2, 0x1F600, 'e'.code)   // used, in the middle: no band
        assertTrue(VbCollect.data()!!.stats.counterSums(FnKeys.PREFIX).keys.none { it.contains(".edge.") && it.endsWith(".meant") })
    }

    // ---- docs section 209: the model's chance of an emoji

    private fun startSnapshot(emojiP: Double): KeyPriors.Snapshot {
        val kg = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
        val flat = KeyPrior.flat(KeyPriorParams())
        val start = KeyPrior(DoubleArray(KeyPrior.CODES.size) { flat.prob(KeyPrior.CODES[it]) }, 0.05, 0)   // a word start: no taps yet
        return KeyPriors.Snapshot(KeyPriors.currentState(), VbTouch.geometryFor(kb)!!.profile.signature, start, TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0), kg, emojiP = emojiP)
    }

    @Test fun anEmojiTheModelSeesNoRoomForShrinksTheEmojiKeyAtAWordStartAndThePictureFollows() {
        FnKeys.on = true
        val e = key(KeyCode.EMOJI)
        fun emojiPixels(m: Map<Pair<Int, Int>, Key>) = m.values.count { it.code == KeyCode.EMOJI }
        KeyPriors.publishForTest(startSnapshot(Double.NaN)); val unknown = map()
        KeyPriors.publishForTest(startSnapshot(dev.vibeboard.engine.decode.FunctionKeys.EMOJI_USUAL)); val usual = map()
        val s = startSnapshot(1e-7); KeyPriors.publishForTest(s); val unlikely = map()
        KeyPriors.publishForTest(startSnapshot(1e-2)); val likely = map()
        println("FNKEYS real keyboard: emoji key pixels (step 2) unknown ${emojiPixels(unknown)}, usual ${emojiPixels(usual)}, unlikely ${emojiPixels(unlikely)}, likely ${emojiPixels(likely)}")
        assertEquals(emojiPixels(unknown), emojiPixels(usual), "the usual chance is the share as learned")
        assertTrue(emojiPixels(unlikely) < emojiPixels(usual) * 0.85, "an emoji the model does not expect: the key keeps clearly less")
        assertTrue(emojiPixels(likely) >= emojiPixels(usual))
        // only the emoji key's cell changes, and it only loses
        for ((q, k) in unlikely) {
            val was = usual[q]
            if (was === k) continue
            assertEquals(KeyCode.EMOJI, stock(q.first, q.second).code, "only the emoji key's cell changes, at $q: was ${was?.code} now ${k.code}")
            assertTrue(k.code != KeyCode.EMOJI, "the emoji key only loses area, at $q")
        }
        // the middle stays the emoji key's
        assertEquals(e, unlikely[(e.x + e.width / 2) / 2 * 2 to (e.y + e.height / 2) / 2 * 2])
        // the picture is the decision
        KeyPriors.publishForTest(s)
        val w = kb.mOccupiedWidth; val h = kb.mOccupiedHeight
        val d = KeyDetector().also { it.setKeyboard(kb, 0f, 0f) }
        val ov = KeyViz.labels(kb, 0, 0, HitEngine.keyHitFor(kb), s, w, h)
        var differ = 0
        for (y in 0 until h) for (x in 0 until w) { d.vbRefresh(); if (d.detectHitKey(x, y) !== ov.keyAt(x, y)) differ++ }
        assertEquals(0, differ, "overlay pixels different from the tap decision")
    }

    @Test fun insideAWordTheModelsChanceChangesNothing() {
        FnKeys.on = true
        val kg = ShadowTouch.keyboardGeometry(VbTouch.geometryFor(kb)!!)
        fun snap(p: Double) = KeyPriors.Snapshot(KeyPriors.currentState(), VbTouch.geometryFor(kb)!!.profile.signature, peaked('e'.code), TouchModel.simple(kg, 0.25, tailWeight = 0.04, tailScale = 3.0), kg, emojiP = p)
        KeyPriors.publishForTest(snap(Double.NaN)); val a = map()
        KeyPriors.publishForTest(snap(1e-9)); val b = map()
        assertTrue(a.all { (q, k) -> b[q] === k }, "a prior with taps (inside a word) ignores the model's chance of an emoji")
    }

    @Test fun aPressThatBeginsAWordCountsTheModelsChanceForTheNormalizer() {
        FnKeys.on = true
        val s = startSnapshot(1e-4); KeyPriors.publishForTest(s)
        val e = key(KeyCode.EMOJI)
        pressEmoji(s, e.y + e.height / 2, 0x1F600)
        assertEquals(1L, counter("emoji.model_n"))
        assertEquals(Math.round(Math.pow(1e-4, dev.vibeboard.engine.decode.FunctionKeys.EMOJI_POWER) * dev.vibeboard.engine.decode.FunctionKeys.EMOJI_SCALE), counter("emoji.model_sum"))
        // unknown: not counted
        val u = startSnapshot(Double.NaN); KeyPriors.publishForTest(u)
        pressEmoji(u, e.y + e.height / 2, 0x1F600)
        assertEquals(1L, counter("emoji.model_n"))
        // and the normalizer follows the counts
        val pre = FnKeys.PREFIX
        FnKeys.load(mapOf("${pre}emoji.model_n" to 1000L, "${pre}emoji.model_sum" to 1000L * 100))
        assertEquals(dev.vibeboard.engine.decode.FunctionKeys.emojiNorm(1000, 100_000), FnKeys.rates.emojiNorm, 1e-12)
        assertTrue(FnKeys.rates.emojiNorm < dev.vibeboard.engine.decode.FunctionKeys.emojiNorm(0, 0))
    }
}
