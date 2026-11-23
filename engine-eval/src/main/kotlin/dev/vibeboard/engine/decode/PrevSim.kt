// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.PrintWriter
import kotlin.math.exp
import java.util.Random

/**
 * Offline evidence for the right-context check of the previous word ([PrevWordRule], docs/engine-decoder.md): the decoder types the public text as
 * usual (its output is the system's output). A share [inject] of the words the typist means is typed as a real-word neighbour instead (one edit,
 * apostrophe or transposition away, chosen by sqrt of its frequency): the taps are drawn for the neighbour's letters, the intended word stays the target.
 * That models a real word typed for another real word, which no corrector can see at Space. Natural real-word errors of the simulated typist (a slip
 * that lands on another word, a missing apostrophe the decoder does not restore) come on top.
 *
 * When the next word of the same sentence is committed, the previous word is checked: its alternatives by the rule (no learned pairs in the simulation),
 * the model's scores of the single words and of the two-word strings with the next word, after the sentence before it. One tab-separated line per
 * checked word goes to [out] (numbers only; public text):
 * `injected committedIsTarget committedIsWord targetIndex nAlts` then per alternative `source,touchLead,aposOnly,leadLeft,leadRight`
 * (targetIndex: index of the intended word among the alternatives, -1 absent; touchLead NaN = unknown; leads = model log-odds over the committed word).
 */
class PrevSim(private val dec: Decoder, private val lm2: LanguageModel, private val lex: Lexicon, private val sim: Simulator, private val inject: Double,
              seed: Long, private val out: PrintWriter) {
    private val rnd = Random(seed * 31 + 7)
    /** the cost gate (-Dvb.prev.gate=Infinity: none, every alternative scored) */
    private val gate = System.getProperty("vb.prev.gate")?.toDouble() ?: PrevWordRule.GATE_TOUCH
    private class Prev(val ctx: List<String>, val committed: String, val target: String, val injected: Boolean, val cands: List<PrevWordRule.Cand>, val committedTouch: Double?)
    private var prev: Prev? = null

    private fun f(x: Double?) = if (x == null || !x.isFinite()) "NaN" else "%.3f".format(x)

    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        if (ctx.isEmpty()) prev = null   // a new sentence
        val target = tok.text
        var xs = tok.xs; var ys = tok.ys
        var injected = false
        if (tok.intended.size == 1 && target.all { it in 'a'..'z' || it == '\'' } && PrevWordRule.eligible(target) && rnd.nextDouble() < inject) {
            val ns = PrevWordRule.neighbours(target, lex, 8).filter { n -> n.filter { it in 'a'..'z' } != target.filter { it in 'a'..'z' } }
            if (ns.isNotEmpty()) {
                val w = ns.map { exp(0.5 * lex.lp[lex.indexOf(it)]) }
                var u = rnd.nextDouble() * w.sum(); var k = 0
                while (k < w.size - 1 && u >= w[k]) { u -= w[k]; k++ }
                val p = sim.typeLetters(ns[k].filter { it in 'a'..'z' }, rnd, false)
                xs = p.first; ys = p.second; injected = true
            }
        }
        val r = dec.decode(xs, ys, ctx)
        val output = r.output
        val p = prev
        if (p != null && ' ' !in output && output.isNotEmpty()) check(p, output)
        prev = if (tok.intended.size == 1 && ' ' !in output && PrevWordRule.eligible(output))
            Prev(ctx.toList(), output, target, injected, r.ranked.take(8).map { PrevWordRule.Cand(it.text, it.touchLogLik) }, r.ranked.firstOrNull { it.text == output }?.touchLogLik)
        else null
        return Pair(output, r.top(3))
    }

    private fun check(p: Prev, next: String) {
        val alts = PrevWordRule.alternatives(p.committed, p.cands, p.committedTouch, emptyList(), lex, gate = gate)
        if (alts.isEmpty()) return
        val strings = PrevWordRule.strings(p.committed, alts, next)
        val lm = lm2.score(p.ctx, strings)
        val n = alts.size + 1
        val norm = PrevWordRule::norm
        val sb = StringBuilder()
        sb.append(if (p.injected) 1 else 0).append('\t').append(if (norm(p.committed) == norm(p.target)) 1 else 0).append('\t')
            .append(if (lex.indexOf(norm(p.committed)) >= 0) 1 else 0).append('\t').append(alts.indexOfFirst { norm(it.text) == norm(p.target) }).append('\t').append(alts.size)
        for ((i, a) in alts.withIndex()) {
            sb.append('\t').append(a.source).append(',').append(f(a.touchLead)).append(',').append(if (PrevWordRule.apostropheOnly(a.text, p.committed)) 1 else 0)
                .append(',').append(f(lm[1 + i] - lm[0])).append(',').append(f(lm[n + 1 + i] - lm[n]))
        }
        synchronized(out) { out.println(sb) }
    }
}
