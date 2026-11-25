// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.TokenLp
import dev.vibeboard.engine.predict.betaFor
import dev.vibeboard.llm.NativeLlm
import java.io.File
import java.util.Random

/**
 * `EvalMain boundary-prep`, `boundary`, `boundary-sum`: does the previous message of the same writer, kept as context when a chat field was cleared by a send,
 * help the model at the start of the next message?
 *
 * boundary-prep irc=DIR out=FILE [gap=5]: from timestamped chat logs (`[HH:MM] <nick> text`, one file per day, YYYY-MM-DD.txt; public text, never part of the
 * repository) the message starts: a message whose writer's previous message came at most [gap] minutes earlier on the same day. Lines that are not `<nick> text`,
 * bot-like nicks and lines of one URL are dropped, a leading addressee ("nick: ") is removed, the text is lower-cased. Output, one line per start:
 * `split(D = January to June, T = July to December) id previous2 previous1 message` (previous2 empty unless two earlier messages lie within [gap] minutes).
 *
 * boundary prep=FILE data=DIR asset=FILE lib= model= split=T shard=I/N messages=N seed=S out=FILE: for the first three words of each message the next-word hit
 * rate of the table (the asset), the pipeline of `EvalMain predict` with only the message's own words as context (m0), with the previous message and a line
 * break in front (p1; p1b: the same with the n-gram weight chosen by the number of words the model saw), with two previous messages (p2), and with the previous
 * message and a space (p1sp), and the cascade's words wrong and false corrections of simulated noisy typing with and without the previous message.
 * Output lines carry flags and hits only, no text: `P id pos class inLexicon hasPrev2 (hit1 hit3) per system`, `C id class word typedCorrect decoderWrong wrongA wrongB falseA falseB`.
 *
 * boundary-sum FILE...: the tables.
 */
private fun kvArgs(args: List<String>) = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

private val NAMES_BD = setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "january", "february", "april", "june", "july", "september", "october", "november", "december")

private fun iFormBd(key: String): String? =
    if (key == "i" || key.startsWith("i'") && key.substring(1) in setOf("'m", "'ll", "'ve", "'d")) "I" + key.substring(1) else null

/** The keyboard's Truecase on a text that starts where the field starts (the text as the model reads it): sentence starts, after a line break, I forms. */
internal fun truecaseText(text: String): String {
    val out = StringBuilder(text.length)
    var capNext = true
    var afterEnder = false; var lastWordLength = 0; var spaceSinceEnder = false
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c.isLetter()) {
            var j = i
            while (j < text.length && (text[j].isLetter() || ((text[j] == '\'' || text[j] == '’') && j + 1 < text.length && text[j + 1].isLetter()))) j++
            val w = text.substring(i, j)
            if (afterEnder && spaceSinceEnder) capNext = true
            afterEnder = false; spaceSinceEnder = false; lastWordLength = w.length
            out.append(if (w.any { it.isUpperCase() }) w else (iFormBd(w) ?: if (capNext || w in NAMES_BD) w.replaceFirstChar { it.uppercaseChar() } else w))
            capNext = false
            i = j
            continue
        }
        if (c == '!' || c == '?' || c == '…' || (c == '.' && lastWordLength != 1)) { afterEnder = true; spaceSinceEnder = false }
        else if (c == '\n') { capNext = true; afterEnder = false }
        else if (c.isWhitespace()) { if (afterEnder) spaceSinceEnder = true }
        else if (c.isDigit()) afterEnder = false
        else if (c != '"' && c != '“' && c != '(' && c != '\'' && c != '‘' && c != '”' && c != ')') afterEnder = false
        out.append(c)
        i++
    }
    return out.toString()
}

/** would a word typed right after [text] be capitalized by the keyboard */
private fun capNextAfter(text: String) = truecaseText(text + "x").last() == 'X'

private val WORD_BD = Regex("^[^a-z']*([a-z]+(?:'[a-z]+)*)[^a-z']*$")
private fun wordOf(token: String): String? = WORD_BD.matchEntire(token)?.groupValues?.get(1)
private fun endsSentence(token: String) = token.trimEnd('"', '\'', ')', ']', '”').let { it.isNotEmpty() && it.last() in ".!?…" }
private val EMOTICON = Regex("""(?:[:;=8xX][-o^']?[)(DPpOo/\\|*$3\]\[]|<3|\^_\^|-_-|[)(DP][-^]?[:;=])$""")
/** T = ends with . ! ? (closing quotes and brackets ignored), E = ends with an emoticon, N = neither */
private fun endClass(msg: String): Char { val t = msg.trimEnd(); return when { EMOTICON.containsMatchIn(t) -> 'E'; endsSentence(t) -> 'T'; else -> 'N' } }

fun boundaryPrep(args: List<String>) {
    val a = kvArgs(args)
    val gap = (a["gap"] ?: "5").toInt()
    val dir = File(a["irc"] ?: error("irc=DIR"))
    val out = java.io.PrintWriter(File(a["out"] ?: error("out=FILE")))
    val lineRe = Regex("^\\[(\\d\\d):(\\d\\d)] <([^>]+)> (.*)$")
    val urlOnly = Regex("^\\S*://\\S+$")
    class Msg(val minute: Int, val nick: String, val text: String)
    val nStarts = IntArray(2); val classes = Array(2) { IntArray(3) }; val withP2 = IntArray(2); val words = LongArray(2)
    val writers = Array(2) { HashSet<String>() }
    var id = 0
    for (f in dir.listFiles()!!.filter { Regex("\\d{4}-\\d\\d-\\d\\d\\.txt").matches(it.name) }.sortedBy { it.name }) {
        val sp = if (f.name.substring(5, 7).toInt() <= 6) 0 else 1
        val raw = ArrayList<Msg>()
        for (l in f.readLines(Charsets.UTF_8)) {
            val m = lineRe.matchEntire(l) ?: continue
            raw.add(Msg(m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt(), m.groupValues[3].trimStart('@', '+', '%', '~', '&').lowercase(), m.groupValues[4]))
        }
        val nicks = raw.map { it.nick }.toHashSet()
        val msgs = ArrayList<Msg>()
        for (r in raw) {
            if ("bot" in r.nick) continue
            var t = r.text.replace('\t', ' ').trim()
            if (urlOnly.matches(t)) continue
            for (k in 0 until 3) { val h = t.substringBefore(' '); if (h.length > 1 && (h.last() == ':' || h.last() == ',') && h.dropLast(1).lowercase() in nicks && ' ' in t) t = t.substringAfter(' ').trim() else break }
            t = t.lowercase().replace(Regex("\\s+"), " ").trim()
            if (t.isEmpty() || urlOnly.matches(t)) continue
            msgs.add(Msg(r.minute, r.nick, t))
        }
        for ((nick, list) in msgs.groupBy { it.nick }) {
            for (k in 1 until list.size) {
                val m = list[k]; val p1 = list[k - 1]
                if (m.minute - p1.minute > gap) continue
                val p2 = if (k >= 2 && m.minute - list[k - 2].minute <= gap) list[k - 2] else null
                out.println("${if (sp == 0) "D" else "T"}\t${f.name.take(10)}-${id++}\t${p2?.text ?: ""}\t${p1.text}\t${m.text}")
                nStarts[sp]++; writers[sp].add(nick)
                classes[sp][when (endClass(p1.text)) { 'T' -> 0; 'E' -> 1; else -> 2 }]++
                if (p2 != null) withP2[sp]++
                words[sp] += m.text.count { it == ' ' } + 1
            }
        }
    }
    out.close()
    for (s in 0..1) println("${if (s == 0) "dev" else "test"}: writers ${writers[s].size} starts ${nStarts[s]} prev ends T ${classes[s][0]} E ${classes[s][1]} N ${classes[s][2]} " +
        "(N share %.1f%%, E+N share, i.e. no . ! ? at the end, %.1f%%) with two previous ${withP2[s]} mean words %.1f".format(100.0 * classes[s][2] / nStarts[s], 100.0 * (classes[s][1] + classes[s][2]) / nStarts[s], words[s].toDouble() / nStarts[s]))
}

private const val PREFIX_CHARS = 300

fun boundaryEval(args: List<String>) {
    val a = kvArgs(args)
    val dir = a["data"] ?: error("data=DIR needed")
    val lexicon = Lexicon.load("$dir/lexicon.tsv", maxWords = (a["lexicon"] ?: "150000").toInt())
    val asset = NgramAsset.read(File(a["asset"] ?: error("asset=FILE needed")).readBytes())
    val (shard, shards) = (a["shard"] ?: "0/1").split('/').map { it.toInt() }
    val maxMessages = (a["messages"] ?: "100").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val cfg = PredictConfig()
    val status = System.getenv("JOB_STATUS")

    System.load(a["lib"] ?: error("lib=libvb_llm.so needed"))
    check(NativeLlm.init("").isNotEmpty()) { "no usable CPU backend" }
    val err = NativeLlm.load(a["model"] ?: error("model=GGUF needed"), 512, (a["threads"] ?: "1").toInt())
    check(err.isEmpty()) { "model load failed: $err" }
    NativeLlm.setStrategy(1)

    fun disp(key: String, cap: Boolean): String = iFormBd(key) ?: if (cap) key.replaceFirstChar { it.uppercaseChar() } else key
    val predictors = HashMap<String, Predictor>()
    val chars = CharModel(lexicon.words)
    val lm = AssetLm(asset, lexicon, chars)
    val followers = AssetFollowers(asset)
    fun predictor(lead: String, cap: Boolean): Predictor = predictors.getOrPut("$lead|$cap") {
        val shown = Array(lexicon.size) { disp(lexicon.words[it], cap) }
        val first = IntArray(lexicon.size)
        var from = 0
        while (from < shown.size) {
            val to = minOf(shown.size, from + 20000)
            val t = NativeLlm.firstTokens(shown.copyOfRange(from, to), lead)
            System.arraycopy(t, 0, first, from, t.size); from = to
        }
        Predictor(PredictIndex(lexicon, first, perToken = cfg.perToken), lm, followers, cfg) { disp(it, cap) }
    }
    for ((l, c) in listOf("" to true, " " to false, " " to true)) predictor(l, c)

    val split = (a["split"] ?: "T")
    class Row(val id: String, val p2: String, val p1: String, val m: String)
    val rows = File(a["prep"] ?: error("prep=FILE")).readLines().map { it.split('\t') }.filter { it.size == 5 && it[0] == split }.map { Row(it[1], it[2], it[3], it[4]) }
    val rnd = Random(seed + shard)
    val mine = rows.indices.filter { it % shards == shard }.shuffled(rnd).take(maxMessages)

    fun clip(prefix: String): String {   // the last PREFIX_CHARS characters of the context before the message, cut at a word boundary
        if (prefix.length <= PREFIX_CHARS) return prefix
        val cut = prefix.substring(prefix.length - PREFIX_CHARS)
        val k = cut.indexOfFirst { it == ' ' || it == '\n' }
        return if (k < 0) cut else cut.substring(k + 1)
    }
    /** the text the model reads: [pre] (what the field held before, with its separator) then the message so far, truecased as a whole; [sofar] ends with a space unless empty */
    fun contextText(pre: String, sofar: String): String {
        val full = truecaseText(pre + sofar)
        return clip(full.substring(0, pre.length)) + full.substring(pre.length)
    }

    // the pipeline; returns the three shown words at the two n-gram weights (by words in the message, by words the model saw), or null if the model failed
    fun pipe(text: String, lmCtx: List<String>, pairs: List<String>, i: Int): Pair<List<String>, List<String>>? {
        val lead = if (text.isEmpty() || text.endsWith("\n")) "" else " "
        val pm = predictor(lead, capNextAfter(text))
        val st = NativeLlm.setContext(text)
        if (st.isEmpty() || st[0].toInt() != 0) return null
        val tt = NativeLlm.topTokens(cfg.topTokens, true)
        if (tt[0].toInt() != 0) return null
        val top = List((tt.size - 1) / 2) { TokenLp(tt[1 + 2 * it].toInt(), tt[2 + 2 * it].toFloat()) }
        val g = pm.gather(lmCtx, pairs.map { HbCand(it, false) }, top)
        if (g.isEmpty()) return null
        val sc = NativeLlm.scoreWords(g.map { it.display }.toTypedArray())
        if (!ScoreLayout.valid(sc, g.size)) return null
        val lp = DoubleArray(g.size) { val v = ScoreLayout.logProb(sc, it); if (v.isFinite()) v else Double.NEGATIVE_INFINITY }
        val seen = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        return pm.rank(g, lp, 3, cfg.betaFor(i)).map { it.display.lowercase() } to pm.rank(g, lp, 3, cfg.betaFor(seen)).map { it.display.lowercase() }
    }

    // the model's whole-word scores of hypothesis texts (one or two words) after [text]
    fun modelScores(text: String, cands: List<String>): Map<String, Double> {
        val res = HashMap<String, Double>()
        for (c in cands) res[c] = RealLm.UNSCORABLE
        val st = NativeLlm.setContext(text)
        if (st.isEmpty() || st[0].toInt() != 0) return res
        val cap = capNextAfter(text)
        val first = cands.map { it.substringBefore(' ') }.distinct()
        val sc = NativeLlm.scoreWords(first.map { disp(it, cap) }.toTypedArray())
        val firstLp = HashMap<String, Double>()
        if (ScoreLayout.valid(sc, first.size)) for ((j, w) in first.withIndex()) firstLp[w] = ScoreLayout.logProb(sc, j).let { if (it.isFinite()) it else RealLm.UNSCORABLE }
        for (c in cands) if (' ' !in c) firstLp[c]?.let { res[c] = it }
        for (c in cands) if (' ' in c) {
            val (x, y) = c.split(' ')
            val t2 = text + disp(x, cap) + " "
            val s2 = NativeLlm.setContext(t2)
            if (s2.isEmpty() || s2[0].toInt() != 0) continue
            val r = NativeLlm.scoreWords(arrayOf(disp(y, capNextAfter(t2))))
            if (ScoreLayout.valid(r, 1)) res[c] = (firstLp[x] ?: RealLm.UNSCORABLE) + ScoreLayout.logProb(r, 0).let { if (it.isFinite()) it else RealLm.UNSCORABLE }
        }
        return res
    }

    val geometry = KeyboardGeometry.standard()
    val touch = TouchModel.simple(geometry, (a["sd"] ?: "0.30").toDouble())
    val sim = Simulator(geometry, touch, SimRates(), lexicon)
    val dec = Decoder(lexicon, touch, lm, DecoderParams(alpha = 1.6, margin = 3.5, apostropheMargin = 2.0, beam = 32, spelling = SpellingModel.default(0.03),
        shortUnknownBonus = 2.5, shortUnknownMaxLen = 3, unknownMargin = 2.0))
    fun norm(s: String) = s.replace("'", "")

    val out = java.io.PrintWriter(File(a["out"] ?: error("out=FILE")))
    val typer = Random(seed * 7919 + 17 + shard)
    var done = 0; var lastStatus = System.nanoTime(); val t0 = lastStatus
    for (ri in mine) {
        val r = rows[ri]
        val toks = r.m.split(' ')
        val cls = endClass(r.p1)
        val hasP2 = r.p2.isNotEmpty()
        for (i in 0 until minOf(3, toks.size)) {
            val target = wordOf(toks[i]) ?: continue
            val sofar = if (i == 0) "" else toks.subList(0, i).joinToString(" ") + " "
            // the n-gram's context: the message's own words since the last sentence end
            val words = ArrayList<String>()
            for (j in 0 until i) { val w = wordOf(toks[j]); if (w == null) words.clear() else { words.add(w); if (endsSentence(toks[j])) words.clear() } }
            val lmCtx = words.takeLast(2)
            val pairs = followers.top(lmCtx.takeLast(1), 0, 60).take(3)
            val fol = followers.top(lmCtx, cfg.assetTrigram, cfg.assetBigram)
            val tri = if (fol.isEmpty()) emptyList() else { val s = lm.score(lmCtx, fol); fol.indices.sortedByDescending { s[it] }.map { fol[it] } }
            val m0 = pipe(contextText("", sofar), lmCtx, pairs, i)
            val p1 = pipe(contextText(r.p1 + "\n", sofar), lmCtx, pairs, i)
            val p2 = if (hasP2) pipe(contextText(r.p2 + "\n" + r.p1 + "\n", sofar), lmCtx, pairs, i) else null
            val p1sp = pipe(contextText(r.p1 + " ", sofar), lmCtx, pairs, i)
            if (a["debug"] != null && i == 0 && done < 8) System.err.println("pos1 table=${tri.take(3)} model0=${m0?.first} prev1=${p1?.first} prev1sp=${p1sp?.first}")
            fun h(top: List<String>?) = if (top == null) "-1\t-1" else "${if (top.firstOrNull() == target) 1 else 0}\t${if (target in top.take(3)) 1 else 0}"
            out.println("P\t${r.id}\t${i + 1}\t$cls\t${if (lexicon.indexOf(target) >= 0) 1 else 0}\t${if (hasP2) 1 else 0}\t${h(tri.take(3))}\t${h(pairs)}\t${h(m0?.first)}\t" +
                "${h(p1?.first)}\t${h(p1?.second)}\t${h(p2?.first)}\t${h(p2?.second)}\t${h(p1sp?.first)}")
        }
        // correction: the first three words typed with noise, the cascade with the message so far, and with the previous message and a line break in front
        val typedIdx = (0 until minOf(3, toks.size)).filter { wordOf(toks[it]) != null }
        if (typedIdx.isNotEmpty()) {
            val ws = typedIdx.map { wordOf(toks[it])!! }
            val stoks = sim.type(ws, BooleanArray(ws.size) { lexicon.indexOf(ws[it]) < 0 }, typer)
            var consumed = 0
            for (tok in stoks) {
                val firstIdx = typedIdx[consumed]
                val ctxWords = ws.subList(0, consumed).takeLast(2)
                consumed += tok.intended.size
                val sofar = if (firstIdx == 0) "" else toks.subList(0, firstIdx).joinToString(" ") + " "
                val lit = Literal.printed(geometry, tok.xs, tok.ys)
                val res = dec.decode(tok.xs, tok.ys, ctxWords, null)
                val set = CascadeRule.candidateSet(res)
                if (set.isEmpty()) continue
                val typedCorrect = tok.hiddenSpaces == 0 && norm(lit) == norm(tok.text)
                fun final(pre: String): String {
                    val ms = modelScores(contextText(pre, sofar), set.map { it.text }.distinct())
                    val now = CascadeRule.decide(set, res.literal, DoubleArray(set.size) { ms[set[it].text] ?: Double.NaN })
                    return now ?: res.output
                }
                val fa = final(""); val fb = final(r.p1 + "\n")
                out.println("C\t${r.id}\t$cls\t$firstIdx\t${if (typedCorrect) 1 else 0}\t${if (res.output != tok.text) 1 else 0}\t${if (fa != tok.text) 1 else 0}\t${if (fb != tok.text) 1 else 0}\t" +
                    "${if (typedCorrect && fa != tok.text) 1 else 0}\t${if (typedCorrect && fb != tok.text) 1 else 0}")
            }
        }
        done++
        val now = System.nanoTime()
        if (now - lastStatus > 10_000_000_000L || done == mine.size) {
            lastStatus = now; out.flush()
            val el = (now - t0) / 1e9
            val line = "shard $shard messages $done of ${mine.size}, %.2f/s, eta %.0f s".format(done / el, (mine.size - done) * el / done)
            if (status != null) File(status).writeText(line + "\n") else System.err.println(line)
        }
    }
    out.flush(); out.close()
    if (status != null) File(status).writeText("DONE messages $done\n")
    System.out.flush(); System.err.flush()
    Runtime.getRuntime().halt(0)
}


fun boundarySum(files: List<String>) {
    val prow = ArrayList<List<String>>(); val crow = ArrayList<List<String>>()
    for (f in files) File(f).forEachLine { l -> val t = l.split('\t'); if (t[0] == "P" && t.size == 22) prow.add(t) else if (t[0] == "C" && t.size == 10) crow.add(t) }
    val sysNames = listOf("table(tri)", "table(pairs)", "model0", "prev1", "prev1b", "prev2", "prev2b", "prev1sp")
    fun colOf(sys: Int, hit3: Boolean) = 6 + 2 * sys + if (hit3) 1 else 0
    /** mean and cluster (message) robust SE of d over rows */
    fun stat(rows: List<List<String>>, d: (List<String>) -> Int?): String {
        var n = 0; var s = 0.0; val cs = HashMap<String, DoubleArray>()
        for (r in rows) { val v = d(r) ?: continue; n++; s += v; val c = cs.getOrPut(r[1]) { DoubleArray(2) }; c[0] += v; c[1] += 1.0 }
        if (n == 0) return "n=0"
        val m = s / n
        var ss = 0.0; for (c in cs.values) ss += (c[0] - m * c[1]).let { it * it }
        val g = cs.size.toDouble()
        val se = if (g > 1) Math.sqrt(ss * g / (g - 1)) / n else 0.0
        return "%.2f".format(100 * m) + " +-%.2f".format(100 * se) + " (n=$n)"
    }
    val scopes = listOf<Pair<String, (List<String>) -> Boolean>>(
        "pos1" to { r -> r[2] == "1" }, "pos1-3" to { true }, "pos1 prev ends .!?" to { r -> r[2] == "1" && r[3] == "T" },
        "pos1 prev ends emoticon" to { r -> r[2] == "1" && r[3] == "E" }, "pos1 prev ends none" to { r -> r[2] == "1" && r[3] == "N" },
        "pos2-3" to { r -> r[2] != "1" })
    println("rows: positions ${prow.size}, messages ${prow.map { it[1] }.toSet().size}, in lexicon %.1f%%, with two previous %.1f%%".format(100.0 * prow.count { it[4] == "1" } / prow.size, 100.0 * prow.count { it[5] == "1" } / prow.size))
    for ((name, f) in scopes) {
        val rs = prow.filter(f)
        println("\n== $name: n=${rs.size}, in lexicon %.1f%%".format(100.0 * rs.count { it[4] == "1" } / maxOf(1, rs.size)))
        println("system\thit@1 %\thit@3 %")
        for ((si, sn) in sysNames.withIndex()) println("$sn\t${stat(rs) { r -> r[colOf(si, false)].toInt().takeIf { it >= 0 } }}\t${stat(rs) { r -> r[colOf(si, true)].toInt().takeIf { it >= 0 } }}")
        println("paired difference (percentage points, SE by message)\thit@1\thit@3")
        for ((x, y) in listOf(3 to 2, 3 to 0, 3 to 1, 5 to 3, 3 to 7, 4 to 3, 4 to 2, 4 to 0)) {
            fun dd(hit3: Boolean) = stat(rs) { r -> val u = r[colOf(x, hit3)].toInt(); val v = r[colOf(y, hit3)].toInt(); if (u < 0 || v < 0) null else u - v }
            println("${sysNames[x]} - ${sysNames[y]}\t${dd(false)}\t${dd(true)}")
        }
    }
    // correction
    println("\n== correction (cascade, noisy typing, first three words)")
    println("scope\ttokens\ttyped-correct\tdecoder wrong %\tcascade wrong % (message only)\tcascade wrong % (with previous)\tdifference\tfalse corrections (message only)\tfalse (with previous)\tdifference (count per 100 typed-correct)")
    for ((name, f) in listOf<Pair<String, (List<String>) -> Boolean>>("all" to { true }, "prev ends .!?" to { r -> r[2] == "T" }, "prev ends emoticon" to { r -> r[2] == "E" }, "prev ends none" to { r -> r[2] == "N" },
        "first word" to { r -> r[3] == "0" })) {
        val rs = crow.filter(f); val tc = rs.filter { it[4] == "1" }
        fun pct(x: Int, l: List<List<String>>) = "%.2f%%".format(100.0 * l.sumOf { it[x].toInt() } / maxOf(1, l.size))
        println("$name\t${rs.size}\t${tc.size}\t${pct(5, rs)}\t${pct(6, rs)}\t${pct(7, rs)}\t${stat(rs) { it[7].toInt() - it[6].toInt() }}\t${tc.sumOf { it[8].toInt() }} (${pct(8, tc)})\t${tc.sumOf { it[9].toInt() }} (${pct(9, tc)})\t${stat(tc) { it[9].toInt() - it[8].toInt() }}")
    }
}
