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
    val extra = a["extra"]?.let { f -> File(f).readLines().mapNotNull { l -> val t = l.split('\t'); if (t.size >= 2) t[0] to t[1].toInt() else null } } ?: emptyList()
    val merged = PhoneLexicon.merge(raw, emptyList(), acronymRule = !old, chat = !old, extra = extra)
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
    val tp = TouchOpts(a); val touchSums = ex.modelSums(ref)
    val truth = tp.typist(geometry, touchSums)   // the simulated typist (tail=, spread=)
    val dtruth = tp.decoder(truth, geometry, touchSums)   // the decoders' model of them (dtail=)
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "150000").toInt(), 0.02)
    val chars = charModel(a, lex, dataDir)
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    val moves = textStats("$dataDir/train.txt", 50000).let { (l, d) -> MoveModel.fromCounters(ex::counter, l, d) }
    val lm: LanguageModel = a["asset"]?.let { AssetLm(NgramAsset.read(File(it).readBytes()), lex, chars) } ?: UnigramLm(lex, chars)
    // the live decoder's options (LiveParams, shared with LiveDecoder: the channel, the short margins and the chat bonus included); the keys below override single ones for a sweep
    val dec = Decoder(lex, dtruth, lm, LiveParams.decoderParams(ngram = a["asset"] != null, moves = moves, channel = if (a["channel"] == "0") null else SpellingChannel.DEFAULT).also { p ->
        a["alpha"]?.let { p.alpha = it.toDouble() }; a["margin"]?.let { p.margin = it.toDouble() }
        a["ushort"]?.let { p.shortUnknownBonus = it.toDouble() }; a["ushortlen"]?.let { p.shortUnknownMaxLen = it.toInt() }; a["oovmargin"]?.let { p.unknownMargin = it.toDouble() }
        if (a["spell"] != null || a["ieei"] != null) p.spelling = SpellingModel.default((a["spell"] ?: LiveParams.SPELLING_RATE.toString()).toDouble(), (a["ieei"] ?: SpellingModel.DEFAULT_IE_EI.toString()).toDouble())
    })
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

/** The tokens of the training text that are not lexicon words, with their counts (names, slang, product names, typos of the cleared corpora). */
fun corpusTypes(trainPath: String, lex: Lexicon): Map<String, Int> {
    val c = HashMap<String, Int>()
    File(trainPath).useLines { ls -> for (l in ls) for (w in l.split(' ')) if (w.isNotEmpty() && lex.indexOf(w) < 0) c.merge(w, 1, Int::plus) }
    return c
}

/** The character model of a run: key chars=lex (as before), lex4 (four-gram), lexcorp (also the corpus' out-of-lexicon types), lexcorp4; charw scales its log probability. */
fun charModel(a: Map<String, String>, lex: Lexicon, dataDir: String): CharModel {
    val v = a["chars"] ?: "lex"
    val extra = if (v.startsWith("lexcorp")) corpusTypes("$dataDir/train.txt", lex).filter { (w, n) -> n >= (a["charmin"] ?: "1").toInt() && w.all { it in 'a'..'z' || it == '\'' } }.keys.map { it to 1.0 } else emptyList()
    return CharModel(lex.words, (a["charw"] ?: "1.0").toDouble(), if (v.endsWith("4")) 4 else 3, extra)
}

/**
 * `EvalMain buildextra data=DIR min=N out=FILE`: words that are frequent in the training text (the cleared corpora, never GoEmotions) and missing from DIR/lexicon.tsv:
 * word TAB frequency on the dictionary's scale, f = 222 + ln(count / count of "the") / 0.055 (at least 60), a-z with one inner apostrophe at most, two letters or more.
 */
fun buildExtra(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dir = a["data"] ?: error("data=DIR")
    val lex = Lexicon.load("$dir/lexicon.tsv", 150000, 0.02)
    val c = HashMap<String, Int>(); var the = 1
    File("$dir/train.txt").useLines { ls -> for (l in ls) for (w in l.split(' ')) if (w.isNotEmpty()) c.merge(w, 1, Int::plus) }
    the = c["the"] ?: 1
    val min = (a["min"] ?: "20").toInt()
    val out = c.entries.filter { it.value >= min && lex.indexOf(it.key) < 0 && it.key.length >= 2 && PhoneLexicon.accept(it.key) == it.key }
        .sortedByDescending { it.value }.map { it.key to maxOf(60, Math.round(222 + Math.log(it.value.toDouble() / the) / UserWords.SLOPE).toInt()) }
    File(a["out"] ?: error("out=FILE")).bufferedWriter().use { w -> for ((k, f) in out) w.write("$k\t$f\n") }
    println("extra words: ${out.size} (count >= $min, of ${c.size} types), frequency range ${out.minOfOrNull { it.second }}..${out.maxOfOrNull { it.second }}, file ${out.sumOf { it.first.length + 5 }} bytes")
}

/**
 * `EvalMain touchcurve export=PATH`: how much the touch term prefers the key a tap was aimed at over its neighbor as the tap moves from the center of the aimed key
 * (shifted by the personal offset) toward the neighbor's center: log density under the aimed key minus under the neighbor, in nats, for horizontal neighbors.
 */
fun touchCurve(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile(); val geometry = ref.geometry()
    val truth = TouchOpts(a).typist(geometry, ex.modelSums(ref))
    val pairs = listOf("s" to "d", "d" to "f", "f" to "g", "g" to "h", "h" to "j", "j" to "k", "e" to "r", "r" to "t", "u" to "i", "o" to "p", "n" to "m", "c" to "v")
    val ds = listOf(0.0, 0.25, 0.5, 0.75, 1.0)
    println("tap moved from the aimed key's (shifted) centre toward the neighbour, in key widths: " + ds.joinToString("  ") { "%.2f".format(it) } + "   (mean over %d horizontal pairs)".format(pairs.size))
    val sums = DoubleArray(ds.size)
    for ((p, q) in pairs) {
        val ca = truth.shiftedCentre(p[0].code); val cb = truth.shiftedCentre(q[0].code)
        val dist = Math.hypot(cb[0] - ca[0], cb[1] - ca[1])
        for ((i, d) in ds.withIndex()) {
            val x = ca[0] + (cb[0] - ca[0]) / dist * d * geometry.pitch
            val y = ca[1] + (cb[1] - ca[1]) / dist * d * geometry.pitch
            sums[i] += truth.logDensity(p[0].code, x, y) - truth.logDensity(q[0].code, x, y)
        }
    }
    println("log density(aimed) - log density(neighbour), nats: " + sums.joinToString("  ") { "%+.2f".format(it / pairs.size) } + "   (the decoder multiplies by alpha 1.6; margin 3.5)")
}

/**
 * `EvalMain buildchars data=DIR min=N out=FILE`: the strings the character model learns from besides the lexicon: tokens of the training text (the cleared corpora, never GoEmotions)
 * with at least N occurrences that are not words of DIR/lexicon.tsv (names, slang, product names, jargon, frequent typos), a-z with one inner apostrophe at most, one per line.
 */
fun buildChars(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dir = a["data"] ?: error("data=DIR")
    val lex = Lexicon.load("$dir/lexicon.tsv", 150000, 0.02)
    val min = (a["min"] ?: "2").toInt()
    val words = corpusTypes("$dir/train.txt", lex).filter { (w, n) -> n >= min && PhoneLexicon.accept(w) == w }.keys.sorted()
    File(a["out"] ?: error("out=FILE")).writeText(words.joinToString("\n", postfix = "\n"))
    println("character model extras: ${words.size} strings (count >= $min), ${words.sumOf { it.length + 1 }} bytes")
}
