// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * The right-context check of the previous word (shadow only; docs/engine-decoder.md, section "Right-context check of the previous word").
 *
 * A real word typed for another real word ("form" for "from", "its" for "it's") cannot be caught when Space is pressed: the typed string is a valid word and
 * the word that decides is not typed yet. Once the next word is there, the on-device model can compare the committed word N with a few alternatives with
 * both sides of the context. This object is the pure part: which alternatives, which strings the model scores, and the decision. No model, no threads
 * (the app's part is dev.vibeboard.shadow.PrevCheck; the offline simulation is the `prev` system of :engine-eval).
 *
 * The rule: for each alternative a of the committed word c,
 *   lead(a) = touch(a) - touch(c) + [MODEL_WEIGHT] x (log P(a next | left) - log P(c next | left)),
 * where the model's scores are whole-word log probabilities of the two-word strings "a next" and "c next" after the text before N (so the right context
 * enters as log P(next | left, a) - log P(next | left, c) on top of the left-context lead), and touch is the decoder's touch log-likelihood of the string for
 * N's taps. An alternative the decoder did not list has no touch value: it pays [UNSEEN_TOUCH] nats, except a form that differs only by apostrophes (an
 * apostrophe is not typed on the letter layer, so leaving it out costs no tap: lead 0). A revision "would be proposed" for the best alternative if its lead
 * is above the margin ([DEFAULT_MARGIN]). The model weight is the mixture's ([CascadeRule.MIX_MODEL]): the model's probabilities are over-trusted at face
 * value, and the same calibration is kept here. The margin and the unseen price come from the simulation on public text with injected real-word errors.
 *
 * Cost gate: only alternatives whose touch prior (touch lead; [UNSEEN_TOUCH] below 0 when unknown; 0 for an apostrophe-only form) is at least
 * -[GATE_TOUCH], and learned pairs, are scored; a word without one is not asked about. In the simulation this asks about 3 words in 10 with about
 * 1.2 alternatives instead of every word with 4.6, for about 70 % of the ungated recall: asking about every word would cost the model more than
 * every-word asking does.
 */
object PrevWordRule {
    /** version of this rule (logged with each check; bump with every change of the decision) */
    const val VERSION = 1
    /** at most this many alternatives are scored */
    const val MAX_ALTS = 5
    /** of which at most this many come from the decoder's candidates (the rest: learned pair, lexicon neighbours) */
    const val MAX_DECODER_ALTS = 3
    /** words with fewer letters are not checked */
    const val MIN_LETTERS = 2
    /** the model's weight against touch (the mixture's) */
    const val MODEL_WEIGHT = CascadeRule.MIX_MODEL
    /** touch price (nats) of an alternative that is not among the decoder's candidates (not an apostrophe-only form) */
    const val UNSEEN_TOUCH = 6.0
    /** an alternative whose touch prior is below minus this is not scored (learned pairs always are): the cost gate */
    const val GATE_TOUCH = 5.0
    /** propose the best alternative if its lead is above this (nats, touch units) */
    const val DEFAULT_MARGIN = 3.0

    // where an alternative came from (logged as numbers)
    const val FROM_DECODER = 0
    const val FROM_LEARNED = 1
    const val FROM_NEIGHBOUR = 2

    /** An alternative to the committed word: [text] cased like the committed word; [touchLead] = touch(text) - touch(committed), null when unknown. */
    class Alt(val text: String, val source: Int, val touchLead: Double?)

    /** A decoder candidate of word N: its string and touch log-likelihood. */
    class Cand(val text: String, val touch: Double)

    fun norm(s: String) = s.lowercase().replace('’', '\'')
    private fun noApos(s: String) = s.replace("'", "")
    fun apostropheOnly(a: String, b: String) = norm(a) != norm(b) && noApos(norm(a)) == noApos(norm(b))

    /** Can [word] be checked: at least [MIN_LETTERS] letters, only letters and apostrophes. */
    fun eligible(word: String): Boolean = word.count { it.isLetter() } >= MIN_LETTERS && word.all { it.isLetter() || it == '\'' || it == '’' }

    private fun wordOk(w: String) = w.length >= 2 || w == "a"

    /**
     * Real words one edit from [word] (lower case): one letter deleted, inserted or replaced, two neighbouring letters swapped, an apostrophe added or
     * removed; most frequent first (the lexicon's unigram), at most [max]. Words of one letter other than "a" are left out.
     */
    fun neighbours(word: String, lexicon: Lexicon, max: Int): List<String> {
        val w = norm(word)
        if (max <= 0 || w.isEmpty() || w.any { Sym.of(it) < 0 }) return emptyList()
        val found = HashMap<String, Double>()
        fun tryWord(s: String) {
            if (s == w || !wordOk(s) || s in found) return
            val i = lexicon.indexOf(s)
            if (i >= 0) found[s] = lexicon.lp[i]
        }
        val sb = StringBuilder()
        for (i in w.indices) { sb.setLength(0); sb.append(w, 0, i).append(w, i + 1, w.length); tryWord(sb.toString()) }
        for (i in 0 until w.length - 1) if (w[i] != w[i + 1]) {
            val c = w.toCharArray(); val t = c[i]; c[i] = c[i + 1]; c[i + 1] = t; tryWord(String(c))
        }
        for (i in w.indices) for (s in 0 until Sym.COUNT) {
            val ch = Sym.char(s)
            if (ch == w[i]) continue
            val c = w.toCharArray(); c[i] = ch; tryWord(String(c))
        }
        for (i in 0..w.length) for (s in 0 until Sym.COUNT) {
            sb.setLength(0); sb.append(w, 0, i).append(Sym.char(s)).append(w, i, w.length); tryWord(sb.toString())
        }
        return found.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key }).take(max).map { it.key }
    }

    /** [alt] written with the capitals of [committed]: all capitals (two letters or more), a capital first letter, or as it is. */
    fun caseLike(committed: String, alt: String): String {
        val letters = committed.filter { it.isLetter() }
        return when {
            letters.length >= 2 && letters.all { it.isUpperCase() } -> alt.uppercase()
            committed.firstOrNull()?.isUpperCase() == true -> alt.replaceFirstChar { it.uppercaseChar() }
            else -> alt
        }
    }

    /**
     * The alternatives of the committed word [committed] (at most [max], none equal to it): first the learned-correction words [learned] (the other side of
     * a pair the user taught), then the decoder's candidates [decoder] (in its order; single words that are lexicon words, at most [MAX_DECODER_ALTS]), then
     * real-word neighbours from [lexicon] (most frequent first). [committedTouch]: the decoder's touch log-likelihood of the committed word (null: not among
     * its candidates). Without a lexicon only the learned words and the decoder's candidates are used, and the decoder's must then be learned words too.
     * The cost gate [gate] drops every alternative but a learned one whose touch prior (touch lead, -[unseenTouch] when unknown) is below -[gate]
     * (Double.POSITIVE_INFINITY: no gate).
     */
    fun alternatives(committed: String, decoder: List<Cand>, committedTouch: Double?, learned: List<String>, lexicon: Lexicon?, max: Int = MAX_ALTS,
                     gate: Double = GATE_TOUCH, unseenTouch: Double = UNSEEN_TOUCH): List<Alt> {
        if (!eligible(committed)) return emptyList()
        val c = norm(committed)
        val out = ArrayList<Alt>(max)
        val seen = HashSet<String>().also { it.add(c) }
        val touchOf = HashMap<String, Double>()
        for (d in decoder) touchOf.putIfAbsent(norm(d.text), d.touch)
        val ct = committedTouch ?: touchOf[c]
        fun lead(a: String): Double? {
            val t = touchOf[a]
            if (t != null && ct != null) return t - ct
            return if (apostropheOnly(a, c)) 0.0 else null
        }
        fun add(a: String, source: Int): Boolean {
            if (out.size >= max || a.isEmpty() || ' ' in a || a in seen) return false
            val l = lead(a)
            if (source != FROM_LEARNED && (l ?: -unseenTouch) < -gate) return false   // the cost gate
            seen.add(a)
            out.add(Alt(caseLike(committed, a), source, l))
            return true
        }
        for (l in learned) { val a = norm(l); if (eligible(a) || a == "a") add(a, FROM_LEARNED) }
        var fromDecoder = 0
        for (d in decoder) {
            if (fromDecoder >= MAX_DECODER_ALTS) break
            val a = norm(d.text)
            if (' ' in a || !wordOk(a)) continue
            val known = lexicon?.indexOf(a)?.let { it >= 0 } ?: false
            if (!known) continue
            if (add(a, FROM_DECODER)) fromDecoder++
        }
        // with the gate on, a neighbour the decoder did not list passes only as an apostrophe-only form: look at all of them, not just the most frequent
        if (lexicon != null && out.size < max) for (n in neighbours(c, lexicon, if (gate < unseenTouch) 200 else max * 3)) { if (out.size >= max) break; add(n, FROM_NEIGHBOUR) }
        return out
    }

    /**
     * The strings the model scores, all after the text before word N: first the single words (committed, then each alternative), then the same followed by a
     * space and [next] (the word committed after N). The scores come back in this order: [decide] reads them so.
     */
    fun strings(committed: String, alts: List<Alt>, next: String): List<String> {
        val single = ArrayList<String>(alts.size + 1)
        single.add(committed); for (a in alts) single.add(a.text)
        return single + single.map { "$it $next" }
    }

    /**
     * The outcome of a check: [best] the index of the best alternative (-1: none could be scored); [leadLeft] / [leadRight]: its model log-odds over the
     * committed word with the left context only and with the next word (nats, model only); [touchLead] (null: unknown); [score] its lead by the rule (touch
     * units); [propose] the score is above the margin.
     */
    class Decision(val best: Int, val leadLeft: Double, val leadRight: Double, val touchLead: Double?, val score: Double, val propose: Boolean)

    /**
     * The decision from the model's scores [lm] (as [strings] orders them: 1 + alts.size single words, then as many two-word strings; not finite = could
     * not be scored). Null if the committed word's two-word string could not be scored or there are no alternatives.
     */
    fun decide(alts: List<Alt>, lm: DoubleArray, margin: Double = DEFAULT_MARGIN, unseenTouch: Double = UNSEEN_TOUCH, weight: Double = MODEL_WEIGHT): Decision? {
        val n = alts.size + 1
        if (alts.isEmpty() || lm.size < 2 * n) return null
        val cRight = lm[n]
        if (!cRight.isFinite()) return null
        var bi = -1; var bs = Double.NEGATIVE_INFINITY
        for (i in alts.indices) {
            val r = lm[n + 1 + i]
            if (!r.isFinite()) continue
            val s = (alts[i].touchLead ?: -unseenTouch) + weight * (r - cRight)
            if (s > bs) { bs = s; bi = i }
        }
        if (bi < 0) return null
        val l = lm[1 + bi] - lm[0]
        return Decision(bi, if (l.isFinite()) l else Double.NaN, lm[n + 1 + bi] - cRight, alts[bi].touchLead, bs, bs > margin)
    }
}
