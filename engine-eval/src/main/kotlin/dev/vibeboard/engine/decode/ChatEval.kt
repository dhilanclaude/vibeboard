// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/**
 * `EvalMain phonelex dict=TSV out=DIR [rules=new|old]`: the lexicon the phone builds from the keyboard's main dictionary, written as DIR/lexicon.tsv
 * (word TAB count). TSV: `word TAB frequency TAB flags` as dumped from the bundled .dict by the dev VM's dump tool; entries flagged as not words are left out
 * (the keyboard skips them too). rules=old: the lexicon before the acronym rule and the chat abbreviations ([PhoneLexicon]); new (default): as the phone builds it now.
 */
fun phoneLex(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val raw = ArrayList<Pair<String, Int>>()
    File(a["dict"] ?: error("dict=TSV")).forEachLine { l ->
        val t = l.split('\t'); if (t.size < 3) return@forEachLine
        if ((t[2].toInt() and 2) != 0) return@forEachLine
        raw += t[0] to t[1].toInt()
    }
    val old = a["rules"] == "old"
    val merged = PhoneLexicon.merge(raw, emptyList(), acronymRule = !old, chat = !old)
    val dir = File(a["out"] ?: error("out=DIR")); dir.mkdirs()
    File(dir, "lexicon.tsv").bufferedWriter().use { w -> for ((word, f) in merged) w.write("$word\t${UserWords.countOf(f)}\n") }
    println("phone lexicon (${if (old) "old rules" else "new rules"}): ${merged.size} words from ${raw.size} dictionary entries")
}

/**
 * `EvalMain abbrev data=DIR export=PATH asset=PATH [lexicon=150000] [reps=300] [seed=7] [margin=3.5] [alpha=1.6] [spell=0.03] [ieei=14.5]`:
 * (1) chat abbreviations kept: every abbreviation of [PhoneLexicon.CHAT_WORDS] plus a few more is typed `reps` times with the user's motor noise, in the context
 * of up to two words of a random held-out sentence (DIR/test.txt); of the typings whose literal is the abbreviation (typed right), the share the decoder leaves alone;
 * also with clean taps. (2) a few well-known misspellings typed cleanly, in a neutral context: what the decoder makes of them.
 */
fun abbrevEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile(); val geometry = ref.geometry()
    val truth = TouchModel.fit(geometry, ex.modelSums(ref), FitOptions(tailWeight = 0.04, tailScale = 3.0, covScale = 0.9))
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "150000").toInt(), 0.02)
    val chars = CharModel(lex.words)
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    val moves = MoveModel.fromCounters(ex::counter, 4.3, 0.3)
    val lm: LanguageModel = a["asset"]?.let { AssetLm(NgramAsset.read(File(it).readBytes()), lex, chars) } ?: UnigramLm(lex, chars)
    val dec = Decoder(lex, truth, lm, DecoderParams(alpha = (a["alpha"] ?: "1.6").toDouble(), margin = (a["margin"] ?: "3.5").toDouble(), apostropheMargin = 2.0, beam = 32, moves = moves, shortUnknownBonus = (a["ushort"] ?: "0").toDouble(), shortUnknownMaxLen = (a["ushortlen"] ?: "4").toInt(),
        spelling = SpellingModel.default((a["spell"] ?: "0.03").toDouble(), (a["ieei"] ?: SpellingModel.DEFAULT_IE_EI.toString()).toDouble())))
    val rnd = Random((a["seed"] ?: "7").toLong())
    val reps = (a["reps"] ?: "300").toInt()
    val sentences = File("$dataDir/${a["split"] ?: "test"}.txt").readLines().map { it.split(' ') }.filter { it.size >= 4 }
    fun context(): List<String> { val s = sentences[rnd.nextInt(sentences.size)]; val k = rnd.nextInt(s.size); return s.subList(maxOf(0, k - 2), k) }
    val words = (PhoneLexicon.CHAT_WORDS.map { it.first } + listOf("lmfao", "bruh", "gonna", "wanna", "gotta", "kinda", "dunno", "yeah", "nope")).distinct()
    val inLex = words.count { it in lex }
    println("chat abbreviations: ${words.size} words, ${inLex} in the lexicon (${lex.size} words)")
    for (clean in listOf(false, true)) {
        var typedRight = 0; var kept = 0
        val changed = java.util.TreeMap<String, Int>()
        val perWord = java.util.TreeMap<String, IntArray>()
        for (w in words) for (r in 0 until reps) {
            val (xs, ys) = sim.typeLetters(w, rnd, clean)
            val lit = Literal.printed(geometry, xs, ys)
            if (lit != w) continue
            typedRight++
            val out = dec.decode(xs, ys, context()).output
            val pw = perWord.getOrPut(w) { IntArray(2) }; pw[0]++
            if (out == w) { kept++; pw[1]++ } else changed.merge("$w>$out", 1, Int::plus)
        }
        println("%s taps: typed right %d, left alone %d = %.1f%%; words not always kept: %s".format(if (clean) "clean" else "noisy", typedRight, kept, 100.0 * kept / maxOf(1, typedRight),
            perWord.filter { it.value[1] < it.value[0] }.entries.joinToString(" ") { "%s %d/%d".format(it.key, it.value[1], it.value[0]) }.ifEmpty { "none" }))
        if (changed.isNotEmpty()) println("  changed to: " + changed.entries.sortedByDescending { it.value }.take(12).joinToString(" ") { "${it.key}x${it.value}" })
    }
    println("named misspellings, clean taps, no context (first: sentence start; second: after 'a'):")
    for (w in listOf("wierd", "freind", "recieve", "beleive", "teh", "adress", "definately", "seperate", "occured", "untill")) {
        val (xs, ys) = sim.typeLetters(w, rnd, true)
        println("  %-11s -> %-11s | %-11s".format(w, dec.decode(xs, ys, emptyList()).output, dec.decode(xs, ys, listOf("a")).output))
    }
}
