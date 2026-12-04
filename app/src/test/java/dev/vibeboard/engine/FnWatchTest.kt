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
        assertTrue(counts.keys.any { it == FnKeys.SHADOW_PREFIX + "emoji.inside.intended" }, counts.keys.toString())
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
        assertEquals(1L, counts["emoji.inside.intended"])
        counts.clear(); press(Kind.SHIFT); code(KeyCode.SHIFT); clock -= 400; code(KeyCode.SHIFT)   // a double tap: caps lock
        assertEquals(1L, counts["shift.inside.intended"])
    }

    @Test fun whatSaysNothingIsUnknown() {
        assertEquals("unknown", run(Kind.EMOJI, KeyCode.ALPHA, 'p'.code))       // the key after it is nowhere near
        assertEquals("unknown", run(Kind.SHIFT, 'x'.code))                      // inside a word, a capital of the key beside it: perhaps the second try
        assertEquals("unknown", run(Kind.BACKSPACE, 'q'.code, 'p'.code))
        assertEquals("", run(Kind.EMOJI)); w.clear(); assertEquals(1L, counts["emoji.inside.unknown"])
        assertEquals("", run(Kind.EMOJI)); clock += FnWatch.MAX_MS + 1; code(KeyCode.ALPHA); assertEquals(1L, counts["emoji.inside.unknown"])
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
        assertEquals(1L, counts["emoji.inside.intended"]); assertEquals(1L, counts["emoji.inside.slip"])
    }

    @Test fun theRatesFollowTheCounters() {
        val none = FnKeys.Rates.of(emptyMap())
        assertEquals(Kind.EMOJI.inside, none.share(Kind.EMOJI, false), 1e-9); assertEquals(0.0, none.bias(Kind.EMOJI), 1e-9)
        val r = FnKeys.Rates.of(mapOf("fnkey.all.inside" to 10_000L, "fnkey.emoji.inside.intended" to 15L, "fnkey.emoji.inside.taken_back" to 5L,
            "fnkey.emoji.inside.slip" to 12L, "fnkey.emoji.start.taken_kept" to 4L, "fnkey.emoji.expected" to 3000L))
        assertEquals(FunctionKeys.share(Kind.EMOJI, false, 20, 10_000), r.share(Kind.EMOJI, false), 1e-12)
        assertEquals(FunctionKeys.bias(16, 3.0), r.bias(Kind.EMOJI), 1e-12)
        assertTrue(r.share(Kind.BACKSPACE, false) < Kind.BACKSPACE.inside)
    }
}
