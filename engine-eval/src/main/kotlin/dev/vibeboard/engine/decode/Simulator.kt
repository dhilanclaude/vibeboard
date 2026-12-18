// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random

/** What the typist meant by one run of touches that the keyboard sees as one token (one word, or two when a space bar tap landed on a letter). */
class SimToken(
    val intended: List<String>,
    val xs: DoubleArray,
    val ys: DoubleArray,
    val hiddenSpaces: Int,
    val oolWords: Int,
    /** how many of the hiddenSpaces are slips onto a bottom-row letter (Simulator.slipSpace) rather than a space tap that missed the bar */
    val slips: Int = 0,
    /** how many of the hiddenSpaces are spaces that were never tapped (Simulator.omitSpace): the words are glued with no tap between them */
    val omits: Int = 0,
    /** a real misspelling typed for one of the words ([Simulator.spInject]), null: none */
    val misspelled: String? = null,
) {
    val text get() = intended.joinToString(" ")
}

/** One token of [Simulator.typeStray]: its taps, the bar tap that ended it (NaN: the sentence's end), [stray] ('s', 'x' or '-'), intended words [w0]..[w1] it touches. */
class StrayTok(val xs: DoubleArray, val ys: DoubleArray, val sepX: Double, val sepY: Double, val stray: Char, val w0: Int, val w1: Int) {
    /** [stray] 'e' (the word's last letter landed on the bar): a second Space tap followed it */
    var dbl = false
}

/** Rates of the typing mistakes that the touch model does not produce by itself (per word): generic round defaults, or [fromCounters] of an export. */
class SimRates(
    val extraWord: Double = 0.01, val extraRepeat: Double = 0.2, val extraAdjacent: Double = 0.2, val extraOther: Double = 0.6,
    val missedWord: Double = 0.005, val doubleFactor: Double = 8.0,
    val swapWord: Double = 0.003,
    /** per word: one letter replaced by a letter that is not adjacent to it (a sequence or spelling slip, not a touch error); counter words.sub_far, absent: 0 */
    val farSubWord: Double = 0.0,
) {
    companion object {
        fun fromCounters(c: (String) -> Double): SimRates {
            val words = listOf("exact", "sub1", "several", "missed_double", "missed_other", "extra_repeat", "extra_adjacent", "extra_other",
                "transposition_same", "transposition_cross", "sub_far").sumOf { c("words.$it") }
            if (words < 50) return SimRates()
            val er = c("words.extra_repeat") + 1; val ea = c("words.extra_adjacent") + 1; val eo = c("words.extra_other") + 1
            val et = er + ea + eo
            return SimRates((er + ea + eo - 3) / words, er / et, ea / et, eo / et,
                (c("words.missed_double") + c("words.missed_other")) / words, 8.0,
                (c("words.transposition_same") + c("words.transposition_cross")) / words, c("words.sub_far") / words)
        }
    }
}

/**
 * Generates the touches of a typist for given sentences: a touch for every letter drawn from [truth] (the fitted personal touch model),
 * a touch for every space between words (which sometimes lands on a letter key: a missed space), and the mistakes of [rates].
 * A touch that lands on a key that is neither a letter, a digit nor (for an intended space) the space bar is drawn again
 * (up to three times), as the typist would notice a shift, backspace or symbols press.
 */
class Simulator(private val geometry: KeyboardGeometry, private val truth: TouchModel, private val rates: SimRates, private val lex: Lexicon) {
    /** Probability that the tap between two words is a slip onto one of the bottom-row letters c, v, b, n, m (drawn from that letter's touch model) instead of an aimed space; 0: never (and no random numbers used). */
    var slipSpace: Double = 0.0
    /** Probability that the space between two words gets no tap at all (the words are glued: "helloworld"); 0: never (and no random numbers used). */
    var omitSpace: Double = 0.0
    /** Probability per word boundary that a run of [runLen] words is typed with no space taps at all (measurement of multi-gap splits); 0: never (and no random numbers used). */
    var runRate: Double = 0.0
    /** with [omitSpace]: probability that the space after an omitted space is omitted too (a burst of hurried typing); 0: the omissions are independent (and no random numbers used) */
    var omitCont: Double = 0.0
    var runLen: Int = 3
    private val slipKeys = intArrayOf('c'.code, 'v'.code, 'b'.code, 'n'.code, 'm'.code)
    /** Probability per word typed without other mistakes that one of its taps lands on an adjacent letter making another lexicon word (a forced real-word slip, drawn from that letter's touch model); 0: never (and no random numbers used). */
    /** Probability that a word with real misspellings in [spPairs] is typed as one of them (spelling channel evaluation); 0: never (no random numbers used). */
    var spInject: Double = 0.0
    var spPairs: Map<String, List<String>> = emptyMap()
    var spInjected: Int = 0
    var rwInject: Double = 0.0
    /** forced real-word slips made so far */
    var rwInjected: Int = 0
    private val slipNb: Map<Int, IntArray> by lazy {
        val codes = ('a'..'z').map { it.code }.filter { geometry.byCode[it] != null }.toIntArray()
        val nb = TouchModel.slipNeighbours(geometry, codes, TouchModel.SLIP_DIRECTIONS)
        codes.indices.associate { codes[it] to nb[it].first.map { j -> codes[j] }.toIntArray() }
    }
    private val adjacent: Map<Int, IntArray> = ('a'..'z').associate { a ->
        val ka = geometry.byCode[a.code]!!
        a.code to ('a'..'z').filter { b -> b != a && geometry.byCode[b.code]!!.let { kb ->
            Math.abs(kb.cx - ka.cx) < 1.6 * geometry.pitch && Math.abs(kb.cy - ka.cy) < 1.2 * ka.h } }.map { it.code }.toIntArray()
    }

    private fun draw(code: Int, rnd: Random, acceptSpace: Boolean): DoubleArray {
        var p = truth.sample(code, rnd)
        for (r in 0 until 3) {
            val k = geometry.printedKey(p[0], p[1])
            if (k.isLetter || k.isDigit || (acceptSpace && k.code == 32)) return p
            p = truth.sample(code, rnd)
        }
        return p
    }

    /** Aimed keys (letter codes) of one word with the mistakes applied. */
    private fun aims(word: String, rnd: Random): IntArray {
        val letters = word.filter { it in 'a'..'z' }.map { it.code }.toMutableList()
        if (letters.size >= 2 && rnd.nextDouble() < rates.swapWord) {
            val cand = (0 until letters.size - 1).filter { letters[it] != letters[it + 1] }
            if (cand.isNotEmpty()) { val i = cand[rnd.nextInt(cand.size)]; val t = letters[i]; letters[i] = letters[i + 1]; letters[i + 1] = t }
        }
        if (letters.size >= 2 && rnd.nextDouble() < rates.missedWord) {
            val w = DoubleArray(letters.size) { if (it > 0 && letters[it] == letters[it - 1]) rates.doubleFactor else 1.0 }
            var u = rnd.nextDouble() * w.sum(); var r = 0
            while (r < w.size - 1 && u >= w[r]) { u -= w[r]; r++ }
            letters.removeAt(r)
        }
        if (letters.isNotEmpty() && rnd.nextDouble() < rates.extraWord) {
            val pos = rnd.nextInt(letters.size + 1)
            val prev = if (pos > 0) letters[pos - 1] else letters[0]
            val u = rnd.nextDouble() * (rates.extraRepeat + rates.extraAdjacent + rates.extraOther)
            val code = when {
                u < rates.extraRepeat -> prev
                u < rates.extraRepeat + rates.extraAdjacent -> adjacent[prev]!!.let { it[rnd.nextInt(it.size)] }
                else -> 'a'.code + rnd.nextInt(26)
            }
            letters.add(pos, code)
        }
        if (rates.farSubWord > 0.0 && letters.isNotEmpty() && rnd.nextDouble() < rates.farSubWord) {
            val i = rnd.nextInt(letters.size); val near = adjacent[letters[i]]!!
            val cand = ('a'..'z').map { it.code }.filter { it != letters[i] && it !in near }
            letters[i] = cand[rnd.nextInt(cand.size)]
        }
        return letters.toIntArray()
    }

    /** [words]: the sentence; [oolFlags]: which of them are out of the lexicon. */
    internal fun typeLettersImpl(letters: String, rnd: Random, clean: Boolean): Pair<DoubleArray, DoubleArray> {
        val xs = DoubleArray(letters.length); val ys = DoubleArray(letters.length)
        for ((i, c) in letters.withIndex()) {
            if (clean) { val k = geometry.byCode[c.code]!!; xs[i] = k.cx; ys[i] = k.cy } else { val p = draw(c.code, rnd, false); xs[i] = p[0]; ys[i] = p[1] }
        }
        return xs to ys
    }

    /** The tap that ends a sentence: a Space aimed at the bar, drawn again (up to 20 times) until it lands on the bar. */
    fun finalSpace(rnd: Random): DoubleArray {
        var p = truth.sample(32, rnd)
        for (i in 0 until 20) { if (geometry.printedKey(p[0], p[1]).code == 32) break; p = truth.sample(32, rnd) }
        return p
    }

    /** Stray spaces (StrayEval.kt): per word of three or more letters, the probability that a tap meant as one of its inner bottom-row letters (c v b n m) lands on the bar */
    var straySub: Double = 0.0
    /** per word of two or more letters, the probability of one extra tap on the bar between two of its letters, not meant at all */
    var straySpurious: Double = 0.0
    /** where a spurious bar tap lands: "edge" (a bottom-row letter's touch model, drawn until it lands on the bar: the bar's top edge in letter columns) or "space" (the Space model on the bar) */
    var strayWhere: String = "edge"
    /** an inner letter tap whose touch lands on the bar registers as Space (true), or is drawn again (false, as [type] does) */
    var strayNatural: Boolean = false
    /** per word whose last letter is c, v, b, n or m (not a sentence's last word): the probability that the tap for that letter lands on the bar */
    var strayLast: Double = 0.0
    /** after such a tap, the probability that the user's own Space follows (a second Space); otherwise the next word follows directly */
    var strayLastSpace: Double = 0.5

    /** A touch of [code] that lands on the bar (its model conditioned on the bar, by rejection; null: none in 50,000 draws). */
    private fun onBar(code: Int, rnd: Random): DoubleArray? {
        for (r in 0 until 50000) { val p = truth.sample(code, rnd); if (geometry.printedKey(p[0], p[1]).code == 32) return p }
        return null
    }

    /**
     * The touches of a sentence with stray spaces: tokens as the keyboard sees them (split at every tap that registered as Space), each with the bar tap
     * that ended it ([StrayTok.sepX], NaN at the sentence's end), whether that tap was a stray inside a word ([StrayTok.stray]: 'e' the last letter's tap on the bar, 's' a letter's tap on the
     * bar, 'x' not meant at all, '-' an intended space) and the intended words it covers. Missed spaces (an intended space on a letter) glue words as in [type].
     */
    fun typeStray(words: List<String>, rnd: Random): List<StrayTok> {
        val out = ArrayList<StrayTok>()
        var cx = ArrayList<Double>(); var cy = ArrayList<Double>(); var w0 = 0
        fun cut(x: Double, y: Double, kind: Char, wLast: Int, wNext: Int) {
            if (cx.isNotEmpty()) out += StrayTok(cx.toDoubleArray(), cy.toDoubleArray(), x, y, kind, w0, wLast)
            else if (out.isNotEmpty() && kind == '-' && out.last().stray == 'e') out.last().dbl = true   // the Space after a last letter that landed on the bar: a second Space
            else if (out.isNotEmpty() && kind != '-') { /* a stray right after a separator: nothing to join; dropped */ }
            cx = ArrayList(); cy = ArrayList(); w0 = wNext
        }
        for ((wi, w) in words.withIndex()) {
            val a = aims(w, rnd)
            val n = a.size
            var subAt = -1; var spurAt = -1
            if (straySub > 0.0 && n >= 3 && rnd.nextDouble() < straySub) {
                val c = (1 until n - 1).filter { a[it] in slipKeys }
                if (c.isNotEmpty()) subAt = c[rnd.nextInt(c.size)]
            }
            if (subAt < 0 && straySpurious > 0.0 && n >= 2 && rnd.nextDouble() < straySpurious) spurAt = 1 + rnd.nextInt(n - 1)
            // the word's last letter (c v b n m) lands on the bar; then the user's own Space follows ([strayLastSpace]) or is never tapped
            var lastAt = -1; var lastSpace = true
            if (subAt < 0 && spurAt < 0 && strayLast > 0.0 && n >= 2 && wi < words.size - 1 && a[n - 1] in slipKeys && rnd.nextDouble() < strayLast) {
                lastAt = n - 1; lastSpace = rnd.nextDouble() < strayLastSpace
            }
            var endCut = false
            for (j in 0 until n) {
                if (j == lastAt) {
                    val p = onBar(a[j], rnd)
                    if (p != null) { cut(p[0], p[1], 'e', wi, wi + 1); endCut = true; continue }
                }
                if (j == spurAt) {
                    val p = if (strayWhere == "edge") onBar(slipKeys[rnd.nextInt(slipKeys.size)], rnd) else onBar(32, rnd)
                    if (p != null) cut(p[0], p[1], 'x', wi, wi)
                }
                if (j == subAt) {
                    val p = onBar(a[j], rnd)
                    if (p != null) { cut(p[0], p[1], 's', wi, wi); continue }
                }
                val inner = j in 1 until n - 1
                val p = draw(a[j], rnd, strayNatural && inner)
                if (strayNatural && inner && geometry.printedKey(p[0], p[1]).code == 32) { cut(p[0], p[1], 's', wi, wi); continue }
                cx += p[0]; cy += p[1]
            }
            if (wi == words.size - 1) break
            if (endCut && !lastSpace) continue        // the next word follows the bar tap directly
            val sp = draw(32, rnd, true)
            val k = geometry.printedKey(sp[0], sp[1])
            if (k.code == 32 || !(k.isLetter || k.isDigit)) cut(sp[0], sp[1], '-', wi, wi + 1)
            else { cx += sp[0]; cy += sp[1] }
        }
        if (cx.isNotEmpty()) out += StrayTok(cx.toDoubleArray(), cy.toDoubleArray(), Double.NaN, Double.NaN, '-', w0, words.size - 1)
        return out
    }

    /** [trace], if given, receives every touch in order as (aimed key code, x px, y px): what the fingers do, letters and spaces. */
    fun type(words: List<String>, oolFlags: BooleanArray, rnd: Random, trace: MutableList<DoubleArray>? = null): List<SimToken> {
        val out = ArrayList<SimToken>()
        var curX = ArrayList<Double>(); var curY = ArrayList<Double>(); var curW = ArrayList<String>(); var hidden = 0; var ool = 0; var slips = 0; var omits = 0
        var runLeft = 0; var prevOmit = false
        var curSp: String? = null
        for ((wi, w) in words.withIndex()) {
            val spl = if (spInject > 0.0) spPairs[w]?.let { l -> if (rnd.nextDouble() < spInject) l[rnd.nextInt(l.size)] else null } else null
            if (spl != null) { curSp = spl; spInjected++ }
            val letters = aims(spl ?: w, rnd)
            // a forced real-word slip (rwInject): one tap of a word typed without other mistakes lands on an adjacent letter that makes another lexicon word
            var forced = -1; var forcedTo = 0
            if (rwInject > 0.0 && rnd.nextDouble() < rwInject && w.all { it in 'a'..'z' } && letters.size == w.length && letters.indices.all { letters[it] == w[it].code }) {
                val opts = ArrayList<IntArray>()
                for (i in w.indices) for (b in slipNb[w[i].code] ?: IntArray(0)) {
                    val v = w.substring(0, i) + b.toChar() + w.substring(i + 1)
                    if (lex.indexOf(v) >= 0) opts += intArrayOf(i, b)
                }
                if (opts.isNotEmpty()) { val o = opts[rnd.nextInt(opts.size)]; forced = o[0]; forcedTo = o[1]; rwInjected++ }
            }
            for ((li, a) in letters.withIndex()) {
                val p = draw(if (li == forced) forcedTo else a, rnd, false); curX += p[0]; curY += p[1]; trace?.add(doubleArrayOf(a.toDouble(), p[0], p[1]))
            }
            curW += w; if (oolFlags[wi]) ool++
            if (wi == words.size - 1) break
            if (runLeft > 0) { runLeft--; hidden++; omits++; continue }
            if (runRate > 0.0 && runLen >= 2 && rnd.nextDouble() < runRate) { runLeft = runLen - 2; hidden++; omits++; continue }
            if (omitSpace > 0.0 && (if (prevOmit && omitCont > 0.0) rnd.nextDouble() < omitCont else rnd.nextDouble() < omitSpace)) { hidden++; omits++; prevOmit = true; continue }
            prevOmit = false
            val slipKey = if (slipSpace > 0.0 && rnd.nextDouble() < slipSpace) slipKeys[rnd.nextInt(slipKeys.size)] else 0
            val sp = if (slipKey != 0) draw(slipKey, rnd, false) else draw(32, rnd, true)
            trace?.add(doubleArrayOf(if (slipKey != 0) slipKey.toDouble() else 32.0, sp[0], sp[1]))
            val k = geometry.printedKey(sp[0], sp[1])
            if (k.code == 32 || !(k.isLetter || k.isDigit)) {
                out += SimToken(curW.toList(), curX.toDoubleArray(), curY.toDoubleArray(), hidden, ool, slips, omits, curSp)
                curX = ArrayList(); curY = ArrayList(); curW = ArrayList(); hidden = 0; ool = 0; slips = 0; omits = 0; curSp = null
            } else { curX += sp[0]; curY += sp[1]; hidden++; if (slipKey != 0) slips++ }
        }
        if (curW.isNotEmpty()) out += SimToken(curW.toList(), curX.toDoubleArray(), curY.toDoubleArray(), hidden, ool, slips, omits, curSp)
        return out.filter { it.xs.isNotEmpty() }
    }
}

/** Touches for typing [letters] as the user's fingers would, with nothing injected: [clean] puts every touch on the center of its key. */
fun Simulator.typeLetters(letters: String, rnd: Random, clean: Boolean): Pair<DoubleArray, DoubleArray> = typeLettersImpl(letters, rnd, clean)
