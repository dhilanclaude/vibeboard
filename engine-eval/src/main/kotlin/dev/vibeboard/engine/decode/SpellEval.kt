// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/** Classifies the edits between a right word and a misspelling of it (restricted Damerau-Levenshtein, at most two edits). */
object SpellingOps {
    private fun vowel(c: Char) = c in "aeiou"

    fun classify(correct: String, typo: String): List<String>? {
        val n = correct.length; val m = typo.length
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) for (j in 1..m) {
            var v = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (correct[i - 1] == typo[j - 1]) 0 else 1)
            if (i > 1 && j > 1 && correct[i - 1] == typo[j - 2] && correct[i - 2] == typo[j - 1]) v = minOf(v, d[i - 2][j - 2] + 1)
            d[i][j] = v
        }
        if (d[n][m] > 2 || d[n][m] == 0) return null
        val ops = ArrayList<String>()
        var i = n; var j = m
        while (i > 0 || j > 0) {
            val cur = d[i][j]
            when {
                i > 0 && j > 0 && correct[i - 1] == typo[j - 1] && d[i - 1][j - 1] == cur -> { i--; j-- }
                i > 1 && j > 1 && correct[i - 1] == typo[j - 2] && correct[i - 2] == typo[j - 1] && d[i - 2][j - 2] + 1 == cur -> { ops += "swap"; i -= 2; j -= 2 }
                i > 0 && j > 0 && d[i - 1][j - 1] + 1 == cur -> { ops += if (vowel(correct[i - 1]) && vowel(typo[j - 1])) "sub_vowel" else "sub_other"; i--; j-- }
                i > 0 && d[i - 1][j] + 1 == cur -> {
                    val c = correct[i - 1]
                    ops += if ((i > 1 && correct[i - 2] == c) || (i < n && correct[i] == c)) "omit_double" else "omit_other"; i--
                }
                else -> {
                    val c = typo[j - 1]
                    ops += if ((j > 1 && typo[j - 2] == c) || (j < m && typo[j] == c)) "insert_double" else "insert_other"; j--
                }
            }
        }
        return ops
    }
}

private fun readPairs(path: String): List<Pair<String, String>> = File(path).readLines().mapNotNull { l ->
    val i = l.indexOf("->"); if (i < 1) return@mapNotNull null
    val typo = l.substring(0, i).trim().lowercase(); val right = l.substring(i + 2).split(',').first().trim().lowercase()
    if (typo.matches(Regex("[a-z]{3,}")) && right.matches(Regex("[a-z]{3,}")) && typo != right) typo to right else null
}

/** `EvalMain spellfit pairs=FILE`: operation shares of the misspellings, part A (even positions) and part B (odd positions). */
fun spellFit(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val pairs = readPairs(a["pairs"] ?: error("pairs=FILE"))
    for ((name, part) in listOf("A" to pairs.filterIndexed { i, _ -> i % 2 == 0 }, "B" to pairs.filterIndexed { i, _ -> i % 2 == 1 })) {
        val c = LinkedHashMap<String, Int>(); SpellingModel.OPS.forEach { c[it] = 0 }
        var within = 0
        for ((t, r) in part) { val ops = SpellingOps.classify(r, t) ?: continue; within++; for (o in ops) c[o] = c[o]!! + 1 }
        val tot = c.values.sum().toDouble()
        println("part $name: ${part.size} pairs, $within within two edits, ${tot.toInt()} operations: " + c.entries.joinToString(" ") { "%s %.3f".format(it.key, it.value / tot) })
    }
}

/**
 * `EvalMain spelleval data=DIR pairs=FILE [part=B] [seed=S]`: held-out real misspellings (right word in the lexicon, the misspelling not) typed with clean
 * taps and with the user's motor noise; share corrected to the right word, kept as typed, by the plain baselines and by the decoder without and with
 * the spelling channel at several rates.
 */
fun spellEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile(); val geometry = ref.geometry()
    val tp = TouchOpts(a); val touchSums = ex.modelSums(ref)
    val truth = tp.typist(geometry, touchSums)   // the simulated typist (tail=, spread=)
    val dtruth = tp.decoder(truth, geometry, touchSums)   // the decoders' model of them (dtail=)
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "100000").toInt(), 0.02)
    val chars = charModel(a, lex, dataDir)
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    val all = readPairs(a["pairs"] ?: error("pairs=FILE"))
    val partIdx = if ((a["part"] ?: "B") == "A") 0 else 1
    val pairs = all.filterIndexed { i, _ -> i % 2 == partIdx }.filter { (t, r) -> r in lex && t !in lex }.distinct()
    val moves = textStats("$dataDir/train.txt", 50000).let { (l, d) -> MoveModel.fromCounters(ex::counter, l, d) }
    val rnd = Random((a["seed"] ?: "5").toLong())
    class Sys(val label: String, val run: (DoubleArray, DoubleArray, List<String>) -> String)
    val plain1 = PlainCorrector(lex, 1); val plain2 = PlainCorrector(lex, 2)
    val systems = ArrayList<Sys>()
    systems += Sys("plain edit distance 1") { x, y, _ -> plain1.correct(Literal.printed(geometry, x, y))[0] }
    systems += Sys("plain edit distance 2") { x, y, _ -> plain2.correct(Literal.printed(geometry, x, y))[0] }
    // rates: the flat spelling model at that rate; "cR": the spelling channel (SpellingChannel) at rate R
    val rateSpecs = (a["rates"] ?: "0,0.01,0.03,0.1").split(',')
    val lmNames = (a["lm"] ?: "uni").split(',')
    val train = a["train"] ?: "$dataDir/train.txt"
    for (lmName in lmNames) for (spec in rateSpecs) {
        val chan = spec.startsWith("c")
        val rate = spec.removePrefix("c").toDouble()
        val lm: LanguageModel = when {
            lmName == "uni" -> UnigramLm(lex, chars)
            lmName == "sim" -> NgramLm(lex, chars).also { it.train(train) }
            lmName.startsWith("asset:") -> AssetLm(NgramAsset.read(File(lmName.substring(6)).readBytes()), lex, chars)
            else -> error("lm=$lmName")
        }
        val d = Decoder(lex, dtruth, lm, DecoderParams(alpha = (a["alpha"] ?: "1.6").toDouble(), margin = (a["margin"] ?: "3.0").toDouble(), apostropheMargin = (a["apos"] ?: "3.0").toDouble(), beam = 32, moves = moves, shortUnknownBonus = (a["ushort"] ?: "0").toDouble(), shortUnknownMaxLen = (a["ushortlen"] ?: "4").toInt(), unknownMargin = a["oovmargin"]?.toDouble(),
            spelling = if (rate > 0 && !chan) SpellingModel.default(rate, (a["ieei"] ?: SpellingModel.DEFAULT_IE_EI.toString()).toDouble()) else null,
            channel = if (rate > 0 && chan) SpellingChannel.fromCounts(rate) else null))
        systems += Sys("decoder %s, %s %.3f".format(lmName.substringAfterLast('/'), if (chan) "channel" else "flat", rate)) { x, y, ctx -> d.decode(x, y, ctx).output }
    }
    // the class of each misspelling: its one edit, "two edits", or "more" (SpellingOps; keyboard neighbors are counted as substitutions like any other)
    val classOf = all.associate { (t, r) -> (t to r) to (SpellingOps.classify(r, t)?.let { if (it.size == 1) it[0] else "two edits" } ?: "more") }
    // the context of each misspelling: the words before the right word in a sentence of the held-out text that contains it (none: a sentence start)
    val byWord = HashMap<String, MutableList<List<String>>>()
    val anyCtx = ArrayList<List<String>>()
    File("$dataDir/${a["split"] ?: "test"}.txt").useLines { ls -> for (l in ls) { val ws = l.split(' '); if (ws.size in 4..14) for ((k, w) in ws.withIndex()) { val lst = byWord.getOrPut(w) { ArrayList() }; if (lst.size < 5) lst.add(ws.subList(maxOf(0, k - 2), k)); if (k >= 2 && anyCtx.size < 100000) anyCtx.add(ws.subList(k - 2, k)) } } }
    val contexts = pairs.map { (_, r) -> byWord[r]?.let { it[rnd.nextInt(it.size)] } ?: anyCtx[rnd.nextInt(anyCtx.size)] }
    println("held-out misspellings: ${pairs.size} (part ${a["part"] ?: "B"}); right word in the lexicon, misspelling not")
    for (clean in listOf(true, false)) {
        val taps = pairs.map { (t, _) -> sim.typeLetters(t, rnd, clean) }
        println(if (clean) "-- clean taps (on the key centres)" else "-- with the user's motor noise")
        for (s in systems) {
            var fixed = 0; var kept = 0
            val byCls = java.util.TreeMap<String, IntArray>()
            val t0 = System.nanoTime()
            for ((i, p) in pairs.withIndex()) {
                val out = s.run(taps[i].first, taps[i].second, contexts[i]); if (out == p.second) fixed++ else if (out == p.first) kept++
                val c = byCls.getOrPut(classOf[p] ?: "more") { IntArray(2) }; c[0]++; if (out == p.second) c[1]++
            }
            val ms = (System.nanoTime() - t0) / 1e6 / pairs.size
            println("%-36s corrected to the right word %5.1f%%   kept as typed %5.1f%%   other %5.1f%%   %.3f ms".format(
                s.label, 100.0 * fixed / pairs.size, 100.0 * kept / pairs.size, 100.0 * (pairs.size - fixed - kept) / pairs.size, ms))
            println("      by class (corrected/n): " + byCls.entries.joinToString("  ") { "%s %d/%d".format(it.key, it.value[1], it.value[0]) })
        }
    }
}


/**
 * `EvalMain spelldiag data=DIR pairs=FILE asset=PATH [part=A]`: for the held-out misspellings (clean taps, in sentence context) that the unigram decoder
 * corrects and the asset decoder does not: the terms of the score of the literal and of the right word under both models.
 */
fun spellDiag(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile(); val geometry = ref.geometry()
    val tp = TouchOpts(a); val touchSums = ex.modelSums(ref)
    val truth = tp.typist(geometry, touchSums)   // the simulated typist (tail=, spread=)
    val dtruth = tp.decoder(truth, geometry, touchSums)   // the decoders' model of them (dtail=)
    val lex = Lexicon.load("$dataDir/lexicon.tsv", 100000, 0.02)
    val chars = CharModel(lex.words)
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    val partIdx = if ((a["part"] ?: "A") == "A") 0 else 1
    val pairs = readPairs(a["pairs"]!!).filterIndexed { i, _ -> i % 2 == partIdx }.filter { (t, r) -> r in lex && t !in lex }.distinct()
    val moves = textStats("$dataDir/train.txt", 50000).let { (l, d) -> MoveModel.fromCounters(ex::counter, l, d) }
    val rnd = Random(5)
    val byWord = HashMap<String, MutableList<List<String>>>()
    val anyCtx = ArrayList<List<String>>()
    File("$dataDir/${a["split"] ?: "test"}.txt").useLines { ls -> for (l in ls) { val ws = l.split(' '); if (ws.size in 4..14) for ((k, w) in ws.withIndex()) { val lst = byWord.getOrPut(w) { ArrayList() }; if (lst.size < 5) lst.add(ws.subList(maxOf(0, k - 2), k)); if (k >= 2 && anyCtx.size < 100000) anyCtx.add(ws.subList(k - 2, k)) } } }
    val contexts = pairs.map { (_, r) -> byWord[r]?.let { it[rnd.nextInt(it.size)] } ?: anyCtx[rnd.nextInt(anyCtx.size)] }
    val asset = NgramAsset.read(File(a["asset"]!!).readBytes())
    val uniLm = UnigramLm(lex, chars); val ngLm = AssetLm(asset, lex, chars)
    fun dec(lm: LanguageModel) = Decoder(lex, dtruth, lm, DecoderParams(alpha = 1.6, margin = 3.0, apostropheMargin = 2.0, beam = 32, moves = moves, spelling = SpellingModel.default(0.03)))
    val du = dec(uniLm); val dn = dec(ngLm)
    val taps = pairs.map { (t, _) -> sim.typeLetters(t, rnd, true) }
    val words = asset.words().toHashSet()
    var n = 0; var absent = 0
    val s = DoubleArray(10); var inVocab = 0; var seenCtx = 0; var ctxEmpty = 0
    var uniOnly = 0; var ngOnly = 0; var both = 0
    for ((i, p) in pairs.withIndex()) {
        val ru = du.decode(taps[i].first, taps[i].second, emptyList()); val rn = dn.decode(taps[i].first, taps[i].second, contexts[i])
        val uc = ru.output == p.second; val nc = rn.output == p.second
        if (uc && nc) both++ else if (uc) uniOnly++ else if (nc) ngOnly++
        if (!(uc && !nc)) continue
        val ulit = ru.ranked.firstOrNull { it.isLiteral }; val uright = ru.ranked.firstOrNull { it.text == p.second }
        val nlit = rn.ranked.firstOrNull { it.isLiteral }; val nright = rn.ranked.firstOrNull { it.text == p.second }
        if (ulit == null || uright == null || nlit == null || nright == null) { absent++; continue }
        n++
        s[0] += ulit.lmLogProb; s[1] += nlit.lmLogProb; s[2] += uright.lmLogProb; s[3] += nright.lmLogProb
        s[4] += uright.touchLogLik - ulit.touchLogLik                 // touch and spelling term, right word against literal: the same for both models
        s[5] += (uright.lmLogProb - ulit.lmLogProb) ; s[6] += (nright.lmLogProb - nlit.lmLogProb)
        s[7] += 1.6 * (uright.touchLogLik - ulit.touchLogLik) + (uright.lmLogProb - ulit.lmLogProb)     // margin-scale margin of right over literal, unigram
        s[8] += 1.6 * (nright.touchLogLik - nlit.touchLogLik) + (nright.lmLogProb - nlit.lmLogProb)
        if (p.second in words) inVocab++
        if (contexts[i].isEmpty()) ctxEmpty++
        s[9] += ngLm.score(contexts[i], listOf(p.second))[0] - uniLm.score(emptyList(), listOf(p.second))[0]
    }
    println("pairs ${pairs.size}: corrected by both $both, only by the unigram decoder $uniOnly, only by the n-gram decoder $ngOnly")
    println("cases the unigram corrects and the n-gram decoder does not: $n with all terms ($absent without the right word among the candidates); right word in the asset vocabulary: $inVocab; empty context: $ctxEmpty")
    if (n > 0) {
        fun m(i: Int) = s[i] / n
        println("log P_LM of the literal:    unigram %.2f   n-gram %.2f   (change %+.2f)".format(m(0), m(1), m(1) - m(0)))
        println("log P_LM of the right word: unigram %.2f   n-gram %.2f   (change %+.2f)".format(m(2), m(3), m(3) - m(2)))
        println("touch + spelling term, right word minus literal (same in both): %+.2f nats x alpha 1.6 = %+.2f".format(m(4), 1.6 * m(4)))
        println("score of the right word minus the literal (alpha 1.6, margin 3 to beat): unigram %+.2f   n-gram %+.2f".format(m(7), m(8)))
    }
}

/** `EvalMain spellshow data=DIR words=TYPO,TYPO... [ctx=w1_w2] [rates=0.03,c0.06]`: the decoder's readings of each string typed on the key centers (diagnosis). */
fun spellShow(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile(); val geometry = ref.geometry()
    val tp = TouchOpts(a); val touchSums = ex.modelSums(ref)
    val generic = a["touch"] == "generic"
    val truth = if (generic) tp.genericTypist(geometry) else tp.typist(geometry, touchSums)   // the simulated typist
    val dtruth = if (generic) tp.genericDecoder(geometry) else tp.decoder(truth, geometry, touchSums)   // the decoders' model of them (dtail=)
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "150000").toInt(), 0.02)
    val chars = charModel(a, lex, dataDir)
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    val moves = if (a["touch"] == "generic") MoveModel() else textStats("$dataDir/train.txt", 50000).let { (l, d) -> MoveModel.fromCounters(ex::counter, l, d) }
    val lm: LanguageModel = a["lm"]?.takeIf { it.startsWith("asset:") }?.let { AssetLm(NgramAsset.read(File(it.substring(6)).readBytes()), lex, chars) } ?: UnigramLm(lex, chars)
    val ctx = a["ctx"]?.split('_') ?: emptyList()
    for (spec in (a["rates"] ?: "0.03,c0.06").split(',')) {
        val chan = spec.startsWith("c"); val rate = spec.removePrefix("c").toDouble()
        val d = Decoder(lex, dtruth, lm, DecoderParams(alpha = 1.6, margin = 3.5, apostropheMargin = 2.0, beam = 32, moves = moves, shortUnknownBonus = 2.5, shortUnknownMaxLen = 3, unknownMargin = 2.0,
            spelling = if (!chan) SpellingModel.default(rate) else null, channel = if (chan) SpellingChannel.fromCounts(rate) else null))
        for (w in (a["words"] ?: "tommorow,definately").split(',')) {
            val (x, y) = sim.typeLetters(w, java.util.Random(1), true)
            val r = d.decode(x, y, ctx)
            println("$spec $w -> ${r.output}: " + r.ranked.take(4).joinToString("  ") { h -> "%s t%.2f lm%.2f s%.2f".format(h.text + (if (h.isLiteral) "*" else ""), h.touchLogLik, h.lmLogProb, h.score) })
            val rt = r.ranked.firstOrNull { !it.isLiteral }?.text
            if (rt != null) println("    edits of $rt: " + (d.editsOf(x, y, rt)?.joinToString(", ") { it.describe() + " %.2f".format(it.cost) } ?: "none"))
        }
    }
}

/**
 * `EvalMain spellspeed data=DIR [words=3000] [rate=0.3] [lm=asset:PATH]`: time per word of the decoder with the flat spelling model (0.03) and with the spelling
 * channel at [rate], on public text typed with the user's motor noise; both decode every token in turn (interleaved, after a warm-up), so load on the machine
 * falls on both alike. Prints mean, median and 95th percentile in ms.
 */
fun spellSpeed(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile(); val geometry = ref.geometry()
    val tp = TouchOpts(a); val touchSums = ex.modelSums(ref)
    val truth = tp.typist(geometry, touchSums)   // the simulated typist (tail=, spread=)
    val dtruth = tp.decoder(truth, geometry, touchSums)   // the decoders' model of them (dtail=)
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "150000").toInt(), 0.02)
    val chars = charModel(a, lex, dataDir)
    val lm: LanguageModel = a["lm"]?.takeIf { it.startsWith("asset:") }?.let { AssetLm(NgramAsset.read(File(it.substring(6)).readBytes()), lex, chars) } ?: UnigramLm(lex, chars)
    val moves = textStats("$dataDir/train.txt", 50000).let { (l, d) -> MoveModel.fromCounters(ex::counter, l, d) }
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    fun p(ch: SpellingChannel?) = DecoderParams(alpha = 1.6, margin = 3.5, apostropheMargin = 2.0, beam = 32, moves = moves, shortUnknownBonus = 2.5, shortUnknownMaxLen = 3,
        unknownMargin = 2.0, spelling = SpellingModel.default(0.03), channel = ch)
    val decs = listOf("flat 0.03" to Decoder(lex, dtruth, lm, p(null)), "channel ${a["rate"] ?: "0.3"}" to Decoder(lex, dtruth, lm, p(SpellingChannel.fromCounts((a["rate"] ?: "0.3").toDouble()))))
    val rnd = java.util.Random(7)
    val n = (a["words"] ?: "3000").toInt()
    val toks = ArrayList<SimToken>()
    File("$dataDir/test.txt").useLines { ls -> for (l in ls) { if (toks.size >= n) break; val ws = l.split(' ').filter { it.isNotEmpty() && lex.indexOf(it) >= 0 }; if (ws.size >= 3) toks += sim.type(ws, BooleanArray(ws.size), rnd) } }
    val ms = Array(decs.size) { DoubleArray(toks.size) }
    for (round in 0..1) for ((i, t) in toks.withIndex()) for ((k, d) in decs.withIndex()) {
        val t0 = System.nanoTime(); d.second.decode(t.xs, t.ys, emptyList()); val v = (System.nanoTime() - t0) / 1e6
        if (round == 1) ms[k][i] = v
    }
    for ((k, d) in decs.withIndex()) { val s = ms[k].sorted(); println("%-14s tokens %d  mean %.3f ms  median %.3f  p95 %.3f  max %.2f".format(d.first, s.size, s.average(), s[s.size / 2], s[(s.size * 95) / 100], s.last())) }
}
