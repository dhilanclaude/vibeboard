// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The first token's decode handed to decodeJoin / decodeLetterEnd ([Decoder.decodeToken]) changes nothing in what they answer, bit for bit. */
class StrayJoinFirstTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val words = listOf("the", "of", "to", "and", "a", "in", "is", "it", "i", "you", "that", "he", "was", "for", "on", "are", "with", "hello", "help", "hell", "halo",
        "know", "thing", "this", "think", "cat", "car", "into", "maybe", "may", "be", "every", "day", "everyday", "cannot", "can", "not", "important", "keyboard", "key",
        "board", "world", "good", "night", "see", "soon", "away", "way", "when", "then", "word", "work", "worm", "swore", "sword", "bard", "hoard")
    private val lex = Lexicon.of(*words.mapIndexed { i, w -> w to (5000L - i * 60) }.toTypedArray())
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private val decoder = Decoder(lex, model, uni, DecoderParams(pStraySpace = 0.001, joinMargin = 5.0, endMargin = 5.0))
    private val bar = geo.byCode[32]!!

    private fun tap(c: Char, r: Random, spread: Double) = geo.byCode[c.code]!!.let { doubleArrayOf(it.cx + r.nextGaussian() * spread, it.cy + r.nextGaussian() * spread) }
    private fun taps(s: String, r: Random, spread: Double): Pair<DoubleArray, DoubleArray> {
        val t = s.map { tap(it, r, spread) }
        return Pair(DoubleArray(s.length) { t[it][0] }, DoubleArray(s.length) { t[it][1] })
    }
    private fun same(a: JoinResult?, b: JoinResult?, why: String) {
        if (a == null || b == null) { assertEquals(a == null, b == null, why); return }
        assertEquals(a.text, b.text, why); assertEquals(a.kind, b.kind, why); assertEquals(a.join, b.join, why)
        assertEquals(a.first, b.first, why); assertEquals(a.second, b.second, why); assertEquals(a.firstAlone, b.firstAlone, why)
        for ((x, y) in listOf(a.lead to b.lead, a.score to b.score, a.pairScore to b.pairScore))
            assertEquals(java.lang.Double.doubleToLongBits(x), java.lang.Double.doubleToLongBits(y), why)
    }

    @Test fun aHandedOverFirstDecodeGivesTheSameJoinAndTheSameWordEnd() {
        val r = Random(7)
        var joined = 0; var checked = 0
        repeat(400) { n ->
            val whole = words[r.nextInt(words.size)]
            val cut = n % 3 == 0 && whole.length >= 4
            val k = if (cut) 2 + r.nextInt(whole.length - 3) else 0
            val a = if (cut) whole.substring(0, k) else words[r.nextInt(words.size)]; val b = if (cut) whole.substring(k) else words[r.nextInt(words.size)]
            val spread = listOf(8.0, 20.0, 35.0)[n % 3]
            val (x1, y1) = taps(a, r, spread)
            val sx = bar.cx + r.nextGaussian() * 30; val sy = if (cut) bar.cy - bar.h / 2 + 0.3 * bar.h else bar.cy + r.nextGaussian() * 15   // a brush of the bar for a word cut in two
            val ctx = if (n % 2 == 0) emptyList() else listOf("the")
            val lp1: Double? = if (n % 5 == 0) -9.5 else null
            val first = decoder.decodeToken(x1, y1, ctx, lp1, a)
            for (len in 1..b.length) {                      // the prefixes of the word after it, as the keyboard asks after every letter
                val (x2, y2) = taps(b.substring(0, len), r, spread)
                val why = "$a|${b.substring(0, len)} n=$n"
                val plain = decoder.decodeJoin(x1, y1, a, a, sx, sy, x2, y2, b.substring(0, len), b.substring(0, len), ctx, lp1, null)
                same(plain, decoder.decodeJoin(x1, y1, a, a, sx, sy, x2, y2, b.substring(0, len), b.substring(0, len), ctx, lp1, null, first), why)
                checked++; if (plain?.join == true) joined++
            }
            same(decoder.decodeLetterEnd(x1, y1, a, a, sx, sy, ctx, lp1), decoder.decodeLetterEnd(x1, y1, a, a, sx, sy, ctx, lp1, first), "end $a n=$n")
        }
        assertTrue(checked > 1000 && joined > 20, "the corpus exercises joins ($joined of $checked)")
    }
}
