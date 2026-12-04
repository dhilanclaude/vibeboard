// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The incremental beam search ([Decoder.incrementalSearch]): a search over taps that begin with the taps of an earlier search of the same lexicon continues from that
 * search's checkpoint. Every answer is bit for bit the answer of a decoder that always searches from the first layer, in a word growing letter by letter and in every case
 * that must not reuse a checkpoint (a parameter changed in place, other user words, another tap, a shorter or interleaved word, another stray-space tap).
 */
class IncrementalSearchTest {
    private val geo = KeyboardGeometry.standard()
    private val model = TouchModel.simple(geo, 0.25, tailWeight = 0.1)
    private val words = listOf("the", "of", "to", "and", "a", "in", "is", "it", "i", "you", "that", "he", "was", "for", "on", "are", "with", "hello", "help", "hell", "halo",
        "know", "thing", "this", "think", "cat", "car", "into", "maybe", "may", "be", "every", "day", "everyday", "cannot", "can", "not", "important", "keyboard", "key",
        "board", "world", "good", "night", "see", "soon", "away", "way", "when", "then", "word", "work", "worm", "swore", "sword", "bard", "hoard", "where", "whether",
        "there", "their", "they", "them", "these", "those", "through", "though", "thought", "together", "tomorrow", "today", "tonight", "typing", "type", "typed")
    private val lex = Lexicon.of(*words.mapIndexed { i, w -> w to (9000L - i * 60) }.toTypedArray())
    private val chars = CharModel(lex.words)
    private val uni = UnigramLm(lex, chars)
    private val mass = UnigramMass(lex, chars)
    private val bar = geo.byCode[32]!!

    private fun params() = LiveParams.decoderParams(ngram = false)
    private fun decoder(inc: Boolean, p: DecoderParams = params()) = Decoder(lex, model, uni, p).also { it.incrementalSearch = inc }
    private fun userLex(vararg w: String) = Lexicon(w.toList().toTypedArray(), LongArray(w.size) { 40L + it }, 0.02, lex.total)

    private fun taps(s: String, r: Random, spread: Double): Pair<DoubleArray, DoubleArray> {
        val xs = DoubleArray(s.length); val ys = DoubleArray(s.length)
        for (k in s.indices) { val key = geo.byCode[s[k].code]!!; xs[k] = key.cx + r.nextGaussian() * spread; ys[k] = key.cy + r.nextGaussian() * spread }
        return Pair(xs, ys)
    }
    private fun bits(x: Double) = java.lang.Double.doubleToRawLongBits(x)
    private fun same(a: DecodeResult, b: DecodeResult, why: String) {
        assertEquals(a.literal, b.literal, why); assertEquals(a.output, b.output, why); assertEquals(a.hiddenSpaceTried, b.hiddenSpaceTried, why); assertEquals(a.literalUnknown, b.literalUnknown, why)
        assertEquals(a.ranked.size, b.ranked.size, why)
        for (i in a.ranked.indices) {
            val x = a.ranked[i]; val y = b.ranked[i]
            assertEquals(x.text, y.text, "$why #$i"); assertEquals(x.words, y.words, "$why #$i"); assertEquals(x.bounds, y.bounds, "$why #$i"); assertEquals(x.isLiteral, y.isLiteral, "$why #$i")
            assertEquals(x.userWord, y.userWord, "$why #$i"); assertEquals(x.bksp, y.bksp, "$why #$i")
            for ((p, q) in listOf(x.score to y.score, x.lmLogProb to y.lmLogProb, x.touchLogLik to y.touchLogLik, x.lmBase to y.lmBase)) assertEquals(bits(p), bits(q), "$why #$i ${x.text}")
        }
    }
    private fun same(a: JoinResult?, b: JoinResult?, why: String) {
        if (a == null || b == null) { assertEquals(a == null, b == null, why); return }
        assertEquals(a.text, b.text, why); assertEquals(a.kind, b.kind, why); assertEquals(a.join, b.join, why)
        assertEquals(a.first, b.first, why); assertEquals(a.second, b.second, why); assertEquals(a.firstAlone, b.firstAlone, why)
        for ((x, y) in listOf(a.lead to b.lead, a.score to b.score, a.pairScore to b.pairScore)) assertEquals(bits(x), bits(y), why)
    }
    /** decodes the first [n] taps on both decoders (one with a key prior asked for) and compares everything they answer */
    private fun both(a: Decoder, b: Decoder, xs: DoubleArray, ys: DoubleArray, n: Int, ctx: List<String>, why: String, withPrior: Boolean = n % 2 == 1) {
        val x = xs.copyOf(n); val y = ys.copyOf(n)
        val pa = if (withPrior) Decoder.PriorRequest(mass) else null; val pb = if (withPrior) Decoder.PriorRequest(mass) else null
        val ra = a.decode(x, y, ctx, null, null, pa); val rb = b.decode(x.copyOf(), y.copyOf(), ctx, null, null, pb)
        same(ra, rb, why)
        if (pa != null) { assertTrue(pa.result!!.sameAs(pb!!.result!!), "$why: key prior") ; for (c in KeyPrior.CODES) assertEquals(bits(pa.result!!.prob(c)), bits(pb.result!!.prob(c)), "$why: key prior $c") }
    }

    @Test fun aGrowingWordGivesTheSameAnswersAsTheFullSearchAtEveryLetter() {
        val r = Random(11)
        val full = decoder(false); val inc = decoder(true)
        var n = 0
        repeat(240) { t ->
            val base = words[r.nextInt(words.size)]
            val w = when (t % 4) { 0 -> base; 1 -> base + base.take(2); 2 -> base.drop(1) + "q"; else -> String(CharArray(3 + r.nextInt(9)) { 'a' + r.nextInt(26) }) }
            val (xs, ys) = taps(w, r, listOf(6.0, 20.0, 38.0)[t % 3])
            val ctx = if (t % 2 == 0) emptyList() else listOf("the")
            for (len in 1..w.length) { both(full, inc, xs, ys, len, ctx, "$w/$len t=$t"); n++ }
        }
        assertTrue(inc.resumedSearches > n * 2 / 5, "every letter after the second continues from the previous one (${inc.resumedSearches} of $n)")
        assertEquals(0L, full.resumedSearches)
    }

    @Test fun theUserWordsTheSwitchAndBackspacesNeverChangeTheAnswers() {
        val r = Random(12)
        val full = decoder(false); val inc = decoder(true)
        val u1 = userLex("tomorrowish", "helloo", "keybored"); val u2 = userLex("helloo", "thingy", "worldwide")
        repeat(120) { t ->
            val w = listOf("tomorrow", "keyboard", "everyday", "important", "helloo", "thing", "together")[t % 7]
            val (xs, ys) = taps(w, r, 14.0)
            var len = 1
            var step = 0
            while (len <= w.length && step < 40) {
                // the user words change between two letters (another object, none), the switch is thrown, the word is cut back (a Backspace) and typed again
                if (step % 5 == 2) { val u = listOf(u1, u2, null, u1)[(t + step) % 4]; full.userWords = u; inc.userWords = u }
                if (step % 11 == 7) inc.incrementalSearch = !inc.incrementalSearch
                both(full, inc, xs, ys, len, emptyList(), "$w/$len step=$step t=$t")
                len = if (step % 7 == 4 && len > 2) len - 1 - r.nextInt(2) else len + 1
                step++
            }
            inc.incrementalSearch = true
        }
        assertTrue(inc.resumedSearches > 100, "continues now and then (${inc.resumedSearches})")
    }

    @Test fun aChangedParameterIsNeverReadFromACheckpoint() {
        val mutations: List<Pair<String, (DecoderParams) -> Unit>> = listOf(
            "beam" to { p -> p.beam = 6 }, "pruneNats" to { p -> p.pruneNats = 2.5 }, "maxEdits" to { p -> p.maxEdits = 1 }, "potentialWeight" to { p -> p.potentialWeight = 0.4 },
            "spaceGateNats" to { p -> p.spaceGateNats = 1.0 }, "maxWords" to { p -> p.maxWords = 2 }, "pOmitSpace" to { p -> p.pOmitSpace = 0.2 }, "segBeam" to { p -> p.segBeam = 1 },
            "segCutsPerLayer" to { p -> p.segCutsPerLayer = 1 }, "moves" to { p -> p.moves = MoveModel().scaled(3.0) }, "spelling" to { p -> p.spelling = SpellingModel.default(0.2) },
            "channel null" to { p -> p.channel = null }, "hidden space off" to { p -> p.allowHiddenSpace = false }, "legacy hidden space" to { p -> p.legacyHiddenSpace = true },
            "hiddenSpacePrior" to { p -> p.hiddenSpacePrior = -2.0 }, "alpha (not read by the search)" to { p -> p.alpha = 2.2 })
        for ((name, mutate) in mutations) {
            val r = Random(name.hashCode().toLong())
            val full = decoder(false); val inc = decoder(true)
            repeat(40) { t ->
                val w = listOf("tomorrow", "keyboard", "everyday", "important", "whether", "thing")[t % 6]
                val (xs, ys) = taps(w, r, 22.0)
                for (len in 1..w.length) {
                    if (len == 4 && t % 2 == 0) { mutate(full.params); mutate(inc.params) }
                    both(full, inc, xs, ys, len, emptyList(), "$name $w/$len t=$t")
                }
                if (t % 2 == 0) { val p0 = params(); full.params.apply { beam = p0.beam; pruneNats = p0.pruneNats; maxEdits = p0.maxEdits; potentialWeight = p0.potentialWeight; spaceGateNats = p0.spaceGateNats
                    maxWords = p0.maxWords; pOmitSpace = p0.pOmitSpace; segBeam = p0.segBeam; segCutsPerLayer = p0.segCutsPerLayer; moves = p0.moves; spelling = p0.spelling; channel = p0.channel
                    allowHiddenSpace = p0.allowHiddenSpace; legacyHiddenSpace = p0.legacyHiddenSpace; hiddenSpacePrior = p0.hiddenSpacePrior; alpha = p0.alpha }
                    inc.params.apply { beam = p0.beam; pruneNats = p0.pruneNats; maxEdits = p0.maxEdits; potentialWeight = p0.potentialWeight; spaceGateNats = p0.spaceGateNats
                    maxWords = p0.maxWords; pOmitSpace = p0.pOmitSpace; segBeam = p0.segBeam; segCutsPerLayer = p0.segCutsPerLayer; moves = p0.moves; spelling = p0.spelling; channel = p0.channel
                    allowHiddenSpace = p0.allowHiddenSpace; legacyHiddenSpace = p0.legacyHiddenSpace; hiddenSpacePrior = p0.hiddenSpacePrior; alpha = p0.alpha } }
            }
        }
    }

    @Test fun anotherTapOrAnotherWordNeverContinuesFromTheWrongCheckpoint() {
        val r = Random(14)
        val full = decoder(false); val inc = decoder(true)
        repeat(150) { t ->
            val a = words[r.nextInt(words.size)]; val b = words[r.nextInt(words.size)]
            val (xa, ya) = taps(a, r, 16.0); val (xb, yb) = taps(b, r, 16.0)
            val n = minOf(a.length, b.length)
            for (len in 1..n) {                                           // two words typed in turn, letter by letter
                both(full, inc, xa, ya, len, emptyList(), "A $a/$len t=$t"); both(full, inc, xb, yb, len, emptyList(), "B $b/$len t=$t")
            }
            if (a.length >= 3) {
                // the same word again with ONE earlier tap moved a little (a corrected tap), the very same taps again, and -0.0 for 0.0
                for (len in 1..a.length) {
                    val x2 = xa.copyOf(); val y2 = ya.copyOf()
                    if (len >= 3) { x2[len - 3] += if (t % 2 == 0) 1e-9 else 3.0; y2[0] = if (t % 3 == 0) -0.0 else y2[0] }
                    both(full, inc, x2, y2, len, listOf("the"), "moved $a/$len t=$t"); both(full, inc, xa, ya, len, listOf("the"), "again $a/$len t=$t")
                }
            }
        }
        // more taps than the search takes: no answer from either, and the next word is fine
        val (x30, y30) = taps("abcdefghijklmnopqrstuvwxyzabcd", r, 5.0)
        both(full, inc, x30, y30, 30, emptyList(), "30 taps")
        val (xs, ys) = taps("hello", r, 10.0)
        for (len in 1..5) both(full, inc, xs, ys, len, emptyList(), "after 30 taps hello/$len")
    }

    @Test fun runTogetherWordsKeepTheRecordsOfTheirEarlierWords() {
        // readings of three and four words whose first words were found before the checkpoint: the chain of records is rebuilt from the checkpoint
        val r = Random(18)
        val full = decoder(false); val inc = decoder(true)
        var long = 0
        val ws = listOf("tothethis", "itisthedayto", "ofthethat", "andtothe", "youarein", "isitthe")
        repeat(40) { t ->
            val w = ws[t % 6]; val v = ws[(t + 1 + t / 6) % 6]          // two such words typed in turn, letter by letter: the working arrays are the other word's in between
            val (xs, ys) = taps(w, r, listOf(4.0, 9.0)[t % 2]); val (xv, yv) = taps(v, r, 6.0)
            for (len in 1..maxOf(w.length, v.length)) {
                if (len <= w.length) both(full, inc, xs, ys, len, emptyList(), "$w/$len t=$t", false)
                if (len <= v.length) both(full, inc, xv, yv, len, emptyList(), "$v/$len t=$t", false)
                if (len in 6..w.length && inc.decode(xs.copyOf(len), ys.copyOf(len), emptyList()).ranked.any { it.words >= 3 }) long++
            }
        }
        assertTrue(long > 20, "the corpus has readings of three or more words ($long)")
    }

    @Test fun theSameTapsSplitAtAnotherPlaceAreAnotherSearch() {
        // the joined taps are the same, bit for bit, and so is the Space tap's price (two equal taps in a row), but the Space tap is another one of them
        val r = Random(16)
        val full = decoder(false); val inc = decoder(true)
        var n = 0
        repeat(60) { t ->
            val w = listOf("hellowork", "thatthere", "keybooard", "tomorrowto")[t % 4]
            val (x, y) = taps(w, r, 12.0)
            val k = 2 + t % 3
            x[k + 1] = x[k]; y[k + 1] = y[k]
            for (total in 6..w.length) for (cut in listOf(k, k + 1, k, k + 1, k)) {
                val x1 = x.copyOf(cut); val y1 = y.copyOf(cut); val x2 = x.copyOfRange(cut + 1, total); val y2 = y.copyOfRange(cut + 1, total)
                val a = w.take(cut); val b = w.substring(cut + 1, total)
                same(full.decodeJoin(x1, y1, a, a, x[cut], y[cut], x2, y2, b, b, emptyList()), inc.decodeJoin(x1, y1, a, a, x[cut], y[cut], x2, y2, b, b, emptyList()), "$w total=$total cut=$cut t=$t"); n++
            }
        }
        assertTrue(inc.resumedSearches > n / 4, "the searches that may continue do (${inc.resumedSearches} of $n)")
    }

    @Test fun theSegmentationSwitchAndTheSpellingChannelAreCheckedWhenTheTapsAreTheSame() {
        val r = Random(17)
        val full = decoder(false); val inc = decoder(true)
        val other = SpellingChannel.fromCounts(0.05)
        repeat(60) { t ->
            val a = words[r.nextInt(words.size)]; val b = words[r.nextInt(words.size)]
            val (x1, y1) = taps(a, r, 18.0); val (x2, y2) = taps(b, r, 18.0)
            val sx = bar.cx + r.nextGaussian() * 25; val sy = bar.cy + r.nextGaussian() * 12
            for (len in 1..b.length) for (round in 0 until 5) {
                val split = round % 3 != 1
                full.params.joinSplit = split; inc.params.joinSplit = split
                val ch = if (round >= 3) other else SpellingChannel.DEFAULT
                full.params.channel = ch; inc.params.channel = ch
                same(full.decodeJoin(x1, y1, a, a, sx, sy, x2.copyOf(len), y2.copyOf(len), b.take(len), b.take(len), emptyList()),
                    inc.decodeJoin(x1, y1, a, a, sx, sy, x2.copyOf(len), y2.copyOf(len), b.take(len), b.take(len), emptyList()), "$a|${b.take(len)} round=$round t=$t")
                both(full, inc, x2, y2, len, listOf(a), "plain ${b.take(len)} round=$round t=$t")
            }
        }
    }

    @Test fun theJoinOfAGrowingSecondWordIsTheSameAtEveryLetter() {
        val r = Random(15)
        var joined = 0; var checked = 0
        for (split in listOf(true, false)) for (lit in listOf(true, false)) {
            val full = decoder(false); val inc = decoder(true)
            full.params.joinSplit = split; inc.params.joinSplit = split
            repeat(120) { t ->
                val whole = words[r.nextInt(words.size)]
                val cut = t % 3 == 0 && whole.length >= 4
                val k = if (cut) 2 + r.nextInt(whole.length - 3) else 0
                val a = if (cut) whole.substring(0, k) else words[r.nextInt(words.size)]; val b = if (cut) whole.substring(k) else words[r.nextInt(words.size)]
                val spread = listOf(8.0, 20.0, 35.0)[t % 3]
                val (x1, y1) = taps(a, r, spread); val (x2, y2) = taps(b, r, spread)
                var sx = bar.cx + r.nextGaussian() * 30; var sy = if (cut) bar.cy - bar.h / 2 + 0.3 * bar.h else bar.cy + r.nextGaussian() * 15
                val ctx = if (t % 2 == 0) emptyList() else listOf("the")
                val lp1: Double? = if (t % 5 == 0) -9.5 else null
                val f1 = if (lit) full.decodeToken(x1, y1, ctx, lp1, a) else null
                val g1 = if (lit) inc.decodeToken(x1, y1, ctx, lp1, a) else null
                for (len in 1..b.length) {
                    if (t % 4 == 1 && len == 2) { sx += 4.0; sy -= 3.0 }                        // another stray-space tap and price in the middle of the word
                    if (t % 6 == 5 && len == 3) { full.params.pStraySpace = 0.01; inc.params.pStraySpace = 0.01 }
                    val why = "$a|${b.take(len)} t=$t split=$split lit=$lit"
                    val ja = full.decodeJoin(x1, y1, a, a, sx, sy, x2.copyOf(len), y2.copyOf(len), b.take(len), b.take(len), ctx, lp1, null, f1)
                    val jb = inc.decodeJoin(x1, y1, a, a, sx, sy, x2.copyOf(len), y2.copyOf(len), b.take(len), b.take(len), ctx, lp1, null, g1)
                    same(ja, jb, why); checked++; if (ja?.join == true) joined++
                }
                full.params.pStraySpace = LiveParams.P_STRAY_SPACE; inc.params.pStraySpace = LiveParams.P_STRAY_SPACE
                same(full.decodeLetterEnd(x1, y1, a, a, sx, sy, ctx, lp1, f1), inc.decodeLetterEnd(x1, y1, a, a, sx, sy, ctx, lp1, g1), "end $a t=$t")
                both(full, inc, x2, y2, b.length, ctx + a, "plain $b t=$t")
            }
            assertTrue(inc.resumedSearches > 200, "the join's searches continue (${inc.resumedSearches})")
        }
        assertTrue(checked > 1000 && joined > 20, "the corpus exercises joins ($joined of $checked)")
    }
}
