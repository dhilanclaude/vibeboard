// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.llm.NativeLlm
import java.io.PrintWriter
import java.util.PriorityQueue

/**
 * Completions (docs/engine-decoder.md, section "Completions"): what the suggestion strip's two side slots would hold after each tap of a word, under today's
 * strip (stand-ins) and the completion layouts, on simulated typists and public text. One tab-separated line per token (the lines carry the word's length,
 * not its text): `T L taps inLexicon slipLiteral hasTable`, then per strip `name:hits:shown:cmp` where hits has one character per tap n (1..taps), '1' when
 * the intended word is in a side slot after n taps, shown counts the slots filled (completion strips only) and cmp the characters of the strip's words
 * from completions; then `ms:total:calls` (completions with the table, per call) and `tbl:ms:tokens` (reading the model's table).
 * Strips (side slots; the center is what the space commits and is not part of them):
 *  hb      HeliBoard's: the two likeliest words that begin with the printed keys under the taps so far (stand-in: n-gram order, no spelling correction)
 *  dec     the decoder acting: its two best other readings of the taps so far (a correction pending: the typed string, then its best other)
 *  hb1c    hb's first, the best completion in the second slot
 *  dec1c   dec's first, the best completion in the second slot
 *  c2      the two best completions (touch term, n-gram, model table, more letters than taps)
 *  u2      the two best words with at least as many letters as taps, other than the typed string (completions and near words ranked together)
 *  t1,t2   one and two best by touch term and n-gram without the model table; m1 the best with it (the ranking ablation)
 *  l1      the likeliest word with the literal prefix (hb's first)
 * Without a table (no context words, or the model not asked) every completion is by the n-gram alone.
 */
class CompleteDump(private val dec: Decoder, private val lex: Lexicon, private val chars: CharModel, private val geometry: KeyboardGeometry, private val useTable: Boolean,
                   private val p: CompletionParams, private val out: PrintWriter) {
    private val mass: SubtreeMass = SubtreeMass.of(dec.lm, lex, chars)
    private val pNoModel = CompletionParams(results = p.results, pool = p.pool, maxPops = p.maxPops, dropNats = p.dropNats, lmWeight = p.lmWeight, modelWeight = 0.0, minExtra = p.minExtra)
    private val pUnified = CompletionParams(results = p.results + 4, pool = p.pool, maxPops = p.maxPops, dropNats = p.dropNats, lmWeight = p.lmWeight, modelWeight = p.modelWeight, minExtra = 0)

    private class Item(val bound: Double, val node: Int, val isWord: Boolean)

    /** the [k] likeliest words with more letters than [prefix] that begin with it (n-gram order, exact) */
    private fun literalTop(prefix: String, ctx: List<String>, k: Int): List<String> {
        mass.prepare(ctx)
        var node = 0
        for (c in prefix) { val s = Sym.of(c); node = if (s < 0) -1 else lex.child(node, s); if (node < 0) return emptyList() }
        val q = PriorityQueue<Item>(32) { a, b -> b.bound.compareTo(a.bound) }
        q.add(Item(mass.mass(node), node, false))
        val res = ArrayList<String>()
        var pops = 0
        while (q.isNotEmpty() && res.size < k && pops++ < 4000) {
            val it = q.poll()
            if (it.isWord) { val w = lex.wordAt(it.node); if (w.length > prefix.length) res += w; continue }
            if (lex.wordOf[it.node] >= 0 && mass.word(it.node) > 0) q.add(Item(mass.word(it.node), it.node, true))
            for (c in lex.childStart[it.node] until lex.childStart[it.node + 1]) { val ch = lex.childNode[c]; val m = mass.mass(ch); if (m > 0) q.add(Item(m, ch, false)) }
        }
        return res
    }

    private fun table(ctx: List<String>): Pair<ModelLetterTable?, Double> {
        if (!useTable || ctx.isEmpty()) return Pair(null, 0.0)
        val t0 = System.nanoTime()
        val st = NativeLlm.setContext(truecase(ctx).joinToString(" ") + " ")
        if (st.isEmpty() || st[0].toInt() != 0) return Pair(null, (System.nanoTime() - t0) / 1e6)
        val tt = NativeLlm.topTokens(ModelTokens, true)
        if (tt.isEmpty() || tt[0].toInt() != 0) return Pair(null, (System.nanoTime() - t0) / 1e6)
        val n = (tt.size - 1) / 2
        val ids = IntArray(n) { tt[1 + 2 * it].toInt() }
        val lp = DoubleArray(n) { tt[2 + 2 * it] }
        return Pair(ModelLetterTable.build(NativeLlm.tokenPieces(ids).toList(), lp, ModelTokens), (System.nanoTime() - t0) / 1e6)
    }

    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val w = tok.text
        val taps = tok.xs.size
        val r0 = dec.decode(tok.xs, tok.ys, ctx)
        if (tok.intended.size != 1 || tok.hiddenSpaces != 0 || w.length < 3 || !w.all { it in 'a'..'z' } || taps < 2 || taps > w.length + 1 || r0.ranked.isEmpty()) return Pair(r0.output, r0.top(3))
        val (tbl, tblMs) = table(ctx)
        val names = listOf("hb", "dec", "hb1c", "dec1c", "c2", "u2", "t1", "t2", "m1", "l1", "hb1u", "dec1u", "dec1v", "dec1w") + EB.map { it.first } + CF.map { it.first } + ES.map { it.first } + EX.map { it.first } + AZ.map { it.first } + NA.map { it.first } + listOf("nw") + AB.map { it.first } + listOf("hb1e") + AX.map { it.first } + AY.map { it.first }
        val hits = names.associateWith { StringBuilder() }
        val shown = names.associateWith { 0 }.toMutableMap()
        val cmp = names.associateWith { 0 }.toMutableMap()
        var compNs = 0L; var compCalls = 0
        mass.prepare(ctx)
        for (n in 1..taps) {
            val xs = tok.xs.copyOf(n); val ys = tok.ys.copyOf(n)
            val lit = Literal.printed(geometry, xs, ys)
            val hb = literalTop(lit, ctx, 2)
            val d = dec.decode(xs, ys, ctx)
            val alts = d.ranked.filter { !it.isLiteral && it.text != d.output && !it.text.contains(' ') }.map { it.text }.take(2)
            val decSides = if (d.output != d.literal) listOf(d.literal) + alts.take(1) else alts
            val t0 = System.nanoTime()
            val cT = dec.completions(xs, ys, ctx, mass, tbl, p).map { it.word }
            compNs += System.nanoTime() - t0; compCalls++
            val cN = dec.completions(xs, ys, ctx, mass, null, pNoModel).map { it.word }
            val uniC = dec.completions(xs, ys, ctx, mass, tbl, pUnified)
            val uniAll = uniC.map { it.word }.filter { it != lit }
            val uni = uniAll.take(2)
            fun put(name: String, sides: List<String>, fromCompletions: Int) {
                hits[name]!!.append(if (w in sides) '1' else '0'); shown[name] = shown[name]!! + sides.size; cmp[name] = cmp[name]!! + fromCompletions
            }
            put("hb", hb, 0)
            put("dec", decSides.take(2), 0)
            val h1 = hb.firstOrNull()
            put("hb1c", listOfNotNull(h1, cT.firstOrNull { it != h1 }), if (cT.any { it != h1 }) 1 else 0)
            val d1 = decSides.firstOrNull()
            put("dec1c", listOfNotNull(d1, cT.firstOrNull { it != d1 }), if (cT.any { it != d1 }) 1 else 0)
            put("c2", cT.take(2), cT.take(2).size)
            put("u2", uni, uni.size)
            put("t1", cN.take(1), cN.take(1).size)
            put("t2", cN.take(2), cN.take(2).size)
            put("m1", cT.take(1), cT.take(1).size)
            put("l1", hb.take(1), 0)
            put("hb1u", listOfNotNull(h1, uniAll.firstOrNull { it != h1 && it != d.output }), 1)
            put("dec1u", listOfNotNull(d1, uniAll.firstOrNull { it != d1 && it != d.output }), 1)
            val alt2 = decSides.getOrNull(1)
            val firstComp = uniAll.firstOrNull { it.length > n && it != d1 && it != d.output }
            val iAlt = if (alt2 != null) uniAll.indexOf(alt2) else -1
            val iComp = if (firstComp != null) uniAll.indexOf(firstComp) else -1
            val rightV = if (firstComp == null) alt2 else if (alt2 != null && iAlt in 0 until iComp) alt2 else firstComp
            put("dec1v", listOfNotNull(d1, rightV), if (rightV != null && rightV == firstComp) 1 else 0)
            val firstComp2 = uniAll.firstOrNull { it.length >= n + 2 && it != d1 && it != d.output }
            put("dec1w", listOfNotNull(d1, if (firstComp2 != null && !(alt2 != null && iAlt in 0 until uniAll.indexOf(firstComp2))) firstComp2 else alt2), 1)
            for ((nm, mc) in EB) { val ord = CompletionRank.byBenefit(uniC, n, lit, mc).map { it.word }; put(nm, listOfNotNull(d1, ord.firstOrNull { it != d1 && it != d.output && it != lit }), 1) }
            val pm = mainConfidence(d)
            val compC = uniAll.firstOrNull { it.length > n && it != d1 && it != d.output }
            val altC = alt2 ?: uniAll.firstOrNull { it.length <= n && it != d1 && it != d.output }
            for ((nm, th) in CF) put(nm, listOfNotNull(d1, if (pm >= th) (compC ?: altC) else (altC ?: compC)), 1)
            val pAlt = if (alt2 == null) 0.0 else d.share(alt2)
            val ordB = CompletionRank.byBenefit(uniC, n, lit, CompletionRank.MISS_COST).filter { it.word != d1 && it.word != d.output && it.word != lit }
            val bestB = ordB.firstOrNull()
            val bestComp = ordB.firstOrNull { it.word.length > n }
            val topC = uniC.maxOfOrNull { it.score } ?: 0.0
            val zC = uniC.sumOf { Math.exp(it.score - topC) }
            val benComp = if (bestComp == null) 0.0 else Math.exp(bestComp.score - topC) / zC * (bestComp.word.length - n)
            for ((nm, ms, mc) in ES) { val ord = CompletionRank.byBenefit(uniC, n, lit, mc, ms).map { it.word }; put(nm, listOfNotNull(d1, ord.firstOrNull { it != d1 && it != d.output && it != lit }), 1) }
            for ((nm, ms, tau) in EX) { val ord = CompletionRank.byBenefit(uniC, n, lit, 14.0, ms).map { it.word }; val b = ord.firstOrNull { it != d1 && it != d.output && it != lit }; put(nm, listOfNotNull(d1, if (alt2 != null && pAlt >= tau) alt2 else b), 1) }
            for ((nm, tau) in AZ) put(nm, listOfNotNull(d1, if (alt2 != null && pAlt >= tau) alt2 else (bestComp?.word ?: alt2)), 1)
            val nearW = uniC.map { it.word }.firstOrNull { it.length <= n && it != d1 && it != d.output && it != lit }
            put("nw", listOfNotNull(d1, nearW ?: alt2), 0)
            for ((nm, tau) in NA) put(nm, listOfNotNull(d1, if (alt2 != null && pAlt >= tau) alt2 else (nearW ?: alt2)), 0)
            run { val b = CompletionRank.byBenefit(uniC, n, lit, CompletionRank.MISS_COST).map { it.word }.firstOrNull { it != h1 && it != d.output && it != lit }; put("hb1e", listOfNotNull(h1, b), 1) }
            for ((nm, tau, mc) in AB) { val b = CompletionRank.byBenefit(uniC, n, lit, mc).map { it.word }.firstOrNull { it != d1 && it != d.output && it != lit }; put(nm, listOfNotNull(d1, if (alt2 != null && pAlt >= tau) alt2 else (b ?: alt2)), 1) }
            for ((nm, tau) in AX) put(nm, listOfNotNull(d1, if (alt2 != null && pAlt >= tau) alt2 else bestB?.word), 1)
            for ((nm, mc) in AY) put(nm, listOfNotNull(d1, if (alt2 != null && pAlt * mc >= benComp) alt2 else (bestComp?.word ?: alt2)), 1)
        }
        val intendedInLex = lex.indexOf(w) >= 0
        val slipLiteral = Literal.printed(geometry, tok.xs, tok.ys) != w
        val sb = StringBuilder("T\t${w.length}\t$taps\t${if (intendedInLex) 1 else 0}\t${if (slipLiteral) 1 else 0}\t${if (tbl != null) 1 else 0}")
        for (nm in names) sb.append('\t').append(nm).append(':').append(hits[nm]).append(':').append(shown[nm]).append(':').append(cmp[nm])
        sb.append("\tms:%.3f:%d\ttbl:%.2f:%d\tdok:%d".format(compNs / 1e6, compCalls, tblMs, tbl?.tokens ?: 0, if (r0.output == w) 1 else 0))
        synchronized(out) { out.println(sb) }
        return Pair(r0.output, r0.top(3))
    }

    /** the share of reading [text] in the softmax over all readings of [d] */
    private fun hypProb(d: DecodeResult, text: String): Double {
        if (d.ranked.isEmpty()) return 0.0
        val top = d.ranked.maxOf { it.score }
        var z = 0.0; var o = 0.0
        for (h in d.ranked) { val e = Math.exp(h.score - top); z += e; if (h.text == text) o = maxOf(o, e) }
        return o / z
    }

    /** the decoder's own confidence in its output: its share of the softmax over all readings (scores read as log probabilities) */
    private fun mainConfidence(d: DecodeResult): Double {
        if (d.ranked.isEmpty()) return 1.0
        val top = d.ranked.maxOf { it.score }
        var z = 0.0; var o = Double.NEGATIVE_INFINITY
        for (h in d.ranked) { val e = Math.exp(h.score - top); z += e; if (h.text == d.output) o = maxOf(o, e) }
        return if (o == Double.NEGATIVE_INFINITY) 0.0 else o / z
    }

    companion object {
        val EB = listOf("eb0" to 0.0, "eb2" to 2.0, "eb4" to 4.0, "eb6" to 6.0, "eb9" to 9.0, "eb14" to 14.0, "eb25" to 25.0, "eb50" to 50.0)
        val CF = listOf("cf5" to 0.5, "cf9" to 0.9, "cf99" to 0.99, "cf999" to 0.999)
        val ES = listOf(Triple("es2", 2, 14.0), Triple("es3", 3, 14.0), Triple("es4", 4, 14.0), Triple("es5", 5, 14.0), Triple("es3b", 3, 6.0), Triple("es4b", 4, 6.0))
        val EX = listOf(Triple("ex3a", 3, 0.003), Triple("ex3b", 3, 0.03), Triple("ex4a", 4, 0.003), Triple("ex4b", 4, 0.03))
        val AZ = listOf("az3" to 0.003, "az10" to 0.01, "az30" to 0.03, "az100" to 0.1, "az300" to 0.3)
        val NA = listOf("na1" to 0.001, "na3" to 0.003, "na10" to 0.01, "na30" to 0.03, "na100" to 0.1)
        val AB = listOf(Triple("ab3m14", 0.003, 14.0), Triple("ab10m14", 0.01, 14.0), Triple("ab30m14", 0.03, 14.0), Triple("ab100m14", 0.1, 14.0),
            Triple("ab3m30", 0.003, 30.0), Triple("ab10m30", 0.01, 30.0), Triple("ab30m30", 0.03, 30.0), Triple("ab100m30", 0.1, 30.0))
        val AX = listOf("ax1" to 0.001, "ax3" to 0.003, "ax10" to 0.01, "ax30" to 0.03, "ax100" to 0.1)
        val AY = listOf("ay3" to 3.0, "ay6" to 6.0, "ay14" to 14.0, "ay30" to 30.0, "ay60" to 60.0)
        const val ModelTokens = 1024 }
}
