// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.FunctionKeys
import dev.vibeboard.engine.decode.FunctionKeys.Kind
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What became of a press in a function key's cell, read from the keys that follow ([FnWatch]), and the numbers made of it ([FnKeys.Rates]). */
class FnWatchTest {
    private val counts = LinkedHashMap<String, Long>()
    private var clock = 1000L
    private val w = FnWatch({ n, by -> counts[n] = (counts[n] ?: 0L) + by }, { clock }, { 300L })
    private val near = setOf('x'.code, ' '.code, ','.code)
    private val own = mapOf(Kind.SHIFT to KeyCode.SHIFT, Kind.SYMBOLS to KeyCode.SYMBOL_ALPHA, Kind.LANGUAGE to KeyCode.LANGUAGE_SWITCH, Kind.EMOJI to KeyCode.EMOJI, Kind.BACKSPACE to KeyCode.DELETE, Kind.ENTER to '\n'.code)

    private fun press(k: Kind, start: Boolean = false, taken: Int = FnWatch.NONE, expected: Double = 0.25) = w.down(FnWatch.Press(k, start, expected, near, taken))
    private fun code(c: Int, repeat: Boolean = false, before: Int = 'q'.code) { clock += 500; w.code(c, repeat) { before } }
    private fun run(k: Kind, vararg after: Int, start: Boolean = false): String {
        counts.clear(); press(k, start); code(own[k]!!); for (c in after) code(c)
        return counts.keys.filter { !it.endsWith(FnKeys.EXPECTED) }.joinToString { it.substringAfterLast('.') }
    }

    @Test fun aPressIsCountedUnderThePrefixOfItsStartWhateverIsCurrentWhenItSettles() {
        counts.clear()
        w.down(FnWatch.Press(Kind.EMOJI, false, 0.25, near, FnWatch.NONE, prefix = FnKeys.SHADOW_PREFIX))   // started while the setting was off
        code(KeyCode.EMOJI)
        code('5'.code)   // settles the emoji press
        w.down(FnWatch.Press(Kind.SYMBOLS, false, 0.25, near, FnWatch.NONE, prefix = FnKeys.PREFIX))   // a press that started with the setting on
        code(KeyCode.SYMBOL_ALPHA)
        code('6'.code)
        assertTrue(counts.keys.any { it == FnKeys.SHADOW_PREFIX + "emojikey.inside.intended" }, counts.keys.toString())
        assertTrue(counts.keys.any { it == FnKeys.PREFIX + "symbols.inside.intended" }, counts.keys.toString())
        assertTrue(counts.keys.none { it.startsWith(FnKeys.PREFIX + "emoji") || it.startsWith(FnKeys.SHADOW_PREFIX + "symbols") }, counts.keys.toString())
    }

    @Test fun undoneAtOnceAndThenTheKeyBesideTheTouchIsASlip() {
        assertEquals("slip", run(Kind.EMOJI, KeyCode.ALPHA, 'x'.code))
        assertEquals("slip", run(Kind.EMOJI, KeyCode.ALPHA, ' '.code))
        assertEquals("slip", run(Kind.SYMBOLS, KeyCode.SYMBOL_ALPHA, 'X'.code))
        assertEquals("slip", run(Kind.LANGUAGE, KeyCode.LANGUAGE_SWITCH, KeyCode.LANGUAGE_SWITCH, 'x'.code))
        assertEquals("slip", run(Kind.SHIFT, KeyCode.SHIFT, 'x'.code))
        assertEquals("slip", run(Kind.BACKSPACE, 'q'.code, 'x'.code))
        assertEquals("slip", run(Kind.ENTER, KeyCode.DELETE, 'x'.code))
        assertEquals(250L, counts["enter.${FnKeys.EXPECTED}"])
    }

    @Test fun usedForWhatItIsIsMeant() {
        assertEquals("intended", run(Kind.EMOJI, 0x1F600))
        assertEquals("intended", run(Kind.SYMBOLS, '5'.code))
        assertEquals("intended", run(Kind.LANGUAGE, 'x'.code))
        assertEquals("intended", run(Kind.SHIFT, 'p'.code))
        assertEquals("intended", run(Kind.SHIFT, 'x'.code, start = true))
        assertEquals("intended", run(Kind.BACKSPACE, KeyCode.DELETE))
        assertEquals("intended", run(Kind.BACKSPACE, 'r'.code))
        assertEquals("intended", run(Kind.ENTER, 'x'.code))
        counts.clear(); press(Kind.EMOJI); code(KeyCode.EMOJI); w.text()
        assertEquals(1L, counts["emojikey.inside.intended"])
        counts.clear(); press(Kind.SHIFT); code(KeyCode.SHIFT); clock -= 400; code(KeyCode.SHIFT)   // a double tap: caps lock
        assertEquals(1L, counts["shift.inside.intended"])
    }

    @Test fun whatSaysNothingIsUnknown() {
        assertEquals("unknown", run(Kind.EMOJI, KeyCode.ALPHA, 'p'.code))       // the key after it is nowhere near
        assertEquals("unknown", run(Kind.SHIFT, 'x'.code))                      // inside a word, a capital of the key beside it: perhaps the second try
        assertEquals("unknown", run(Kind.BACKSPACE, 'q'.code, 'p'.code))
        assertEquals("", run(Kind.EMOJI)); w.clear(); assertEquals(1L, counts["emojikey.inside.unknown"])
        assertEquals("", run(Kind.EMOJI)); clock += FnWatch.MAX_MS + 1; code(KeyCode.ALPHA); assertEquals(1L, counts["emojikey.inside.unknown"])
        assertEquals("", run(Kind.EMOJI)); w.drop(); assertTrue(counts.isEmpty())
        // no expected slip is added for an unknown outcome
        run(Kind.EMOJI, KeyCode.ALPHA, 'p'.code); assertTrue(counts.keys.none { it.endsWith(FnKeys.EXPECTED) })
    }

    @Test fun aTouchThatWentToAnotherKey() {
        fun taken(vararg after: Int): String { counts.clear(); press(Kind.EMOJI, taken = ' '.code); code(' '.code); for (c in after) code(c); return counts.keys.filter { !it.endsWith(FnKeys.EXPECTED) }.joinToString { it.substringAfterLast('.') } }
        assertEquals("taken_kept", taken('a'.code))
        assertEquals("taken_back", taken(KeyCode.DELETE, KeyCode.EMOJI))
        assertEquals("taken_unknown", taken(KeyCode.DELETE, 'a'.code))
        counts.clear(); press(Kind.BACKSPACE, taken = 'm'.code); code('m'.code); code(KeyCode.DELETE); code(KeyCode.DELETE)
        assertEquals(1L, counts["backspace.inside.taken_back"])
    }

    @Test fun aSlideToAnotherKeyIsNoPress() {
        press(Kind.SYMBOLS); code('5'.code); code(KeyCode.SYMBOL_ALPHA); code('x'.code)
        assertTrue(counts.isEmpty())
    }

    @Test fun theBackspaceThatUndoesASlipWasMeant() {
        press(Kind.ENTER); code('\n'.code)
        press(Kind.BACKSPACE); code(KeyCode.DELETE)
        code('x'.code)
        assertEquals(1L, counts["enter.inside.slip"]); assertEquals(1L, counts["backspace.inside.intended"])
        // and a press whose outcome settles the one before is followed itself
        counts.clear(); press(Kind.EMOJI); code(KeyCode.EMOJI); code(0x1F600); press(Kind.EMOJI); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code('x'.code)
        assertEquals(1L, counts["emojikey.inside.intended"]); assertEquals(1L, counts["emojikey.inside.slip"])
    }

    @Test fun theRatesFollowTheCounters() {
        val none = FnKeys.Rates.of(emptyMap())
        assertEquals(Kind.EMOJI.inside, none.share(Kind.EMOJI, false), 1e-9); assertEquals(0.0, none.bias(Kind.EMOJI), 1e-9)
        val r = FnKeys.Rates.of(mapOf("fnkey.all.inside" to 10_000L, "fnkey.emojikey.all.inside" to 4_000L, "fnkey.emojikey.inside.intended" to 15L, "fnkey.emojikey.inside.taken_back" to 5L,
            "fnkey.emojikey.inside.slip" to 12L, "fnkey.emojikey.start.taken_kept" to 4L, "fnkey.emojikey.expected" to 3000L))
        assertEquals(FunctionKeys.share(Kind.EMOJI, false, 20, 4_000), r.share(Kind.EMOJI, false), 1e-12, "the emoji key's share is of its own count of first decisions")
        assertEquals(FunctionKeys.bias(16, 3.0), r.bias(Kind.EMOJI), 1e-12)
        assertTrue(r.share(Kind.BACKSPACE, false) < Kind.BACKSPACE.inside)
    }

    // ---- docs section 216: the emoji key learns only from what was counted since it competes as a key

    @Test fun theEmojiKeysOldCountersAreNotReadButTheModelsNormalizerIs() {
        val p = FnKeys.PREFIX
        val old = mapOf("${p}all.inside" to 10_000L, "${p}all.start" to 3_000L, "${p}emoji.inside.intended" to 300L, "${p}emoji.start.intended" to 200L,
            "${p}emoji.aim_n" to 60L, "${p}emoji.aim_down" to 60L * 300, "${p}emoji.inside.slip" to 40L, "${p}emoji.expected" to 2000L, "${p}emoji.up" to 30L,
            "${p}emoji.edge.top0.slip" to 9L, "${p}emoji.model_n" to 100L, "${p}emoji.model_sum" to 100L * 1_000)
        val r = FnKeys.Rates.of(old); val none = FnKeys.Rates.of(emptyMap())
        for (st in listOf(true, false)) assertEquals(none.share(Kind.EMOJI, st), r.share(Kind.EMOJI, st), 1e-12, "the starting share, not one of the old rule's presses over all presses")
        assertEquals(none.centre(Kind.EMOJI).toList(), r.centre(Kind.EMOJI).toList()); assertEquals(0.0, r.bias(Kind.EMOJI), 1e-12); assertEquals(null, r.inset(Kind.EMOJI))
        assertTrue(r.emojiNorm != none.emojiNorm, "the model's normalizer does not depend on the key's rule and is still read")
        // the other function keys' counters and the shared count are as before
        val b = FnKeys.Rates.of(mapOf("${p}all.inside" to 10_000L, "${p}backspace.inside.intended" to 900L))
        assertEquals(FunctionKeys.share(Kind.BACKSPACE, false, 900, 10_000), b.share(Kind.BACKSPACE, false), 1e-12)
        // what is counted now under the new name is read
        val n = FnKeys.Rates.of(old + mapOf("${p}emojikey.all.inside" to 1_000L, "${p}emojikey.inside.intended" to 30L, "${p}emojikey.aim_n" to 20L, "${p}emojikey.aim_right" to 20L * 200))
        assertEquals(FunctionKeys.share(Kind.EMOJI, false, 30, 1_000), n.share(Kind.EMOJI, false), 1e-12)
        assertTrue(n.centre(Kind.EMOJI)[0] > 0.1)
    }

    // ---- the emoji key's top: slips toward the row above, and where meant presses land

    private fun pressAt(k: Kind, dy: Double, taken: Int = FnWatch.NONE, expectedUp: Double = 0.1) =
        w.down(FnWatch.Press(k, false, 0.25, near, taken, expectedUp = expectedUp, above = setOf('x'.code), dy = dy))

    @Test fun aSlipTowardTheKeyAboveIsCountedAsGoingUp() {
        counts.clear(); pressAt(Kind.EMOJI, -0.4); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code('x'.code)
        assertEquals(1L, counts["emojikey.inside.slip"]); assertEquals(1L, counts["emojikey.${FnKeys.UP}"])
        assertEquals(100L, counts["emojikey.${FnKeys.EXPECTED_UP}"], "the expected slips toward the row above, for every press with a known outcome")
        counts.clear(); pressAt(Kind.EMOJI, -0.4); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code(' '.code)
        assertEquals(1L, counts["emojikey.inside.slip"]); assertEquals(null, counts["emojikey.${FnKeys.UP}"], "a slip toward the space bar does not go up")
        counts.clear(); pressAt(Kind.EMOJI, 0.1, taken = 'x'.code); code('x'.code); code('y'.code)
        assertEquals(1L, counts["emojikey.inside.${FnKeys.TAKEN_KEPT}"]); assertEquals(1L, counts["emojikey.${FnKeys.UP}"], "a touch the key above took and that stayed")
        counts.clear(); pressAt(Kind.EMOJI, -0.4); code(KeyCode.EMOJI); code(KeyCode.ALPHA); clock += 60_000; code('x'.code)
        assertEquals(null, counts["emojikey.${FnKeys.UP}"]); assertEquals(null, counts["emojikey.${FnKeys.EXPECTED_UP}"], "unknown: nothing")
    }

    @Test fun meantPressesSayWhereTheKeyIsAimedAtAndSlipsDoNot() {
        counts.clear(); pressAt(Kind.EMOJI, 0.2); code(KeyCode.EMOJI); code(0x1F600)
        assertEquals(1L, counts["emojikey.${FnKeys.AIM_N}"]); assertEquals(200L, counts["emojikey.${FnKeys.AIM_DOWN}"]); assertEquals(null, counts["emojikey.${FnKeys.AIM_UP}"])
        counts.clear(); pressAt(Kind.EMOJI, -0.1); code(KeyCode.EMOJI); code(0x1F600)
        assertEquals(100L, counts["emojikey.${FnKeys.AIM_UP}"]); assertEquals(null, counts["emojikey.${FnKeys.AIM_DOWN}"])
        counts.clear(); pressAt(Kind.EMOJI, -0.45); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code('x'.code)
        assertEquals(null, counts["emojikey.${FnKeys.AIM_N}"], "a slip is not where the key is aimed at")
        counts.clear(); pressAt(Kind.EMOJI, 0.3, taken = 'x'.code); code('x'.code); code(KeyCode.DELETE); code(KeyCode.EMOJI)
        assertEquals(1L, counts["emojikey.inside.${FnKeys.TAKEN_BACK}"]); assertEquals(1L, counts["emojikey.${FnKeys.AIM_N}"], "a touch taken away and given back was meant for the key")
        counts.clear(); press(Kind.EMOJI); code(KeyCode.EMOJI); code(0x1F600)
        assertEquals(null, counts["emojikey.${FnKeys.AIM_N}"], "no place known: nothing")
    }

    @Test fun theNumbersOfTheKeyAboveAndOfTheAim() {
        val p = FnKeys.PREFIX
        val none = FnKeys.Rates.of(mapOf("${p}emojikey.inside.slip" to 30L, "${p}emojikey.${FnKeys.EXPECTED}" to 10_000L))
        assertEquals(none.bias(Kind.EMOJI), none.biasUp(Kind.EMOJI), "no slip toward the row above yet: the plain correction, as before")
        assertEquals(0.0, none.aim(Kind.EMOJI))
        val r = FnKeys.Rates.of(mapOf("${p}emojikey.inside.slip" to 30L, "${p}emojikey.${FnKeys.EXPECTED}" to 10_000L,
            "${p}emojikey.${FnKeys.UP}" to 20L, "${p}emojikey.${FnKeys.EXPECTED_UP}" to 1_000L,
            "${p}emojikey.${FnKeys.AIM_N}" to 40L, "${p}emojikey.${FnKeys.AIM_DOWN}" to 9_000L, "${p}emojikey.${FnKeys.AIM_UP}" to 1_000L))
        assertEquals(FunctionKeys.bias(20, 1.0), r.biasUp(Kind.EMOJI), 1e-12)
        assertTrue(r.biasUp(Kind.EMOJI) > r.bias(Kind.EMOJI))
        assertEquals(FunctionKeys.aimY(40, 8.0), r.aim(Kind.EMOJI), 1e-12)
        assertEquals(0.0, r.aim(Kind.SHIFT)); assertEquals(r.bias(Kind.SHIFT), r.biasUp(Kind.SHIFT))
    }

    // ---- where on the key the slips and the meant presses land, by band along each edge (docs section 210)

    private val sides = mapOf('x'.code to FunctionKeys.Side.TOP, ' '.code to FunctionKeys.Side.RIGHT, ','.code to FunctionKeys.Side.LEFT)
    private fun pressOn(k: Kind, dx: Double, dy: Double, taken: Int = FnWatch.NONE) = w.down(FnWatch.Press(k, false, 0.25, near, taken, dy = dy, dx = dx, sides = sides))
    private fun edges() = counts.filterKeys { ".${FnKeys.EDGE}." in it }

    @Test fun aSlipIsCountedInTheBandOfTheEdgeItWentToward() {
        counts.clear(); pressOn(Kind.EMOJI, 0.0, -0.45); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code('x'.code)   // 0.05 from the top, toward the key above
        assertEquals(mapOf("emojikey.edge.top0.slip" to 1L), edges())
        counts.clear(); pressOn(Kind.EMOJI, 0.33, -0.1); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code(' '.code)   // 0.17 from the right edge, toward the space bar
        assertEquals(mapOf("emojikey.edge.right1.slip" to 1L), edges())
        counts.clear(); pressOn(Kind.EMOJI, 0.0, -0.1); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code('x'.code)   // 0.4 from the top: past the bands
        assertEquals(emptyMap(), edges())
        counts.clear(); pressOn(Kind.EMOJI, 0.0, -0.25, taken = 'x'.code); code('x'.code); code('y'.code)   // taken by the key above and kept: a slip at 0.25
        assertEquals(mapOf("emojikey.edge.top2.slip" to 1L), edges())
        counts.clear(); pressOn(Kind.EMOJI, 0.0, -0.45); code(KeyCode.EMOJI); code(KeyCode.ALPHA); clock += 60_000; code('x'.code)
        assertEquals(emptyMap(), edges(), "unknown: nothing")
        counts.clear(); press(Kind.EMOJI); code(KeyCode.EMOJI); code(KeyCode.ALPHA); code('x'.code)
        assertEquals(emptyMap(), edges(), "no place known: nothing")
    }

    @Test fun aMeantPressIsCountedInTheBandOfEveryEdgeItIsNear() {
        counts.clear(); pressOn(Kind.EMOJI, 0.42, -0.35); code(KeyCode.EMOJI); code(0x1F600)   // 0.15 from the top, 0.08 from the right
        assertEquals(mapOf("emojikey.edge.top1.meant" to 1L, "emojikey.edge.right0.meant" to 1L), edges())
        counts.clear(); pressOn(Kind.EMOJI, 0.0, 0.0); code(KeyCode.EMOJI); code(0x1F600)   // the middle: no band
        assertEquals(emptyMap(), edges())
        counts.clear(); pressOn(Kind.EMOJI, 0.0, -0.45, taken = 'x'.code); code('x'.code); code(KeyCode.DELETE); code(KeyCode.EMOJI)   // taken away and given back: meant
        assertEquals(mapOf("emojikey.edge.top0.meant" to 1L), edges())
    }

    @Test fun anEdgeMovesInWhereItsSlipsOutnumberItsMeantPresses() {
        val p = FnKeys.PREFIX
        assertEquals(null, FnKeys.Rates.of(emptyMap()).inset(Kind.EMOJI))
        val r = FnKeys.Rates.of(mapOf("${p}emojikey.edge.top0.slip" to 5L, "${p}emojikey.edge.top1.slip" to 4L, "${p}emojikey.edge.top1.meant" to 1L, "${p}emojikey.edge.top2.slip" to 3L, "${p}emojikey.edge.top2.meant" to 9L,
            "${p}emojikey.edge.right0.slip" to 2L, "${p}shift.edge.left0.slip" to 9L))
        val e = r.inset(Kind.EMOJI)!!
        assertEquals(0.2, e[FunctionKeys.Side.TOP.ordinal], 1e-12, "top: bands 0 and 1 go, band 2 has more meant presses")
        assertEquals(0.0, e[FunctionKeys.Side.RIGHT.ordinal], "right: two slips are not enough")
        assertEquals(0.1, r.inset(Kind.SHIFT)!![FunctionKeys.Side.LEFT.ordinal], 1e-12)
        assertEquals(null, r.inset(Kind.BACKSPACE))
    }
}
