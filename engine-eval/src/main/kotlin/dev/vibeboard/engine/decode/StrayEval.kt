// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/**
 * Stray spaces (docs/engine-decoder.md, section "Stray spaces"): simulated typing of public text with taps on the space bar inside words
 * ([Simulator.typeStray]), decided token by token by the decoder (`dec`) or by a plain corrector standing in for the keyboard's own (`hb`), with and
 * without the join of the two tokens before the cursor ([Decoder.decodeJoin]) and the fragment term ([DecoderParams.pStraySpace]).
 *
 * `EvalMain stray data=DIR words=N seed=S sub=R spur=R where=edge|space natural=0|1 pstray=P1,P2 jm=M [export=PATH] [split=test]`
 * Output: `STRAY\tlabel\tkey=value;...` (additive, merged over shards by summing), `LEAD\tlabel\tclass\tbin\tcount` (the join's lead in 0.5-nat bins:
 * class stray_ok (the joined word is the intended one), stray_bad (another word), clean (two intended words)), and up to 40 `FJ` lines per shard
 * (clean pairs with a positive lead: the words, the joined word, the lead) for reading. Every system sees the same simulated taps.
 */
fun strayEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR needed")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val words = (a["words"] ?: "5000").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val statusFile = System.getenv("JOB_STATUS")
    fun status(s: String) { if (statusFile != null) File(statusFile).writeText(s + "\n") }
    val ref = ex.referenceProfile()
    val geometry = ref.geometry()
    val tp = TouchOpts(a); val touchSums = ex.modelSums(ref)
    val truth = tp.typist(geometry, touchSums)   // the simulated typist (tail=, spread=)
    val dtruth = tp.decoder(truth, geometry, touchSums)   // the decoders' model of them (dtail=)
    status("loading")
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "150000").toInt(), 0.02)
    val chars = charModel(a, lex, dataDir)
    val lm: LanguageModel = if ((a["lm"] ?: "ngram") == "ngram") NgramLm(lex, chars).also { it.train("$dataDir/train.txt") } else UnigramLm(lex, chars)
    val (avgLetters, avgDoubles) = textStats("$dataDir/train.txt", 50000)
    val moves = MoveModel.fromCounters(ex::counter, avgLetters, avgDoubles)
    val rates = SimRates.fromCounters(ex::counter)
    val pool = OolPool.fromTrain("$dataDir/train.txt", lex)
    val text = Eval.loadText("$dataDir/${a["split"] ?: "test"}.txt", lex, pool, words, seed, (a["ool"] ?: "0.025").toDouble())
    val sim = Simulator(geometry, truth, rates, lex).also {
        it.straySub = (a["sub"] ?: "0").toDouble(); it.straySpurious = (a["spur"] ?: "0").toDouble()
        it.strayWhere = a["where"] ?: "edge"; it.strayNatural = a["natural"] == "1"
        it.strayLast = (a["last"] ?: "0").toDouble(); it.strayLastSpace = (a["lastsp"] ?: "0.5").toDouble()
    }
    val jm = (a["jm"] ?: LiveParams.JOIN_MARGIN.toString()).toDouble()
    // the phone's live parameters (LiveParams, the one definition LiveDecoder builds its options from; keys: channel=0 flat spelling model, jm, jsplit, pds, em vary the stray-space options)
    fun params(ps: Double) = LiveParams.decoderParams(ngram = (a["lm"] ?: "ngram") == "ngram", moves = moves, channel = if (a["channel"] == "0") null else SpellingChannel.DEFAULT).also {
        it.pStraySpace = ps; it.joinMargin = jm; it.joinSplit = a["jsplit"] != "0"
        it.pDoubleSpace = (a["pds"] ?: LiveParams.P_DOUBLE_SPACE.toString()).toDouble(); it.endMargin = (a["em"] ?: LiveParams.END_MARGIN.toString()).toDouble()
    }
    class Sys(val label: String, val ps: Double, val hb: Boolean, val hold: Boolean, val join: Boolean) {
        val dec = Decoder(lex, dtruth, lm, params(ps))
        val ref0 = if (hb && hold) Decoder(lex, dtruth, lm, params(0.0)) else null
        val m = Metrics()
        val lead = HashMap<String, Int>()
        var fj = 0
    }
    val plain = PlainCorrector(lex, 1)
    val sys = ArrayList<Sys>()
    sys += Sys("dec-base", 0.0, false, false, false); sys += Sys("hb-base", 0.0, true, false, false)
    for (p in (a["pstray"] ?: "0.001").split(',').map { it.toDouble() }) {
        if (a["holds"] == "1") { sys += Sys("dec-$p", p, false, true, true); sys += Sys("hb-$p-v", p, true, true, true) }
        sys += Sys("dec-$p-nh", p, false, false, true); sys += Sys("hb-$p", p, true, false, true)
    }
    val rnd = Random(seed * 7919 + 17)
    var done = 0; var lastSt = 0L
    val laRate = (a["pairs"] ?: "0").toDouble(); val laRnd = Random(seed * 31 + 3)
    val dspRate = (a["dsp"] ?: "0").toDouble(); val dspRnd = Random(seed * 53 + 11)
    for (sent0 in text.sentences) {
        var sent = sent0; var la = -1
        if (laRate > 0 && sent0.isNotEmpty() && laRnd.nextDouble() < laRate) {
            val pr = JoinLookalikes.PAIRS[laRnd.nextInt(JoinLookalikes.PAIRS.size)].split(" "); la = laRnd.nextInt(sent0.size + 1)
            sent = sent0.subList(0, la) + pr + sent0.subList(la, sent0.size)
        }
        if (sent.isEmpty()) continue
        val toks = sim.typeStray(sent, rnd)
        val strays = toks.count { it.stray != '-' }
        // a sentence end typed with two Spaces (the double-space period): the first Space tap, for the false triggers of the word-end reading
        val dsp = if (dspRate > 0 && dspRnd.nextDouble() < dspRate) sim.finalSpace(dspRnd) else null
        for (s in sys) runSentence(s.label, s.dec, s.ref0, s.hb, s.hold, s.join, plain, geometry, sent, toks, strays, la, s.m, s.lead, dsp) { first, second, joined, lead ->
            if (s.fj < 40) { s.fj++; println("FJ\t${s.label}\t$first $second -> $joined\t${String.format("%.1f", lead)}") }
        }
        done += sent.size
        val now = System.currentTimeMillis()
        if (now - lastSt > 5000) { status("stray words $done of $words"); lastSt = now }
    }
    for (s in sys) {
        println("STRAY\t${s.label}\t" + s.m.v.entries.joinToString(";") { "${it.key}=${it.value}" })
        for ((k, v) in s.lead) println("LEAD\t${s.label}\t${k.substringBefore('|')}\t${k.substringAfter('|')}\t$v")
    }
    status("stray done $done")
}

private fun runSentence(label: String, dec: Decoder, ref0: Decoder?, hb: Boolean, hold: Boolean, join: Boolean, plain: PlainCorrector, geometry: KeyboardGeometry,
                        sent: List<String>, toks: List<StrayTok>, strays: Int, la: Int, m: Metrics, leads: HashMap<String, Int>, dsp: DoubleArray?,
                        fj: (String, String, String, Double) -> Unit) {
    fun lead(cls: String, v: Double) { leads.merge("$cls|${Math.floor(v.coerceIn(-30.0, 40.0) * 2) / 2}", 1, Int::plus) }
    val fin = ArrayList<String>()          // committed text per token (a joined pair is one entry)
    val joinedAt = HashSet<Int>()          // entries of fin that are joins
    var prevOk = false
    for ((k, t) in toks.withIndex()) {
        val ctx = fin.flatMap { it.split(' ') }
        val r = dec.decode(t.xs, t.ys, ctx, fragment = hold)
        val lit = r.literal
        var out = if (!hb) r.output else if (r.output.contains(' ')) r.output else plain.correct(lit)[0]
        if (hb && hold && out != lit && ref0 != null) {
            // the keyboard's corrector acts; the decoder holds a fragment back when the fragment term alone made it keep the typed string
            if (r.output == lit && ref0.decode(t.xs, t.ys, ctx).output != lit) { out = lit; m.add("held") }
        }
        if (!hb && hold && r.output == lit) {
            // count the holds: what the decoder would have done without the fragment term (decoded again only when the term applies)
            if (r.literalUnknown && dec.fragmentLp(lit) > Double.NEGATIVE_INFINITY) {
                val r0 = dec.decode(t.xs, t.ys, ctx, fragment = false)
                if (r0.output != lit) { m.add("held"); if (t.stray != '-') m.add("held_stray") else m.add("held_clean") }
            }
        }
        if (join && k >= 1 && prevOk && !out.contains(' ')) {
            val p = toks[k - 1]
            val before = fin.dropLast(1).flatMap { it.split(' ') }
            val t0 = System.nanoTime()
            val jr = dec.decodeJoin(p.xs, p.ys, null, fin.last(), p.sepX, p.sepY, t.xs, t.ys, null, out, before)
            m.add("join_n"); m.add("join_ns", (System.nanoTime() - t0).toDouble())
            val jt = jr?.text
            if (jr != null && jt != null) {
                val intended = if (p.stray != '-') sent.subList(p.w0, t.w1 + 1).joinToString(" ") else null
                val pre = if (p.stray == 'e') "endj" else "stray"
                val cls = if (intended == null) (if (p.w1 == la && t.w0 == la + 1) "la" else "clean") else if (Eval.norm(jt) == Eval.norm(intended)) "${pre}_ok" else "${pre}_bad"
                val bin = Math.floor(jr.lead.coerceIn(-30.0, 40.0) * 2) / 2
                leads.merge("$cls|$bin", 1, Int::plus)
                if ((cls == "clean" || cls == "la") && jr.lead > 0) fj(fin.last(), out, jt, jr.lead)
                if (jr.join) {
                    m.add("joins"); m.add("joins_$cls"); m.add("joins_kind_${jr.kind}")
                    fin[fin.size - 1] = jt; joinedAt += fin.size - 1; prevOk = false
                    continue
                }
            }
        }
        // the last letter's tap on the bar followed at once by the user's own Space: the word-end reading
        if (join && t.stray == 'e' && t.dbl && !out.contains(' ')) {
            val jr = dec.decodeLetterEnd(t.xs, t.ys, null, out, t.sepX, t.sepY, ctx)
            val jt = jr?.text
            if (jr != null && jt != null) {
                val cls = if (Eval.norm(jt) == Eval.norm(sent[t.w1])) "end_ok" else "end_bad"
                lead(cls, jr.lead)
                if (jr.join) { m.add("ends"); m.add("ends_$cls"); out = jt }
            }
            fin += out; prevOk = false
            continue
        }
        fin += out
        prevOk = !out.contains(' ') && t.sepX.isFinite()
    }
    // a sentence end typed with two Spaces: would the word-end reading change its last word? (not applied: counted)
    if (join && dsp != null && toks.isNotEmpty() && fin.isNotEmpty() && !fin.last().contains(' ')) {
        val t = toks.last()
        val jr = dec.decodeLetterEnd(t.xs, t.ys, null, fin.last(), dsp[0], dsp[1], fin.dropLast(1).flatMap { it.split(' ') })
        m.add("dsp_n")
        if (jr?.text != null) {
            lead("dsp", jr.lead)
            if (jr.join) { m.add("dsp_trig"); if (Eval.norm(fin.last()) == Eval.norm(sent.last())) m.add("dsp_false") }
        }
    }
    // scoring: word errors of the whole sentence (edit distance over words), stray pairs recovered
    val outW = fin.flatMap { it.split(' ') }.filter { it.isNotEmpty() }
    val e = wordEdits(outW, sent)
    m.add("sent"); m.add("words", sent.size.toDouble()); m.add("errs", e.toDouble())
    if (strays == 0) { m.add("words_clean", sent.size.toDouble()); m.add("errs_clean", e.toDouble()) }
    else { m.add("words_stray", sent.size.toDouble()); m.add("errs_stray", e.toDouble()) }
    for ((k, t) in toks.withIndex()) {
        if (t.stray == '-' || k + 1 >= toks.size) continue
        m.add("stray_${t.stray}"); if (t.stray == 'e') m.add(if (t.dbl) "stray_e_dbl" else "stray_e_join")
    }
    m.add("pairs", (toks.size - 1).coerceAtLeast(0).toDouble())
    m.add("pairs_clean", toks.dropLast(1).count { it.stray == '-' }.toDouble())
    if (la >= 0 && toks.withIndex().any { (k, p) -> k + 1 < toks.size && p.stray == '-' && p.w1 == la && toks[k + 1].w0 == la + 1 }) m.add("pairs_la")
}

/** Levenshtein distance over words (apostrophes ignored). */
fun wordEdits(a: List<String>, b: List<String>): Int {
    val x = a.map { Eval.norm(it) }; val y = b.map { Eval.norm(it) }
    var prev = IntArray(y.size + 1) { it }
    for (i in 1..x.size) {
        val cur = IntArray(y.size + 1); cur[0] = i
        for (j in 1..y.size) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
        prev = cur
    }
    return prev[y.size]
}

/**
 * Two real words whose letters together are also a word ("a way" / "away"): put into the simulated text as typed on purpose, so that every join of
 * them is a false join. Generic examples: articles and prepositions before a word, words people write both ways, phrasal verbs and their nouns.
 */
object JoinLookalikes {
    val PAIRS: List<String> = listOf("a way", "a lot", "a part", "a head", "a long", "a cross", "a round", "a side", "a bout", "a mount", "a gain", "a go",
        "a live", "a lone", "a ware", "a wake", "in to", "on to", "any one", "every one", "every day", "some one", "some time", "some times", "no one",
        "can not", "may be", "all ready", "all together", "any way", "any more", "in deed", "for ever", "with in", "with out", "be come", "be fore",
        "to day", "to night", "her self", "my self", "out side", "in side", "over all", "up on", "an other", "what ever", "when ever", "some how",
        "back up", "set up", "log in", "work out", "check in", "pick up", "break down", "sign up", "turn over", "make up", "hand out", "in put",
        "out put", "short cut", "good bye", "week end", "home work", "high way", "air port", "no thing", "be low", "be long", "to gether", "on line",
        "be cause", "at tend", "out come", "in come", "over look", "under stand", "can did", "for give", "for got", "car pet", "not ice", "a broad")
}
