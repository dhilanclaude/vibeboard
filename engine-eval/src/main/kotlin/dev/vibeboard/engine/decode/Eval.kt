// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/** Additive counters of one system over a stream of tokens. */
class Metrics {
    val v = java.util.TreeMap<String, Double>()
    fun add(k: String, d: Double = 1.0) { v[k] = (v[k] ?: 0.0) + d }
    operator fun get(k: String) = v[k] ?: 0.0
    fun merge(o: Metrics) { for ((k, x) in o.v) add(k, x) }
}

/** A way of turning a token's touches into a committed string; the context holds the system's own earlier output words of the sentence. */
class EvalSystem(val label: String, val run: (SimToken, List<String>) -> Pair<String, List<String>>)

object Eval {
    fun norm(s: String) = s.replace("'", "")

    /** Scores one token's outcome into [m]. */
    fun score(m: Metrics, tok: SimToken, literal: String, output: String, top3: List<String>, nanos: Long, timed: Boolean) {
        val intended = tok.text
        val hidden = tok.hiddenSpaces > 0
        val ool = tok.oolWords > 0
        val typedCorrect = !hidden && norm(literal) == norm(intended)
        m.add("tokens"); if (ool) m.add("tokens_ool"); if (hidden) m.add("tokens_hidden")
        if (tok.hiddenSpaces == 1) m.add("tokens_hidden1")
        m.add("words", tok.intended.size.toDouble())
        val wrong = output != intended
        if (wrong) { m.add("wrong"); if (ool) m.add("wrong_ool"); if (hidden) m.add("wrong_hidden") }
        if (typedCorrect && ool && !hidden && tok.intended.size == 1) {   // by length: out-of-lexicon words typed correctly, and how many were changed
            val l = minOf(tok.text.length, 9)
            m.add("oollen_$l"); if (output != literal && output != intended) m.add("oollen_${l}_changed")
        }
        if (typedCorrect) {
            m.add("typed_correct"); if (ool) m.add("typed_correct_ool")
            if (output != literal && output != intended) {
                m.add("wrong_changed"); if (ool) m.add("wrong_changed_ool")
                if (norm(output) == norm(literal)) m.add("wrong_changed_apos")   // only the apostrophes differ: the margin is waived
            }
        } else if (!hidden) {
            m.add("typed_wrong"); if (ool) m.add("typed_wrong_ool")
            if (output == intended) { m.add("fixed"); if (ool) m.add("fixed_ool") }
            if (intended in top3) m.add("typed_wrong_top3")
        }
        if (!hidden) {
            val x = norm(literal); val y = norm(intended)
            if (x.length == y.length) { var d = 0; for (i in x.indices) if (x[i] != y[i]) d++; m.add("taps", x.length.toDouble()); m.add("taps_wrong", d.toDouble()); m.add("samelen"); if (d == 1) m.add("sub1") }
        }
        if (intended in top3) m.add("top3")
        if (tok.hiddenSpaces == 1 && output == intended) m.add("hidden_recovered")
        if (output == intended) m.add("words_right", tok.intended.size.toDouble())
        if (tok.hiddenSpaces == 1) { val k = if (tok.slips == 1) "slip" else "nat"; m.add("tokens_${k}1"); if (output == intended) m.add("${k}_recovered") }
        if (!hidden) { m.add("tokens_nohid"); if (ool) m.add("tokens_nohid_ool") }
        if (output.contains(' ')) { m.add("split_out"); if (!hidden) { m.add("false_split"); if (ool) m.add("false_split_ool") } else if (output == intended) m.add("split_right") }
        if (timed) { m.add("timed_tokens"); m.add("nanos", nanos.toDouble()) }
    }

    private fun f(m: Metrics, num: String, den: String) = if (m[den] > 0) 100.0 * m[num] / m[den] else Double.NaN

    private fun nz(x: Double) = if (x.isNaN()) "-" else String.format("%.2f", x)
    /** One tab-separated row: percentages (tokens, wrong, wrong among out-of-lexicon, wrongly changed, wrongly changed ool, still wrong, top3, missed-space recovered, ms per token). */
    fun row(label: String, m: Metrics): String = listOf(label, String.format("%.0f", m["tokens"]), nz(f(m, "wrong", "tokens")), nz(f(m, "wrong_ool", "tokens_ool")),
        nz(f(m, "wrong_changed", "typed_correct")), nz(f(m, "wrong_changed_ool", "typed_correct_ool")), nz(100.0 - f(m, "fixed", "typed_wrong")),
        nz(f(m, "top3", "tokens")), nz(f(m, "hidden_recovered", "tokens_hidden1")), String.format("%.3f", m["nanos"] / 1e6 / maxOf(1.0, m["timed_tokens"])),
        nz(f(m, "wrong", "tokens") + 2 * f(m, "wrong_changed", "tokens")), nz(f(m, "fixed_ool", "typed_wrong_ool")), String.format("%.0f", m["typed_correct_ool"]), String.format("%.0f", m["typed_wrong_ool"])).joinToString("\t")

    fun table(label: String, m: Metrics): String {
        val t = m["tokens"]
        return String.format(
            "%-28s tokens %7.0f | wrong %5.2f%% (ool %5.2f%%) | wrongly changed %5.2f%% of typed-correct (ool %5.2f%%) | still wrong %5.2f%% of typed-wrong | top3 %5.2f%% | missed-space recovered %5.1f%% of %.0f | %6.3f ms/token",
            label, t, f(m, "wrong", "tokens"), f(m, "wrong_ool", "tokens_ool"), f(m, "wrong_changed", "typed_correct"), f(m, "wrong_changed_ool", "typed_correct_ool"),
            100.0 - f(m, "fixed", "typed_wrong"), f(m, "top3", "tokens"), f(m, "hidden_recovered", "tokens_hidden1"), m["tokens_hidden1"], m["nanos"] / 1e6 / maxOf(1.0, m["timed_tokens"])) +
            String.format(" | wrong taps %.2f%%, one-substitution words %.1f%%", f(m, "taps_wrong", "taps"), f(m, "sub1", "samelen"))
    }

    /** Prepared text: held-out sentences with flags for out-of-lexicon words. */
    class Text(val sentences: List<List<String>>, val ool: List<BooleanArray>, val naturalOolShare: Double, val injectedShare: Double)

    fun loadText(path: String, lex: Lexicon, pool: OolPool?, targetWords: Int, seed: Long, targetOol: Double): Text {
        val lines = File(path).readLines()
        val rnd = Random(seed)
        val order = lines.indices.shuffled(rnd)
        // natural out-of-lexicon share of the whole split
        var tot = 0L; var oo = 0L
        for (l in lines) for (w in l.split(' ')) { if (w.isEmpty()) continue; tot++; if (w !in lex) oo++ }
        val natural = oo.toDouble() / tot
        val inject = if (pool == null) 0.0 else maxOf(0.0, (targetOol - natural) / (1 - natural))
        val sents = ArrayList<List<String>>(); val flags = ArrayList<BooleanArray>()
        var n = 0; var injected = 0; var natCount = 0
        for (i in order) {
            if (n >= targetWords) break
            val ws = lines[i].split(' ').filter { it.isNotEmpty() }.toMutableList()
            val fl = BooleanArray(ws.size)
            for (k in ws.indices) {
                if (rnd.nextDouble() < inject) { ws[k] = pool!!.sample(rnd); injected++ }
                fl[k] = ws[k] !in lex
                if (fl[k]) natCount++
            }
            sents += ws; flags += fl; n += ws.size
        }
        return Text(sents, flags, natural, injected.toDouble() / maxOf(1, n))
    }
}

/** Out-of-lexicon word types (names, slang, abbreviations) of the training text, sampled by frequency: the strings the typist keeps. */
class OolPool(words: List<String>, counts: List<Int>) {
    private val w = words.toTypedArray(); private val cum = DoubleArray(words.size)
    init { var s = 0.0; for (i in counts.indices) { s += counts[i]; cum[i] = s } }
    fun sample(rnd: Random): String {
        val u = rnd.nextDouble() * cum.last(); var a = 0; var b = cum.size - 1
        while (a < b) { val m = (a + b) ushr 1; if (cum[m] < u) a = m + 1 else b = m }
        return w[a]
    }

    companion object {
        fun fromTrain(path: String, lex: Lexicon, minCount: Int = 3): OolPool {
            val c = HashMap<String, Int>()
            File(path).useLines { ls -> for (l in ls) for (w in l.split(' ')) if (w.isNotEmpty() && w !in lex) c.merge(w, 1, Int::plus) }
            val e = c.entries.filter { it.value >= minCount && it.key.length >= 2 }.sortedBy { it.key }
            return OolPool(e.map { it.key }, e.map { it.value })
        }
    }
}

/** Average letters and doubled-letter positions per word of a text file (for converting per-word rates to per-letter rates). */
fun textStats(path: String, maxLines: Int = 100000): Pair<Double, Double> {
    var words = 0L; var letters = 0L; var doubles = 0L
    File(path).useLines { ls -> for (l in ls.take(maxLines)) for (w in l.split(' ')) {
        if (w.isEmpty()) continue
        words++
        var prev = ' '
        for (c in w) { if (c in 'a'..'z') { letters++; if (c == prev) doubles++; prev = c } }
    } }
    return Pair(letters.toDouble() / words, doubles.toDouble() / words)
}

/**
 * The touch-model options shared by the evaluation tools. `tail=W,S`: the simulated typist's wide component (share, variance factor); `dtail=W,S`: the
 * same for the touch model of every decoding system; both default to the app's tail ([TapFieldParams.TOUCH_TAIL_WEIGHT] x [TapFieldParams.TOUCH_TAIL_SCALE]).
 * `spread=X`: the factor on the fitted covariance, default 1 (the covariance as fitted); a value below 1 is an operator's calibration against their own
 * labeled sample, given on the command line.
 */
class TouchOpts(a: Map<String, String>, tailKey: String = "tail") {
    val spread = (a["spread"] ?: "1").toDouble()
    val tail = tailOf(a[tailKey]); val dtail = tailOf(a["dtail"])
    val typistOpt get() = FitOptions(tailWeight = tail.first, tailScale = tail.second, covScale = spread)
    fun decoderOpt(covScale: Double = spread) = FitOptions(tailWeight = dtail.first, tailScale = dtail.second, covScale = covScale)
    /** the simulated typist's model */
    fun typist(geometry: KeyboardGeometry, sums: Map<Int, KeySums>): TouchModel = TouchModel.fit(geometry, sums, typistOpt)
    /** the decoders' model of the same typist: the typist's model itself when the tails agree, else the same sums fitted with the decoder's tail */
    fun decoder(typist: TouchModel, geometry: KeyboardGeometry, sums: Map<Int, KeySums>): TouchModel =
        if (dtail == tail) typist else TouchModel.fit(geometry, sums, decoderOpt())
    fun genericTypist(geometry: KeyboardGeometry) = TouchModel.simple(geometry, 0.30, tailWeight = tail.first, tailScale = tail.second)
    fun genericDecoder(geometry: KeyboardGeometry) = TouchModel.simple(geometry, 0.30, tailWeight = dtail.first, tailScale = dtail.second)
    companion object {
        fun tailOf(s: String?): Pair<Double, Double> =
            s?.split(',')?.map { it.toDouble() }?.let { it[0] to it[1] } ?: (TapFieldParams.TOUCH_TAIL_WEIGHT to TapFieldParams.TOUCH_TAIL_SCALE)
    }
}
