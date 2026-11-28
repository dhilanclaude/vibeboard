// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.PrintWriter
import kotlin.math.abs

/**
 * Feature dump for fitting the decision rule offline (docs/engine-decoder.md section 25). The decoder decides as usual (its output is the system's
 * output, so the context evolves as with the decoder alone); in addition the model scores the top [k] hypotheses and the literal of every token, and
 * one tab-separated line per token goes to [out]:
 * `ctxWords literalUnknown literalLetters target literal decoderOut unsure` (target: index in the set of the intended text, -1 if absent; decoderOut:
 * index of the decoder's output, -1 if not in the set; unsure: the cascade's definition, see Cascade), then per hypothesis of the set
 * `touch,lm,model,words,aposOnly,isLiteral,sameAsLiteral,score` (lm: the decoder's language-model score, model: the model's whole-word log probability).
 * Public text only: the lines carry no text.
 */
class FeatureDump(private val d1: Decoder, private val lm2: LanguageModel, private val p1: DecoderParams, private val k: Int, private val t: Double,
                  private val tu: Double, private val out: PrintWriter) {
    private fun norm(s: String) = s.replace("'", "")

    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val r = d1.decode(tok.xs, tok.ys, ctx)
        val h = r.ranked
        if (h.isEmpty()) return Pair(r.output, r.top(3))
        val lit = h.first { it.isLiteral }
        val bestOther = h.firstOrNull { !it.isLiteral && it.text != r.literal }
        var unsure = h.size >= 2 && h[0].score - h[1].score < tu
        if (bestOther != null) {
            val need = if (norm(bestOther.text) == norm(r.literal)) p1.apostropheMargin else if (r.literalUnknown) (p1.unknownMargin ?: p1.margin) else p1.margin
            if (abs(bestOther.score - lit.score - need) < t) unsure = true
        }
        val set = ArrayList<Hypothesis>(); set.addAll(h.take(k)); if (set.none { it.isLiteral }) set += lit
        val lm = DoubleArray(set.size)
        val single = set.indices.filter { set[it].words == 1 }
        if (single.isNotEmpty()) { val s = lm2.score(ctx, single.map { set[it].text }); for ((j, i) in single.withIndex()) lm[i] = s[j] }
        for (i in set.indices) if (set[i].words == 2) {
            val (a, b) = set[i].text.split(' ')
            lm[i] = lm2.score(ctx, listOf(a))[0] + lm2.score(ctx + a, listOf(b))[0]
        }
        val li = set.indexOfFirst { it.isLiteral }
        val target = set.indexOfFirst { it.text == tok.text }
        val di = if (r.output == r.literal) li else set.indexOfFirst { it.text == r.output }
        val sb = StringBuilder()
        sb.append(ctx.size).append('\t').append(if (r.literalUnknown) 1 else 0).append('\t').append(r.literal.count { it.isLetter() }).append('\t')
            .append(target).append('\t').append(li).append('\t').append(di).append('\t').append(if (unsure) 1 else 0)
        for ((i, x) in set.withIndex()) {
            val apos = !x.isLiteral && x.text != r.literal && norm(x.text) == norm(r.literal)
            sb.append('\t').append("%.3f,%.3f,%.3f,%d,%d,%d,%d,%.3f".format(x.touchLogLik, x.lmLogProb, lm[i], x.words, if (apos) 1 else 0,
                if (x.isLiteral) 1 else 0, if (!x.isLiteral && x.text == r.literal) 1 else 0, x.score))
        }
        synchronized(out) { out.println(sb) }
        return Pair(r.output, r.top(3))
    }
}
