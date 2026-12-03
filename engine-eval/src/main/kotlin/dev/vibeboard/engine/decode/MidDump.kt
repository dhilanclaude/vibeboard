// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.PrintWriter

/**
 * Middle completion (setting "Complete words with Space", docs/engine-decoder.md): what the middle slot would hold after each tap of a word if the best
 * completion of the typed string took it, and the numbers a margin rule needs. One tab-separated line per token (simulated typist, public text):
 * `M word taps inLexicon`, then per tap n (1..taps) a field `n,printed,printedIsWord,decoderOutput,best,bestScore,bestOther,bestOtherScore,typedScore`:
 *  - printed: the keys under the taps so far (lower case); printedIsWord: the string is in the lexicon;
 *  - best: the best completion by the unified score that begins with the printed string and has more letters (empty: none), bestScore its score;
 *  - bestOther / bestOtherScore: the best other word of the list (the printed string itself when it is a word, near words, other completions);
 *  - typedScore: the score of the printed string as a word (blank when it is not a word).
 * The scores are log probabilities of the taps and the word together ([Completion]), so a lead in nats is the log odds. Without the model's table (n-gram alone).
 */
class MidDump(private val dec: Decoder, private val lex: Lexicon, private val chars: CharModel, private val geometry: KeyboardGeometry,
              private val p: CompletionParams, private val out: PrintWriter) {
    private val mass: SubtreeMass = SubtreeMass.of(dec.lm, lex, chars)

    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val w = tok.text
        val taps = tok.xs.size
        val r0 = dec.decode(tok.xs, tok.ys, ctx)
        if (tok.intended.size != 1 || tok.hiddenSpaces != 0 || w.length < 2 || !w.all { it in 'a'..'z' } || taps < 1 || taps > w.length + 1 || r0.ranked.isEmpty()) return Pair(r0.output, r0.top(3))
        mass.prepare(ctx)
        val sb = StringBuilder("M\t$w\t$taps\t${if (lex.indexOf(w) >= 0) 1 else 0}")
        for (n in 1..taps) {
            val xs = tok.xs.copyOf(n); val ys = tok.ys.copyOf(n)
            val lit = Literal.printed(geometry, xs, ys).lowercase()
            val d = dec.decode(xs, ys, ctx)
            val found = dec.completions(xs, ys, ctx, mass, null, p).sortedByDescending { it.score }
            val best = found.firstOrNull { it.word.length > lit.length && it.word.lowercase().startsWith(lit) }
            val other = found.firstOrNull { it !== best }
            val typed = found.firstOrNull { it.word.lowercase() == lit }
            sb.append('\t').append("$n,$lit,${if (lex.indexOf(lit) >= 0) 1 else 0},${d.output.lowercase()},${best?.word ?: ""},${best?.score?.let { "%.3f".format(it) } ?: ""},${other?.word ?: ""},${other?.score?.let { "%.3f".format(it) } ?: ""},${typed?.score?.let { "%.3f".format(it) } ?: ""}")
        }
        synchronized(out) { out.println(sb) }
        return Pair(r0.output, r0.top(3))
    }
}
