// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.llm.NativeLlm
import java.io.File
import java.util.Random

/**
 * Capitalisation experiment (measurement only): what capitalisation should the on-device model's context have?
 * `java -cp ... dev.vibeboard.engine.decode.LmExpMain run texts=FILE type=NAME lex=lexicon.tsv shard=K shards=N out=FILE`
 * (system properties -Dvb.llm.lib, -Dvb.llm.model, -Dvb.llm.threads). Output: one tab-separated line per scored word position and per text; the
 * statistics are made by tools/lmexp_analyze.py.
 *
 * Texts are properly capitalised held-out text with its punctuation. Conditions for the context before a word (everything lower case is how the
 * user types, except the I forms that the keyboard writes itself):
 *   a raw lower case; b rule-based (sentence starts, I forms, days and months); c model-chosen (built word by word: the case variant of the
 *   typed word that the model finds most probable given the context so far; sentence starts and I forms by rule); c1, c2 the same but a capital
 *   variant is taken only if it beats lower case by 1 or 2 nats; d the original capitalisation.
 * The word after the context is scored as a whole word (the app's scoring), the true word against 19 frequency-matched lexicon distractors.
 */
object LmExpMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val a = args.drop(1).filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        when (args.firstOrNull()) {
            "run" -> { run(a); System.out.flush(); System.err.flush(); Runtime.getRuntime().halt(0) }   // halt: the native library crashes in its exit handlers
            "sim" -> lmExpSim(args.drop(1))
            else -> System.err.println("usage: LmExpMain run texts=FILE type=NAME lex=FILE shard=K shards=N out=FILE [max=N]")
        }
    }

    const val UNSCORABLE = -60.0
    val CONDS = listOf("a", "b", "c", "c1", "c2", "d", "cs", "cs1")
    private val NAMES = setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "april", "june", "july", "september", "october", "november", "december")
    private val I_SUFFIXES = setOf("", "'m", "'ll", "'ve", "'d")
    private val WORD = Regex("[A-Za-z]+(?:'[A-Za-z]+)*")

    fun iForm(lower: String): String? = if (lower.isNotEmpty() && lower[0] == 'i' && lower.substring(1) in I_SUFFIXES) "I" + lower.substring(1) else null
    fun title(w: String) = w.replaceFirstChar { it.uppercaseChar() }

    class Doc(val gaps: List<String>, val words: List<String>) {
        val lower = words.map { it.lowercase() }
        val n get() = words.size
        fun isStart(k: Int): Boolean {
            if (k == 0) return true
            val g = gaps[k]
            if ('\n' in g) return true
            val i = g.indexOfLast { it in ".!?" }
            if (i < 0 || g.substring(i + 1).none { it.isWhitespace() }) return false
            return !(g[i] == '.' && words[k - 1].length == 1)
        }
        /** text before word k when words 0 until k are written as [forms] (gaps as in the original), ending with the gap in front of word k */
        fun prefix(forms: List<String>, k: Int): String {
            val sb = StringBuilder()
            for (j in 0 until k) { sb.append(gaps[j]).append(forms[j]) }
            sb.append(gaps[k])
            return sb.toString()
        }
    }

    fun parse(t: String): Doc {
        val gaps = ArrayList<String>(); val words = ArrayList<String>()
        var last = 0
        for (m in WORD.findAll(t)) { gaps += t.substring(last, m.range.first); words += m.value; last = m.range.last + 1 }
        gaps += t.substring(last)
        return Doc(gaps, words)
    }

    class Sc(val lp: Double, val ntok: Int)

    /** Whole-word scores of strings after a context text, straight from the host library. */
    class TextScorer(lib: String, model: String, threads: Int) {
        var nanos = 0L; var calls = 0L
        private val cache = HashMap<String, Sc>()
        init {
            System.load(lib)
            check(NativeLlm.init("").isNotEmpty()) { "no usable CPU backend" }
            val err = NativeLlm.load(model, 512, threads)
            check(err.isEmpty()) { "model load failed: $err" }
            NativeLlm.setStrategy(1)
        }
        fun score(ctx: String, cands: List<String>): List<Sc> {
            val out = arrayOfNulls<Sc>(cands.size)
            val missing = ArrayList<Int>()
            for (i in cands.indices) { val c = cache[ctx + "\u0001" + cands[i]]; if (c != null) out[i] = c else missing += i }
            if (missing.isNotEmpty()) {
                val t0 = System.nanoTime()
                val st = NativeLlm.setContext(ctx)
                val ok = st.isNotEmpty() && st[0].toInt() == 0
                var from = 0
                while (from < missing.size) {
                    val idx = missing.subList(from, minOf(missing.size, from + 40))
                    val chunk = idx.map { cands[it] }
                    val r = if (ok) NativeLlm.scoreWords(chunk.toTypedArray()) else DoubleArray(0)
                    val good = r.size == 10 + 3 * chunk.size && r[0].toInt() == 0
                    for (j in chunk.indices) {
                        val v = if (good) r[11 + 3 * j] else Double.NaN
                        out[idx[j]] = Sc(if (v.isFinite()) v else UNSCORABLE, if (good) r[12 + 3 * j].toInt() else 0)
                        cache[ctx + "\u0001" + chunk[j]] = out[idx[j]]!!
                    }
                    from += chunk.size
                }
                nanos += System.nanoTime() - t0; calls++
                if (cache.size > 2_000_000) cache.clear()
            }
            return out.map { it!! }
        }
    }

    class Cost { var calls = 0L; var strings = 0L; var tokens = 0L; var words = 0L; var capital = 0L }

    fun run(a: Map<String, String>) {
        val texts = File(a["texts"]!!).readLines().filter { it.isNotBlank() }
        val type = a["type"]!!
        val shard = (a["shard"] ?: "0").toInt(); val shards = (a["shards"] ?: "1").toInt()
        val max = (a["max"] ?: "1000000").toInt()
        val lex = Lexicon.load(a["lex"]!!, 100000, 0.02)
        // words that a dictionary lists with a capital (model scored only for these in the cs conditions)
        val capWords: Set<String> = a["capwords"]?.let { File(it).readLines().filter { l -> l.isNotBlank() }.toHashSet() } ?: emptySet()
        val order = (0 until lex.size).sortedByDescending { lex.lp[it] }
        val rankOf = IntArray(lex.size); for ((r, i) in order.withIndex()) rankOf[i] = r
        val sc = TextScorer(System.getProperty("vb.llm.lib")!!, System.getProperty("vb.llm.model")!!, (System.getProperty("vb.llm.threads") ?: "4").toInt())
        val statusFile = System.getenv("JOB_STATUS")
        val out = File(a["out"]!!).bufferedWriter()
        var done = 0; var positions = 0; val t00 = System.nanoTime(); var lastSt = 0L
        val mine = texts.indices.filter { it % shards == shard }.take(max)
        for (id in mine) {
            val d = parse(texts[id])
            val n = d.n
            if (n < 3) continue
            val start = BooleanArray(n) { d.isStart(it) }
            val cls = CharArray(n) { if (start[it]) 'S' else if (iForm(d.lower[it]) != null) 'I' else 'N' }
            fun ruleForm(k: Int): String? = if (start[k]) iForm(d.lower[k]) ?: title(d.lower[k]) else iForm(d.lower[k])
            val fa = (0 until n).map { iForm(d.lower[it]) ?: d.lower[it] }
            val fb = (0 until n).map { ruleForm(it) ?: if (d.lower[it] in NAMES) title(d.lower[it]) else d.lower[it] }
            val fd = d.words
            // model-chosen forms, built word by word
            val costs = java.util.TreeMap<String, Cost>()
            fun construct(label: String, margin: Double?, restrict: Boolean = false): List<String> {
                val cost = costs.getOrPut(label) { Cost() }
                val f = ArrayList<String>()
                for (k in 0 until n) {
                    val rf = ruleForm(k)
                    if (rf != null) { f += rf; continue }
                    val w = d.lower[k]
                    if (restrict && w !in capWords) { f += w; continue }
                    val vs = ArrayList<String>(); vs += w; vs += title(w)
                    if (w.length in 2..5 && w.all { it in 'a'..'z' } && w.uppercase() != title(w)) vs += w.uppercase()
                    val s = sc.score(d.prefix(f, k), vs)
                    cost.calls++; cost.strings += vs.size; cost.tokens += s.sumOf { it.ntok }; cost.words++
                    var bi = 0
                    for (j in 1 until vs.size) if (s[j].lp > s[bi].lp) bi = j
                    val pick = if (bi == 0) 0 else if (margin == null || s[bi].lp - s[0].lp >= margin) bi else 0
                    if (pick != 0) cost.capital++
                    f += vs[pick]
                }
                return f
            }
            val fc = construct("c", null); val fc1 = construct("c1", 1.0); val fc2 = construct("c2", 2.0)
            val fcs = construct("cs", null, true); val fcs1 = construct("cs1", 1.0, true)
            val forms = listOf(fa, fb, fc, fc1, fc2, fd, fcs, fcs1)
            // scoring of the true word against distractors, per condition
            for (k in 1 until n) {
                val w = d.lower[k]
                val wi = lex.indexOf(w)
                val strs = ArrayList<String>(); val lowerIdx = ArrayList<Int>(); val titleIdx = ArrayList<Int>()
                fun add(s: String): Int { val i = strs.indexOf(s); if (i >= 0) return i; strs += s; return strs.size - 1 }
                fun lowerForm(x: String) = iForm(x) ?: if (start[k]) title(x) else x
                fun titleForm(x: String) = iForm(x) ?: title(x)
                lowerIdx += add(lowerForm(w)); titleIdx += add(titleForm(w))
                val cands = ArrayList<String>(); cands += w
                if (wi >= 0) {
                    val r = rankOf[wi]; val rnd = Random(id * 100003L + k * 31L + 7)
                    val window = ((maxOf(0, r - 50)..minOf(lex.size - 1, r + 50)).filter { it != r }).toMutableList()
                    window.shuffle(rnd)
                    for (rr in window.take(19)) cands += lex.words[order[rr]]
                    for (c in cands.drop(1)) { lowerIdx += add(lowerForm(c)); titleIdx += add(titleForm(c)) }
                }
                val sb = StringBuilder("P\t$type\t$id\t$k\t${cls[k]}\t$w\t${if (d.words[k].any { it.isUpperCase() }) 1 else 0}\t${d.words[k]}\t${if (wi >= 0) 1 else 0}")
                for ((ci, f) in forms.withIndex()) {
                    val s = sc.score(d.prefix(f, k), strs)
                    val lpL = s[lowerIdx[0]].lp; val lpB = maxOf(lpL, s[titleIdx[0]].lp)
                    var t1L = -1; var t1B = -1
                    if (wi >= 0) {
                        t1L = 1; t1B = 1
                        for (j in 1 until cands.size) {
                            val l = s[lowerIdx[j]].lp; val b = maxOf(l, s[titleIdx[j]].lp)
                            if (l > lpL) t1L = 0
                            if (b > lpB) t1B = 0
                        }
                    }
                    val chosenCap = if (f[k].any { it.isUpperCase() }) 1 else 0
                    sb.append("\t${CONDS[ci]}\t%.4f\t%.4f\t$t1L\t$t1B\t$chosenCap\t${if (f[k] == d.words[k]) 1 else 0}\t${s[lowerIdx[0]].ntok}".format(lpL, lpB))
                }
                out.write(sb.toString()); out.newLine()
                positions++
            }
            for ((lab, c) in costs) { out.write("C\t$type\t$id\t$lab\t${c.words}\t${c.calls}\t${c.strings}\t${c.tokens}\t${c.capital}"); out.newLine() }
            done++
            if (System.nanoTime() - lastSt > 5e9) {
                lastSt = System.nanoTime()
                val el = (lastSt - t00) / 1e9
                val line = "texts $done/${mine.size} positions $positions elapsed %.0fs, %.2f s/position".format(el, el / maxOf(1, positions))
                if (statusFile != null) File(statusFile).writeText(line + "\n")
            }
        }
        out.write("T\t$type\tshard=$shard\ttexts=$done\tpositions=$positions\tseconds=%.0f\tmodelcalls=${sc.calls}\tmodelms=%.0f".format((System.nanoTime() - t00) / 1e9, sc.nanos / 1e6)); out.newLine()
        out.close()
        if (statusFile != null) File(statusFile).writeText("done texts $done positions $positions\n")
    }
}
