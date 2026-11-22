// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File

/**
 * `EvalMain buildasset corpus=FILE[,FILE] out=FILE [vocab=30000] [order=3] [minbi=2] [mintri=2]`: counts the word pairs and triples of a corpus (one sentence
 * per line, lower-case words separated by spaces; sentence starts are contexts) and writes a [NgramAsset]. The vocabulary is the corpus' own most frequent
 * words (at least two occurrences, at most `vocab`), not any lexicon's: a lexicon is matched by string when the asset is used. Prints the size.
 */
fun buildAsset(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val files = (a["corpus"] ?: error("corpus=FILE")).split(',')
    val out = a["out"] ?: error("out=FILE")
    val vocabMax = (a["vocab"] ?: "30000").toInt().coerceAtMost(65000)
    val order = (a["order"] ?: "3").toInt()
    val minBi = (a["minbi"] ?: "2").toInt(); val minTri = (a["mintri"] ?: "2").toInt()
    val freq = HashMap<String, Int>()
    for (f in files) File(f).useLines { ls -> for (l in ls) for (w in l.split(' ')) if (w.isNotEmpty()) freq.merge(w, 1, Int::plus) }
    val words = freq.entries.filter { it.value >= 2 }.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(vocabMax - 1).map { it.key }
    val id = HashMap<String, Int>(words.size * 2); words.forEachIndexed { i, w -> id[w] = i + 1 }
    val v = words.size + 1; val bos = v
    val bi = HashMap<Long, Int>(); val tri = HashMap<Long, Int>()
    val biTot = LongArray(v + 1); val biDist = IntArray(v + 1)
    val triTot = HashMap<Int, Long>(); val triDist = HashMap<Int, Int>()
    for (f in files) File(f).useLines { ls ->
        for (l in ls) {
            var pa = bos; var pb = bos
            for (w in l.split(' ')) {
                if (w.isEmpty()) continue
                val c = id[w] ?: 0
                val kb = (pb.toLong() shl 16) or c.toLong()
                if (bi.merge(kb, 1, Int::plus) == 1) biDist[pb]++
                biTot[pb]++
                if (order >= 3) {
                    val kt = (pa.toLong() shl 32) or kb
                    val ctx = (pa shl 16) or pb
                    if (tri.merge(kt, 1, Int::plus) == 1) triDist.merge(ctx, 1, Int::plus)
                    triTot.merge(ctx, 1L, Long::plus)
                }
                pa = pb; pb = c
            }
        }
    }
    val biRows = ArrayList<LongArray>(); val biEntries = ArrayList<IntArray>()
    val byCtx = Array(v + 1) { ArrayList<Int>() }
    for ((k, n) in bi) if (n >= minBi) { val ctx = (k ushr 16).toInt(); byCtx[ctx].add(((k and 0xffff).toInt() shl 16) or 0); byCtx[ctx].add(n) }
    for (ctx in 0..v) {
        val l = byCtx[ctx]; val pairs = ArrayList<IntArray>()
        var i = 0; while (i < l.size) { pairs.add(intArrayOf(l[i] ushr 16, l[i + 1])); i += 2 }
        pairs.sortBy { it[0] }
        biRows.add(longArrayOf(biTot[ctx], biDist[ctx].toLong()))
        biEntries.add(IntArray(pairs.size * 2) { pairs[it / 2][it % 2] })
    }
    val triKeys = ArrayList<Int>(); val triRows = ArrayList<LongArray>(); val triEntries = ArrayList<IntArray>()
    if (order >= 3) {
        val byTri = HashMap<Int, ArrayList<IntArray>>()
        for ((k, n) in tri) if (n >= minTri) byTri.getOrPut((k ushr 16).toInt()) { ArrayList() }.add(intArrayOf((k and 0xffff).toInt(), n))
        for (ctx in byTri.keys.sorted()) {
            val l = byTri[ctx]!!; l.sortBy { it[0] }
            triKeys.add(ctx); triRows.add(longArrayOf(triTot[ctx]!!, triDist[ctx]!!.toLong()))
            triEntries.add(IntArray(l.size * 2) { l[it / 2][it % 2] })
        }
    }
    File(out).outputStream().buffered().use { NgramAsset.write(it, order, words, 0.75f, biRows, biEntries, triKeys.toIntArray(), triRows, triEntries) }
    println("asset %s: order %d, %d words, %d bigrams, %d trigrams, %.2f MB".format(out, order, words.size, biEntries.sumOf { it.size / 2 }, triEntries.sumOf { it.size / 2 }, File(out).length() / 1e6))
}

/** `EvalMain assetbench asset=FILE data=DIR`: load time, heap, and lookup time per token of an asset against the 100,000-word lexicon. */
fun assetBench(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val lex = Lexicon.load("${a["data"]}/lexicon.tsv", 100000, 0.02)
    val chars = CharModel(lex.words)
    fun used(): Long { repeat(3) { System.gc() }; return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory() }
    val before = used()
    val t0 = System.nanoTime()
    val asset = NgramAsset.read(File(a["asset"]!!).readBytes())
    val t1 = System.nanoTime()
    val lm = AssetLm(asset, lex, chars)
    val t2 = System.nanoTime()
    val heap = used() - before
    val rnd = java.util.Random(3)
    val ctxs = List(2000) { listOf(lex.words[rnd.nextInt(2000)], lex.words[rnd.nextInt(2000)]) }
    val cands = List(2000) { List(20) { lex.words[rnd.nextInt(20000)] } }
    repeat(3) { for (i in ctxs.indices) lm.score(ctxs[i], cands[i]) }
    val t3 = System.nanoTime()
    repeat(5) { for (i in ctxs.indices) lm.score(ctxs[i], cands[i]) }
    val ms = (System.nanoTime() - t3) / 1e6 / (5 * ctxs.size)
    println("load: read+parse %.0f ms, match to the lexicon %.0f ms; heap about %.1f MB (file %.2f MB); %.4f ms per token (20 candidates)".format(
        (t1 - t0) / 1e6, (t2 - t1) / 1e6, heap / 1e6, File(a["asset"]!!).length() / 1e6, ms))
}

/**
 * `EvalMain lmeval data=DIR file=SENTENCES lms=uni,sim,asset:PATH,...`: mean log probability (nats) of the true word given the two true previous words
 * of every token of a held-out text, and the perplexity, for each language model; over all tokens and over the tokens of the lexicon only.
 */
fun lmEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"]!!
    val lex = Lexicon.load("$dataDir/lexicon.tsv", 100000, 0.02)
    val chars = CharModel(lex.words)
    val sents = File(a["file"]!!).readLines().map { it.split(' ').filter { w -> w.isNotEmpty() } }.filter { it.isNotEmpty() }
    for (name in a["lms"]!!.split(',')) {
        val lm: LanguageModel = when {
            name == "uni" -> UnigramLm(lex, chars)
            name == "sim" -> NgramLm(lex, chars).also { it.train("$dataDir/train.txt") }
            name.startsWith("asset:") -> AssetLm(NgramAsset.read(File(name.substring(6)).readBytes()), lex, chars)
            else -> error("lm=$name")
        }
        var all = 0.0; var nAll = 0L; var inLex = 0.0; var nIn = 0L
        for (s in sents) for ((i, w) in s.withIndex()) {
            val lp = lm.score(s.subList(maxOf(0, i - 2), i), listOf(w))[0]
            all += lp; nAll++
            if (w in lex) { inLex += lp; nIn++ }
        }
        println("%-52s tokens %d: mean log P %.3f (perplexity %.0f); tokens in the lexicon (%.1f%%): mean %.3f (perplexity %.0f)".format(
            name.substringAfterLast('/'), nAll, all / nAll, Math.exp(-all / nAll), 100.0 * nIn / nAll, inLex / nIn, Math.exp(-inLex / nIn)))
    }
}
