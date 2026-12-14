// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.BuildMark
import dev.vibeboard.collect.PriorWatch
import dev.vibeboard.engine.decode.FunctionKeys.Kind
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Two counters of the export tripwire that went quiet for a window of words are still wired: a first press of a word that found the decoder being rebuilt (`prior.ws.why.rebuild`) and a press of
 * the symbols key at a word start whose outcome stayed unknown (`fnkey.symbols.start.unknown`). Both are rare races or rare endings, so a quiet window alone does not say the counting broke;
 * these tests say it did not.
 */
class TripwireCountersAliveTest {
    @Test fun aFirstPressOfAWordThatFoundTheDecoderRebuildingIsCountedWithItsReason() {
        val counts = HashMap<String, Int>()
        val w = PriorWatch { _, name -> counts.merge(name, 1, Int::plus) }
        BuildMark.versionCodeForTest = 121
        val tap = dev.vibeboard.collect.TestKb.tap('a'.code, 0).also {
            it.priorState = KeyPriors.NOT_READY; it.priorWhy = KeyPriors.WHY_REBUILD; it.priorWordStart = true; it.priorCause = KeyPriors.CAUSE_SPACE
        }
        w.onTap(tap, 1)
        assertEquals(1, counts["prior.ws.why.rebuild"], counts.keys.toString())
        assertEquals(1, counts["prior.why.rebuild"])
        assertEquals("rebuild", KeyPriors.whyName(KeyPriors.WHY_REBUILD))
    }

    private val counts = LinkedHashMap<String, Long>()
    private var clock = 1000L
    private val w = FnWatch({ n, by -> counts[n] = (counts[n] ?: 0L) + by }, { clock }, { 300L })
    private val near = setOf('x'.code, ' '.code, ','.code)
    private fun code(c: Int) { clock += 500; w.code(c, false) { 'q'.code } }

    @Test fun aSymbolsPressAtAWordStartThatLeadsNowhereIsCountedUnknown() {
        counts.clear(); w.down(FnWatch.Press(Kind.SYMBOLS, true, 0.25, near, FnWatch.NONE)); code(KeyCode.SYMBOL_ALPHA); w.clear()   // the field ended on the symbols page
        assertEquals(1L, counts["symbols.start.unknown"], counts.keys.toString())
        counts.clear(); w.down(FnWatch.Press(Kind.SYMBOLS, true, 0.25, near, FnWatch.NONE)); code(KeyCode.SYMBOL_ALPHA); code(KeyCode.DELETE)   // a key without a character follows
        assertEquals(1L, counts["symbols.start.unknown"], counts.keys.toString())
        counts.clear(); w.down(FnWatch.Press(Kind.SYMBOLS, true, 0.25, near, FnWatch.NONE)); code(KeyCode.SYMBOL_ALPHA); code('5'.code)   // used for what it is for: not unknown
        assertTrue(counts.keys.none { it.endsWith("unknown") }, counts.keys.toString())
    }
}
