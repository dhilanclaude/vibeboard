// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.PrintWriter

/**
 * Slips (docs/engine-decoder.md, section "Slips"): a feature dump for refitting the mixture jointly with the slip share the decoder assumes. Every token is
 * decoded by one decoder per assumed slip share ([decoders], the same touch model with [TouchModel.withSlip]); each gives its own hypothesis set (its best
 * [k] and the literal: what the model would be asked on the phone), and the model scores the union of those texts once. One tab-separated line per token
 * (public text only: the lines carry no text):
 * `taps literalLetters intendedLetters intendedClass typedCorrect hidden ctxWords chatLetter`, then per decoder `|` `literalUnknown target literal decoderOut`
 * and per hypothesis `touch,lm,lmBase,model,words,aposOnly,isLiteral,sameAsLiteral,letters`. intendedClass as in [ShortDump].
 * The first decoder's output is the system's output (the context evolves as with that decoder alone).
 */
class TailDump(private val decoders: List<Decoder>, private val lm2: LanguageModel, private val k: Int, private val lex: Lexicon, private val out: PrintWriter) {
    private fun norm(s: String) = s.replace("'", "")

    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val rs = decoders.map { it.decode(tok.xs, tok.ys, ctx) }
        val r0 = rs[0]
        if (rs.any { it.ranked.isEmpty() }) return Pair(r0.output, r0.top(3))
        val sets = rs.map { r -> ArrayList<Hypothesis>(r.ranked.take(k)).also { s -> if (s.none { it.isLiteral }) s += r.ranked.first { it.isLiteral } } }
        // the model scores every distinct text once
        val texts = LinkedHashMap<String, Double>()
        for (s in sets) for (h in s) texts.putIfAbsent(h.text, Double.NaN)
        val single = texts.keys.filter { !it.contains(' ') }
        if (single.isNotEmpty()) { val sc = lm2.score(ctx, single); for ((j, t) in single.withIndex()) texts[t] = sc[j] }
        for (t in texts.keys.filter { it.contains(' ') }) {
            var c = ctx; var s = 0.0
            for (w in t.split(' ')) { s += lm2.score(c, listOf(w))[0]; c = c + w }
            texts[t] = s
        }
        val intended = tok.text
        val cls = when {
            tok.misspelled != null && tok.intended.size == 1 -> 4
            tok.intended.size != 1 -> 0
            intended in ShortWords.KEEP -> 1
            intended.length == 1 && intended != "a" && intended != "i" -> 2
            lex.indexOf(intended) < 0 -> 3
            else -> 0
        }
        val typedCorrect = tok.hiddenSpaces == 0 && norm(r0.literal) == norm(intended)
        val sb = StringBuilder()
        sb.append(tok.xs.size).append('\t').append(r0.literal.count { it.isLetter() }).append('\t').append(intended.count { it.isLetter() })
            .append('\t').append(cls).append('\t').append(if (typedCorrect) 1 else 0).append('\t').append(tok.hiddenSpaces).append('\t').append(ctx.size)
            .append('\t').append(if (r0.literal in PhoneLexicon.CHAT_LETTERS) 1 else 0)
        for ((v, r) in rs.withIndex()) {
            val set = sets[v]
            val li = set.indexOfFirst { it.isLiteral }
            val target = set.indexOfFirst { it.text == intended }
            val di = if (r.output == r.literal) li else set.indexOfFirst { it.text == r.output }
            sb.append("\t|\t").append(if (r.literalUnknown) 1 else 0).append('\t').append(target).append('\t').append(li).append('\t').append(di)
            for (x in set) {
                val apos = !x.isLiteral && x.text != r.literal && norm(x.text) == norm(r.literal)
                sb.append('\t').append("%.3f,%.3f,%.3f,%.3f,%d,%d,%d,%d,%d".format(x.touchLogLik, x.lmLogProb, x.lmBase, texts[x.text] ?: Double.NaN, x.words,
                    if (apos) 1 else 0, if (x.isLiteral) 1 else 0, if (!x.isLiteral && x.text == r.literal) 1 else 0, x.text.count { it.isLetter() }))
            }
        }
        synchronized(out) { out.println(sb) }
        return Pair(r0.output, r0.top(3))
    }
}
