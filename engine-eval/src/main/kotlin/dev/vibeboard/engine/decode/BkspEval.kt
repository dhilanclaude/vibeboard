// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/**
 * A Backspace tap read as a missed letter (docs/engine-decoder.md, section "A Backspace tap read as a missed letter"): simulated typing of public text with
 * two kinds of Backspace taps inside words, decided by the decoder with the phone's live parameters, without the readings (`off`) and with them at each prior
 * of `p=` (live):
 *
 * - `miss`: a tap aimed at a letter lands in Backspace's cell (the typist's touch model; the tap is drawn from the aimed letter's model until it does), deletes
 *   the letter before it, and the typist goes on without noticing. A word gets one at rate `inject`, at a letter chosen in proportion to that letter's
 *   probability of landing in Backspace's cell (the third letter of the word or later: the deleted letter is not the first). The natural rate, the sum of
 *   those probabilities over the words, is reported (`nat_per_word`) so that the counts can be scaled to it.
 * - `fix` (the control): the deliberate pattern "wrong letter, Backspace, right letter" at rate `fix` per word: before an intended letter (not the first),
 *   a tap aimed at one of its neighbors (drawn until it lands on another letter), then a Backspace tap drawn from Backspace's own touch model, then the
 *   intended letter.
 *
 * `EvalMain bksp data=DIR words=N seed=S inject=R fix=R p=P1,P2,.. [export=PATH] [split=test] [context=1]`
 * Output: `BKSP\tlabel\tkey=value;...` (additive over shards), and up to 30 `BX` lines per shard (event class, intended, typed, off, on) for reading.
 */
fun bkspEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR needed")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val words = (a["words"] ?: "5000").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val statusFile = System.getenv("JOB_STATUS")
    fun status(s: String) { if (statusFile != null) File(statusFile).writeText(s + "\n") }
    val ref = ex.referenceProfile()
    val geometry = ref.geometry()
    val truth = TouchModel.fit(geometry, ex.modelSums(ref), FitOptions(tailWeight = 0.04, tailScale = 3.0, covScale = (a["spread"] ?: "0.9").toDouble()))
    require(truth.covers(BkspTap.CODE)) { "the layout has no Backspace key" }
    status("loading")
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "150000").toInt(), 0.02)
    val chars = charModel(a, lex, dataDir)
    val lm: LanguageModel = if ((a["lm"] ?: "ngram") == "ngram") NgramLm(lex, chars).also { it.train("$dataDir/train.txt") } else UnigramLm(lex, chars)
    val (avgLetters, avgDoubles) = textStats("$dataDir/train.txt", 50000)
    val moves = MoveModel.fromCounters(ex::counter, avgLetters, avgDoubles)
    val rates = SimRates.fromCounters(ex::counter)
    val pool = OolPool.fromTrain("$dataDir/train.txt", lex)
    val text = Eval.loadText("$dataDir/${a["split"] ?: "test"}.txt", lex, pool, words, seed, (a["ool"] ?: "0.025").toDouble())
    val sim = Simulator(geometry, truth, rates, lex)
    val inject = (a["inject"] ?: "0.05").toDouble(); val fixRate = (a["fix"] ?: "0.15").toDouble()
    // more controls: an extra letter at the word's end deleted before the word ends (`trim`), and the deliberate pattern with the Backspace tap within 0.2 pitch of
    // Backspace's top edge (under l) or left edge (beside m), the worst place a deliberate tap can land (`edge`)
    val trimRate = (a["trim"] ?: "0").toDouble(); val edgeRate = (a["edge"] ?: "0").toDouble()
    // the phone's live parameters (LiveDecoder, with the n-gram and the spelling channel)
    fun params(pb: Double) = DecoderParams(alpha = 1.6, margin = 3.5, apostropheMargin = 2.0, beam = 32, moves = moves, spelling = SpellingModel.default(0.03),
        channel = if (a["channel"] == "0") null else SpellingChannel.DEFAULT,
        shortUnknownBonus = 2.5, shortUnknownMaxLen = 3, unknownMargin = 2.0, shortMargins = doubleArrayOf(0.0, 2.5, 1.0), chatLetterBonus = 4.0,
        pOmitHyphen = 0.2, pBkspLetter = pb, bkspLive = true, bkspReach = (a["reach"] ?: "1.0").toDouble())
    val off = Decoder(lex, truth, lm, params(0.0))
    val priors = (a["p"] ?: "0.005").split(',').map { it.toDouble() }
    val ons = priors.map { it to Decoder(lex, truth, lm, params(it)) }
    val m = HashMap<String, Metrics>().apply { put("off", Metrics()); for ((pb, _) in ons) put("p$pb", Metrics()) }
    val pb0 = geometry.byCode[BkspTap.CODE]!!
    fun inBksp(x: Double, y: Double) = Math.abs(x - pb0.cx) <= pb0.w / 2 && Math.abs(y - pb0.cy) <= pb0.h / 2
    // each letter's probability of landing in Backspace's cell (Monte Carlo on the truth model)
    val mcRnd = Random(seed * 101 + 7)
    val massIn = DoubleArray(26) { k -> var n = 0; val trials = 40000; repeat(trials) { val q = truth.sample('a'.code + k, mcRnd); if (inBksp(q[0], q[1])) n++ }; (n.toDouble() / trials).let { if (it < (a["massfloor"] ?: "2e-4").toDouble()) 0.0 else it } }
    val rnd = Random(seed * 7919 + 17)
    var done = 0; var lastSt = 0L; var natural = 0.0; var bx = 0
    fun printed(x: Double, y: Double) = geometry.printedAlnum(x, y).code
    for (sent in text.sentences) {
        for ((wi, word) in sent.withIndex()) {
            done++
            val aims = word.filter { it in 'a'..'z' }.map { it.code }
            if (aims.size < 2) continue
            for (i in 2 until aims.size) natural += massIn[aims[i] - 'a'.code]
            val u = rnd.nextDouble()
            val kind = when { u < inject -> "miss"; u < inject + fixRate -> "fix"; u < inject + fixRate + trimRate -> "trim"; u < inject + fixRate + trimRate + edgeRate -> "edge"; else -> continue }
            val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            fun tap(code: Int): DoubleArray { var q = truth.sample(code, rnd); var r = 0; while (r < 5 && geometry.printedKey(q[0], q[1]).let { !it.isLetter }) { q = truth.sample(code, rnd); r++ }; return q }
            val bt: BkspTap
            if (kind == "miss") {
                val w = DoubleArray(aims.size) { if (it >= 2) massIn[aims[it] - 'a'.code] else 0.0 }
                val tot = w.sum()
                if (tot <= 0.0) { m["off"]!!.add("miss_noteligible"); continue }
                var v = rnd.nextDouble() * tot; var i = 2
                while (i < aims.size - 1 && v >= w[i]) { v -= w[i]; i++ }
                var q: DoubleArray? = null
                for (t in 0 until 200000) { val s = truth.sample(aims[i], rnd); if (inBksp(s[0], s[1])) { q = s; break } }
                if (q == null) { m["off"]!!.add("miss_nodraw"); continue }
                val taps = aims.map { tap(it) }.toMutableList()
                val del = taps[i - 1]
                for (j in aims.indices) if (j != i - 1 && j != i) { xs += taps[j][0]; ys += taps[j][1] }
                bt = BkspTap(i - 1, del[0], del[1], printed(del[0], del[1]), q[0], q[1])
            } else if (kind == "trim") {
                val last = aims.last()
                val nb = geometry.byCode[last]!!.let { kj -> ('a'..'z').filter { c -> c.code != last && geometry.byCode[c.code]!!.let { k ->
                    Math.abs(k.cx - kj.cx) < 1.6 * geometry.pitch && Math.abs(k.cy - kj.cy) < 1.2 * kj.h } } }
                val wt = tap(nb[rnd.nextInt(nb.size)].code)
                var b = truth.sample(BkspTap.CODE, rnd); var r = 0
                while (r < 20 && !inBksp(b[0], b[1])) { b = truth.sample(BkspTap.CODE, rnd); r++ }
                for (k in aims.indices) { val q = tap(aims[k]); xs += q[0]; ys += q[1] }
                bt = BkspTap(aims.size, wt[0], wt[1], printed(wt[0], wt[1]), b[0], b[1])
            } else {
                val j = 1 + rnd.nextInt(aims.size - 1)
                val nb = geometry.byCode[aims[j]]!!.let { kj -> ('a'..'z').filter { c -> c.code != aims[j] && geometry.byCode[c.code]!!.let { k ->
                    Math.abs(k.cx - kj.cx) < 1.6 * geometry.pitch && Math.abs(k.cy - kj.cy) < 1.2 * kj.h } } }
                val wrongAim = nb[rnd.nextInt(nb.size)].code
                var wt = tap(wrongAim); var r = 0
                while (r < 20 && printed(wt[0], wt[1]) == aims[j]) { wt = tap(wrongAim); r++ }
                var b = truth.sample(BkspTap.CODE, rnd); r = 0
                while (r < 20 && !inBksp(b[0], b[1])) { b = truth.sample(BkspTap.CODE, rnd); r++ }
                if (kind == "edge") { val top = rnd.nextBoolean(); val p0 = geometry.pitch
                    b = if (top) doubleArrayOf(pb0.cx - pb0.w / 2 + rnd.nextDouble() * pb0.w * 2 / 3, pb0.cy - pb0.h / 2 + rnd.nextDouble() * 0.2 * p0)
                        else doubleArrayOf(pb0.cx - pb0.w / 2 + rnd.nextDouble() * 0.2 * p0, pb0.cy - pb0.h / 2 + rnd.nextDouble() * pb0.h) }
                for (k in aims.indices) { val q = tap(aims[k]); xs += q[0]; ys += q[1] }
                bt = BkspTap(j, wt[0], wt[1], printed(wt[0], wt[1]), b[0], b[1])
            }
            val x = xs.toDoubleArray(); val y = ys.toDoubleArray()
            if (x.isEmpty()) continue
            val ctx = if (a["context"] == "0") emptyList() else sent.subList(maxOf(0, wi - 2), wi).map { it.lowercase() }
            val intended = Eval.norm(word)
            val r0 = off.decode(x, y, ctx)
            val ok0 = Eval.norm(r0.output) == intended
            val mo = m["off"]!!
            mo.add("${kind}_n"); if (ok0) mo.add("${kind}_ok")
            if (Eval.norm(r0.literal) == intended) mo.add("${kind}_lit_ok")
            for ((pb, dec) in ons) {
                val r = dec.decode(x, y, ctx, bksp = listOf(bt))
                val ok = Eval.norm(r.output) == intended
                val mm = m["p$pb"]!!
                mm.add("${kind}_n"); if (ok) mm.add("${kind}_ok")
                if (ok && !ok0) mm.add("${kind}_gained"); if (!ok && ok0) mm.add("${kind}_damaged")
                val info = r.bksp
                if (info != null) {
                    if (info.inReach > 0) mm.add("${kind}_reach")
                    if (info.wins) { mm.add("${kind}_wins"); if (ok) mm.add("${kind}_wins_ok") }
                    if (info.best != null) mm.add("${kind}_lead_" + leadBin(info.lead))
                }
                if (bx < 40 && (ok != ok0 || (kind == "miss" && !ok)) && pb == priors.first()) { bx++; println("BX\t$kind\t$intended\t${r0.literal}\t${r0.output}\t${r.output}\t" + String.format("%.1f", info?.lead ?: Double.NaN) + "\t" + (info?.best?.text ?: "-")) }
                if (kind == "miss") { val aimed = word.filter { it in 'a'..'z' }.getOrNull(bt.pos + 1) ?: '?'; mm.add("miss_aim_$aimed" + (if (ok) "_ok" else "_bad")) }
            }
        }
        val now = System.currentTimeMillis()
        if (now - lastSt > 5000) { status("bksp words $done of $words"); lastSt = now }
    }
    m["off"]!!.add("words", done.toDouble()); m["off"]!!.add("nat_mass", natural)
    for (k in 0 until 26) if (massIn[k] > 0) m["off"]!!.add("mass_" + ('a' + k), massIn[k])
    for ((label, mm) in m) println("BKSP\t$label\t" + mm.v.entries.joinToString(";") { "${it.key}=${it.value}" })
    status("bksp done $done")
}

private fun leadBin(v: Double): String = when {
    v < -20 -> "m20"; v < -10 -> "m10"; v < -5 -> "m5"; v < -2 -> "m2"; v < 0 -> "m0"; v < 2 -> "p2"; v < 5 -> "p5"; v < 10 -> "p10"; else -> "p10up"
}
