// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.CharModel
import dev.vibeboard.engine.decode.DecoderParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.LiveParams
import dev.vibeboard.engine.decode.MoveModel
import dev.vibeboard.engine.decode.SpellingChannel
import dev.vibeboard.engine.decode.SpellingModel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The live operating point lives in one place (engine LiveParams) and the app's decoder builds its options from it: every field of the options must be exactly
 * what the app used before the move (the values are written out here, not read from the constants). A change of a value is a change of the keyboard's decisions
 * and has to be made on purpose, with the rule version.
 */
class LiveDecoderParamsTest {
    @AfterTest fun reset() { LiveDecoder.spellingChannel = LiveDecoder.DEFAULT_SPELLING_CHANNEL; LiveDecoder.bkspLetter = LiveDecoder.DEFAULT_BKSP_LETTER }

    /** the options the app's decoder was built with before LiveParams, value by value */
    private fun before(ngram: Boolean, moves: MoveModel, channel: SpellingChannel?, bkspLive: Boolean) =
        DecoderParams(alpha = 1.6, margin = if (ngram) 3.5 else 3.0, apostropheMargin = 2.0, beam = 32, moves = moves, spelling = SpellingModel.default(0.03), channel = channel,
            shortUnknownBonus = 2.5, shortUnknownMaxLen = 3, unknownMargin = if (ngram) 2.0 else null,
            shortMargins = doubleArrayOf(0.0, 2.5, 1.0), chatLetterBonus = 4.0, pOmitHyphen = 0.2, pStraySpace = 0.001, pBkspLetter = 0.9, bkspLive = bkspLive,
            joinMargin = 4.0, pDoubleSpace = 0.0005, endMargin = 4.0,   // join margin 4 since rule version 31 (was 5)
            realWordMinLp = -12.0)   // rule version 42: a typed lexicon word of at least this unigram log probability is read without the spelling models (spellingOnRealWords stays false)

    private fun same(a: Any?, b: Any?, path: String, out: MutableList<String>) {
        if (a === b) { out += path; return }
        if (a == null || b == null) { assertTrue(false, "$path: $a against $b"); return }
        if (a.javaClass.isArray) { assertTrue(java.util.Objects.deepEquals(a, b), "$path differs"); out += path; return }
        if (a.javaClass.name.startsWith("java.") || a.javaClass.name.startsWith("kotlin.") || a is Enum<*>) { assertEquals(a, b, path); out += path; return }
        assertEquals(a.javaClass, b.javaClass, path)
        var c: Class<*>? = a.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                f.isAccessible = true
                same(f.get(a), f.get(b), "$path.${f.name}", out)
            }
            c = c.superclass
        }
    }

    private fun assertSameOptions(expected: DecoderParams, actual: DecoderParams, what: String) {
        val seen = ArrayList<String>()
        same(expected, actual, what, seen)
        assertTrue(seen.count { it.count { ch -> ch == '.' } == 1 } >= 30, "all fields of DecoderParams were compared: ${seen.size}")
    }

    @Test fun theSharedOperatingPointIsTheOneTheAppUsedBefore() {
        val moves = MoveModel()
        for (ngram in listOf(true, false)) for (channel in listOf(SpellingChannel.DEFAULT, null)) for (bksp in listOf(true, false))
            assertSameOptions(before(ngram, moves, channel, bksp), LiveParams.decoderParams(ngram, moves, channel, bksp), "ngram=$ngram channel=${channel != null} bksp=$bksp")
    }

    @Test fun theAppsDecoderIsBuiltFromIt() {
        val geo = KeyboardGeometry.standard()
        val lex = Lexicon.of("the" to 100000L, "cat" to 8000L)
        val touch = ShadowTouch.default(geo, 0L)
        for (channelOn in listOf(true, false)) for (bksp in listOf(true, false)) {
            LiveDecoder.spellingChannel = channelOn; LiveDecoder.bkspLetter = bksp
            val d = LiveDecoder.newDecoder(lex, CharModel(lex.words), touch, null)
            assertSameOptions(before(false, touch.moves, if (channelOn) SpellingChannel.DEFAULT else null, bksp), d.params, "channel=$channelOn bksp=$bksp")
        }
    }

    @Test fun theConstantsOfTheAppAreTheSameNumbers() {
        assertEquals(1.6, LiveDecoder.ALPHA); assertEquals(3.0, LiveDecoder.MARGIN); assertEquals(3.5, LiveDecoder.MARGIN_NGRAM)
        assertEquals(2.0, LiveDecoder.APOSTROPHE_MARGIN); assertEquals(2.0, LiveDecoder.UNKNOWN_MARGIN_NGRAM); assertEquals(32, LiveDecoder.BEAM)
        assertEquals(0.03, LiveDecoder.SPELLING_RATE); assertEquals(2.5, LiveDecoder.SHORT_UNKNOWN_BONUS); assertEquals(3, LiveDecoder.SHORT_UNKNOWN_MAX_LEN)
        assertEquals(listOf(0.0, 2.5, 1.0), LiveDecoder.SHORT_MARGINS.toList()); assertEquals(4.0, LiveDecoder.CHAT_LETTER_BONUS)
        assertEquals(0.2, LiveDecoder.P_OMIT_HYPHEN); assertEquals(0.001, LiveDecoder.P_STRAY_SPACE); assertEquals(4.0, LiveDecoder.JOIN_MARGIN)
        assertEquals(0.0005, LiveDecoder.P_DOUBLE_SPACE); assertEquals(4.0, LiveDecoder.END_MARGIN); assertEquals(0.9, LiveDecoder.P_BKSP_LETTER)
    }
}
