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
    val truth = TouchModel.fit(geometry, ex.modelSums(ref), FitOptions(tailWeight = 0.04, tailScale = 3.0, covScale = 0.9))
    val lex = Lexicon.load("$dataDir/lexicon.tsv", 100000, 0.02)
    val chars = CharModel(lex.words)
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    val all = readPairs(a["pairs"] ?: error("pairs=FILE"))
    val partIdx = if ((a["part"] ?: "B") == "A") 0 else 1
    val pairs = all.filterIndexed { i, _ -> i % 2 == partIdx }.filter { (t, r) -> r in lex && t !in lex }.distinct()
    val moves = MoveModel.fromCounters(ex::counter, 4.3, 0.3)
    val rnd = Random((a["seed"] ?: "5").toLong())
    class Sys(val label: String, val run: (DoubleArray, DoubleArray, List<String>) -> String)
    val plain1 = PlainCorrector(lex, 1); val plain2 = PlainCorrector(lex, 2)
    val systems = ArrayList<Sys>()
    systems += Sys("plain edit distance 1") { x, y, _ -> plain1.correct(Literal.printed(geometry, x, y))[0] }
    systems += Sys("plain edit distance 2") { x, y, _ -> plain2.correct(Literal.printed(geometry, x, y))[0] }
    val rates = (a["rates"] ?: "0,0.01,0.03,0.1").split(',').map { it.toDouble() }
    val lmNames = (a["lm"] ?: "uni").split(',')
    val train = a["train"] ?: "$dataDir/train.txt"
    for (lmName in lmNames) for (rate in rates) {
        val lm: LanguageModel = when {
            lmName == "uni" -> UnigramLm(lex, chars)
            lmName == "sim" -> NgramLm(lex, chars).also { it.train(train) }
            lmName.startsWith("asset:") -> AssetLm(NgramAsset.read(File(lmName.substring(6)).readBytes()), lex, chars)
            else -> error("lm=$lmName")
        }
        val d = Decoder(lex, truth, lm, DecoderParams(alpha = (a["alpha"] ?: "1.6").toDouble(), margin = (a["margin"] ?: "3.0").toDouble(), apostropheMargin = (a["apos"] ?: "3.0").toDouble(), beam = 32, moves = moves,
            spelling = if (rate > 0) SpellingModel.default(rate) else null))
        systems += Sys("decoder %s, spelling rate %.2f".format(lmName.substringAfterLast('/'), rate)) { x, y, ctx -> d.decode(x, y, ctx).output }
    }
    // the context of each misspelling: the words before the right word in a sentence of the held-out text that contains it (none: a sentence start)
    val byWord = HashMap<String, MutableList<List<String>>>()
    File("$dataDir/${a["split"] ?: "test"}.txt").useLines { ls -> for (l in ls) { val ws = l.split(' '); if (ws.size in 4..14) for ((k, w) in ws.withIndex()) { val lst = byWord.getOrPut(w) { ArrayList() }; if (lst.size < 5) lst.add(ws.subList(maxOf(0, k - 2), k)) } } }
    val contexts = pairs.map { (_, r) -> byWord[r]?.let { it[rnd.nextInt(it.size)] } ?: emptyList() }
    println("held-out misspellings: ${pairs.size} (part ${a["part"] ?: "B"}); right word in the lexicon, misspelling not")
    for (clean in listOf(true, false)) {
        val taps = pairs.map { (t, _) -> sim.typeLetters(t, rnd, clean) }
        println(if (clean) "-- clean taps (on the key centres)" else "-- with the user's motor noise")
        for (s in systems) {
            var fixed = 0; var kept = 0
            val t0 = System.nanoTime()
            for ((i, p) in pairs.withIndex()) { val out = s.run(taps[i].first, taps[i].second, contexts[i]); if (out == p.second) fixed++ else if (out == p.first) kept++ }
            val ms = (System.nanoTime() - t0) / 1e6 / pairs.size
            println("%-36s corrected to the right word %5.1f%%   kept as typed %5.1f%%   other %5.1f%%   %.3f ms".format(
                s.label, 100.0 * fixed / pairs.size, 100.0 * kept / pairs.size, 100.0 * (pairs.size - fixed - kept) / pairs.size, ms))
        }
    }
}
