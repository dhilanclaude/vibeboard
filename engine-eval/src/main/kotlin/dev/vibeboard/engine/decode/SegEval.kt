// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random

/**
 * Strings meant as ONE token that look as if they could be split into words: the false splits of a segmentation are counted on them. Synthetic, generic
 * examples by category (compounds and near-compounds that are words, names, usernames, hashtags without the sign, web and e-mail fragments, code-like
 * identifiers, deliberate run-ons of chat). [inject] puts them into the simulated text in place of a random word of a sentence.
 */
object SegLookalikes {
    val CATEGORIES: Map<String, List<String>> = linkedMapOf(
        "compound" to listOf("into", "maybe", "cannot", "everyday", "anyway", "something", "someone", "without", "however", "today", "tonight", "already",
            "become", "myself", "inside", "outside", "nobody", "anything", "everyone", "together", "another", "whatever", "forever", "sometimes", "onto",
            "nowhere", "overall", "weekend", "homework", "airport", "birthday", "football", "sunlight", "background", "understand", "otherwise", "meanwhile",
            "itself", "herself", "upon", "within", "goodbye", "notebook", "toothbrush", "rainbow", "seafood", "workout", "handout", "setup", "login"),
        "name" to listOf("johnson", "washington", "newton", "lovelace", "peterson", "hartford", "woodward", "blackwell", "goodman", "stanford", "oxford",
            "greenwood", "madison", "brandon", "rosemary", "kingston", "redmond", "ashley", "carlton", "freeman", "hillman", "waterman", "longfellow",
            "bridgewater", "summerfield", "whitehouse", "goldberg", "silverman", "fairbanks", "springfield"),
        "username" to listOf("darkknight", "coolcat", "bigbear", "sunnyday", "happyface", "redfox", "nightowl", "bluesky", "icecold", "superstar",
            "gamerboy", "mrsmith", "thebest", "realdeal", "lazydog", "moonchild", "skywalker", "bookworm", "coffeelover", "catlady"),
        "hashtag" to listOf("throwbackthursday", "lovewins", "nofilter", "mondaymotivation", "instagood", "picoftheday", "goodvibes", "selfcare",
            "tbt", "followme", "photooftheday", "foodie", "wanderlust", "fitfam", "blessed", "motivationmonday", "nevergiveup", "staysafe", "workfromhome", "loveyourself"),
        "web" to listOf("gmail", "hotmail", "youtube", "facebook", "github", "linkedin", "wikipedia", "mailbox", "homepage", "dotcom", "webmail",
            "outlook", "myspace", "paypal", "netflix", "dropbox", "wordpress", "stackoverflow", "noreply", "info"),
        "code" to listOf("getvalue", "isempty", "tostring", "maxwords", "setname", "newline", "userid", "filename", "readline", "foreach",
            "endif", "nullptr", "datetime", "timestamp", "keypress", "onclick", "inputtext", "isnull", "getline", "hashmap"),
        "runon" to listOf("hahaha", "lol", "omg", "lmao", "idk", "yesss", "nooo", "sooo", "ohmygod", "gonna", "wanna", "gotta", "kinda", "sorta",
            "dunno", "alright", "whatsup", "goodnight", "lemme", "gimme", "cmon", "imo", "tbh", "brb", "ilysm"),
    )
    val ALL: List<String> = CATEGORIES.values.flatten()
    val category: Map<String, String> = HashMap<String, String>().also { m -> for ((c, ws) in CATEGORIES) for (w in ws) m.putIfAbsent(w, c) }

    /** With probability [rate] per sentence, a random word of the sentence is replaced by a random look-alike (its out-of-lexicon flag set from [lex]). */
    fun inject(t: Eval.Text, rate: Double, seed: Long, lex: Lexicon): Eval.Text {
        if (rate <= 0.0) return t
        val rnd = Random(seed * 131 + 7)
        val sents = ArrayList<List<String>>(t.sentences.size); val ool = ArrayList<BooleanArray>(t.sentences.size)
        for ((si, s) in t.sentences.withIndex()) {
            if (s.isNotEmpty() && rnd.nextDouble() < rate) {
                val k = rnd.nextInt(s.size); val w = ALL[rnd.nextInt(ALL.size)]
                sents += s.toMutableList().also { it[k] = w }; ool += t.ool[si].copyOf().also { it[k] = lex.indexOf(w) < 0 }
            } else { sents += s; ool += t.ool[si] }
        }
        return Eval.Text(sents, ool, t.naturalOolShare, t.injectedShare)
    }
}

/** Per-system counts of the segmentation evaluation, and paired per-token differences of words wrong against a base system (`segbase=LABEL`). */
object SegBook {
    /** base systems (comma list): a label is paired with the base that has the same prefix before its first '-' */
    private var bases: List<String> = emptyList()
    private val stats = LinkedHashMap<String, Metrics>()
    private var cur: SimToken? = null
    private val curWrong = LinkedHashMap<String, Int>()

    fun reset(b: String?) { bases = b?.split(',')?.filter { it.isNotEmpty() } ?: emptyList(); stats.clear(); cur = null; curWrong.clear() }
    private fun baseOf(label: String): String? = bases.firstOrNull { it.substringBefore('-') == label.substringBefore('-') }
    fun stats(label: String): Metrics = stats.getOrPut(label) { Metrics() }

    fun record(label: String, tok: SimToken, wordsWrong: Int) {
        if (tok !== cur) { flush(); cur = tok }
        curWrong[label] = wordsWrong
    }

    private fun flush() {
        for ((l, w) in curWrong) {
            val bl = baseOf(l) ?: continue
            if (l == bl) continue
            val b = curWrong[bl] ?: continue
            val d = (w - b).toDouble(); val m = stats(l)
            m.add("pair_n"); m.add("pair_d", d); m.add("pair_d2", d * d)
            if (w < b) m.add("pair_better"); if (w > b) m.add("pair_worse")
        }
        curWrong.clear()
    }

    fun print() { flush(); for ((l, m) in stats) println("SEG\t$l\t" + m.v.entries.joinToString(";") { "${it.key}=${it.value}" }) }

    /** words of [intended] not reproduced by [out]: position by position when the word counts agree, else every intended word of the token */
    fun wordsWrong(out: String, intended: List<String>): Int {
        val o = out.split(' ').filter { it.isNotEmpty() }
        if (o.size != intended.size) return intended.size
        var n = 0
        for (i in o.indices) if (o[i] != intended[i]) n++
        return n
    }
}

/**
 * One system of the segmentation evaluation. [plain] null: the decoder acts (its output is committed, one word or several). Otherwise the plain corrector
 * acts (the stand-in for the keyboard's own corrector) and the split is applied on top: with [oldMargin] null by the decoder's own decision (a multi-word
 * output of the decoder is committed, as the app does since the segmentation), else by the earlier rule (the best two-word reading beats the typed string and
 * the corrector's choice by [oldMargin] nats; the decoder should then run with legacy=1, as the app did).
 */
class SegSystem(private val label: String, private val dec: Decoder, private val plain: PlainCorrector?, private val geometry: KeyboardGeometry,
                private val oldMargin: Double?, private val check: Decoder? = null) {
    /** SEGDUMP=FILE and SEGDUMP_LABELS=a,b: the false splits and missed recoveries of those systems on the simulated public text, for reading */
    private val dump: java.io.PrintWriter? = System.getenv("SEGDUMP")?.let { java.io.PrintWriter(java.io.FileWriter(it, true), true) }
    private val dumpLabels: Set<String> = (System.getenv("SEGDUMP_LABELS") ?: "").split(',').toSet()
    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val lit = Literal.printed(geometry, tok.xs, tok.ys)
        val t0 = System.nanoTime(); val c0 = CPU.currentThreadCpuTime; val rp0 = dec.runPasses; val rt0 = dec.runPassTimeouts
        val r = dec.decode(tok.xs, tok.ys, ctx)
        val ns = System.nanoTime() - t0; val cpuNs = CPU.currentThreadCpuTime - c0
        if (check != null) {   // the one-word hypotheses (texts and scores) must be those of the decoder without multi-word readings
            val c = check.decode(tok.xs, tok.ys, ctx)
            val a = r.ranked.filter { it.words == 1 }.map { Pair(it.text, it.score) }; val b = c.ranked.map { Pair(it.text, it.score) }
            val m0 = SegBook.stats(label); m0.add("check_n"); if (a != b) m0.add("check_mismatch")
            if (r.ranked[0].words == 1 && r.output != c.output) m0.add("check_output_mismatch")
        }
        var out: String
        if (plain == null) out = r.output
        else {
            val b = plain.correct(lit)[0]
            out = b
            if (oldMargin != null) {
                val best2 = r.ranked.firstOrNull { it.words == 2 }
                val l = r.ranked.firstOrNull { it.isLiteral }
                if (best2 != null && l != null) {
                    var ref = l.score
                    if (b != r.literal) (r.ranked.firstOrNull { it.text == b } ?: r.ranked.firstOrNull { !it.isLiteral && it.words == 1 })?.let { ref = maxOf(ref, it.score) }
                    if (best2.score - ref > oldMargin) out = best2.text
                }
            } else if (r.output.contains(' ')) out = r.output
        }
        val m = SegBook.stats(label)
        val n = tok.intended.size
        val ww = SegBook.wordsWrong(out, tok.intended)
        m.add("tokens"); m.add("words", n.toDouble()); m.add("words_wrong", ww.toDouble()); if (out != tok.text) m.add("tok_wrong")
        m.add("ns", ns.toDouble()); m.add("cpu_ns", cpuNs.toDouble()); if (n > 1) m.add("cpu_glued", cpuNs.toDouble()); if (dec.runPasses > rp0) { m.add("cpu_pass", cpuNs.toDouble()); if (cpuNs > 20_000_000L) m.add("pass_over20ms"); if (cpuNs > 50_000_000L) m.add("pass_over50ms") }; m.add("taps", tok.xs.size.toDouble()); m.add("run_passes", (dec.runPasses - rp0).toDouble()); m.add("run_timeouts", (dec.runPassTimeouts - rt0).toDouble())
        if (n > 1 && tok.omits > 0 && tok.hiddenSpaces == tok.omits && Eval.norm(lit) == Eval.norm(tok.intended.joinToString(""))) m.add("exact_omit_${minOf(n, 8)}"); if (n > 1 && tok.omits > 0 && tok.hiddenSpaces == tok.omits && Eval.norm(lit) == Eval.norm(tok.intended.joinToString("")) && out == tok.text) m.add("recex_omit_${minOf(n, 8)}")
        if (r.bestMulti != null) m.add("multi_gen")
        if (n == 1) {
            m.add("single")
            val split = out.contains(' ')
            if (split) { m.add("false_split"); m.add("fs_" + kindOf(r, out)); dump?.let { if (label in dumpLabels) synchronized(it) { it.println("$label\tfalse\t${tok.text}\t$out\t${ctx.takeLast(2).joinToString(" ")}") } } }
            val cat = SegLookalikes.category[tok.text]
            if (cat != null) { m.add("la_$cat"); if (split) { m.add("la_${cat}_split"); m.add("la_split_" + kindOf(r, out)) }; if (out != tok.text) m.add("la_${cat}_wrong") }
        } else {
            val omits = tok.omits; val taps = tok.hiddenSpaces - omits
            val type = if (omits == 0) "tap" else if (taps == 0) "omit" else "mixed"
            val k = minOf(n, 8)
            m.add("ns_glued_$k", ns.toDouble()); m.add("taps_glued_$k", tok.xs.size.toDouble()); if (tok.xs.size > 24) m.add("long_glued_$k")
            m.add("glued_${type}_$k"); if (out == tok.text) { m.add("rec_${type}_$k"); m.add("recby_" + kindOf(r, out)) }
            else dump?.let { if (label in dumpLabels) synchronized(it) { it.println("$label\tmissed_$type\t${tok.text}\t$out\t${ctx.takeLast(2).joinToString(" ")}") } }
            if (out.split(' ').size == n) m.add("segok_${type}_$k")
        }
        SegBook.record(label, tok, ww)
        return Pair(out, (listOf(out) + r.top(3)).distinct().take(3))
    }
}

private val CPU = java.lang.management.ManagementFactory.getThreadMXBean()

/** the boundary kinds of the committed reading [out] of [r]: "tap" (every boundary a space tap on a letter), "omit" (every boundary an omitted space), "mixed", "unk" */
fun kindOf(r: DecodeResult, out: String): String {
    val b = r.ranked.firstOrNull { it.text == out }?.bounds ?: return "unk"
    return if (b.isEmpty()) "unk" else if (b.all { it == Hypothesis.BOUNDARY_TAP }) "tap" else if (b.all { it == Hypothesis.BOUNDARY_OMIT }) "omit" else "mixed"
}
