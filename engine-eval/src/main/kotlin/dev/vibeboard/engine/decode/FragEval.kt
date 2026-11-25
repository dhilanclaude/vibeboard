// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.personal.PersonalParams
import dev.vibeboard.engine.personal.SlipEvidence
import java.io.File
import java.util.Random

/**
 * `EvalMain frag`: how the personal store learns strings that no dictionary knows (docs/engine-decoder.md, "Learning with doubt").
 * Public text only (data=DIR holds lexicon.tsv, users=DIR the writers' files u*.txt, one message per line; never part of the repository).
 *
 * Each writer's text is typed by a simulated typist who makes the slips below, and what the keyboard would COMMIT is replayed into a real [PersonalModel]
 * under each rule (the store's own code decides what is known):
 *  - genuine strings: tokens outside the lexicon that the writer uses again and again (>= 3 times), typed as they are. Class N: usually capitalised in the
 *    middle of a sentence (names); class S: the rest with >= 5 uses (slang, technical terms, and the writer's own habitual slips: the labels of the text
 *    cannot tell those apart, so S is reported on its own and read as an upper bound of the delay);
 *  - slips made by the simulated typist, all outside the lexicon: typos (a letter dropped, doubled, swapped, a neighbouring key; [habit] of them are the
 *    typist's habit for that word) left in the text with probability [left] (the autocorrection missed it, the user did not notice), and strings left behind
 *    by a stray Space (the beginning of a word, [stray] of the words, the repair failing with probability 1 - [repair]); a slip is kept with probability
 *    [prot] instead of [left] while the store knows that very string (that is the harm: the decoder protects it); the user fixes a slip they left, by hand
 *    later, with probability [fix], or picks the correction from the strip with probability [pick] when the store protected the string (then it is not kept);
 *  - strings outside the lexicon that are neither (the writer's rare words and own typos, < 3 uses): reported as R, never a goal either way.
 * Measured per rule: genuine strings known after k uses (N, S: the delay is how many uses it takes), slips that are known at the end and slips kept per
 * 100,000 words (all wrong learning), over the writers of one set (odd = development, even = held-out).
 * Keys: data users out= words=60000 seed=1 typo=0.04 left=0.25 habit=0.5 stray=0.005 repair=0.5 prot=0.9 fix=0.3 pick=0.4 rules=name:nbLp:nbMin:frLp:frMin:fixes,... (lp -99 = off).
 */
fun fragEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dir = a["data"] ?: error("data=DIR")
    val lex = Lexicon.load("$dir/lexicon.tsv", maxWords = 150000)
    val nWords = (a["words"] ?: "60000").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val typo = (a["typo"] ?: "0.04").toDouble(); val left = (a["left"] ?: "0.25").toDouble(); val habit = (a["habit"] ?: "0.5").toDouble()
    val stray = (a["stray"] ?: "0.005").toDouble(); val repair = (a["repair"] ?: "0.5").toDouble(); val prot = (a["prot"] ?: "0.9").toDouble()
    val fixP = (a["fix"] ?: "0.3").toDouble(); val pick = (a["pick"] ?: "0.4").toDouble()
    val rules = (a["rules"] ?: "old:-99:4:-99:2:0,nb:-10:4:-99:2:0,fr:-99:4:-10:2:0,both:-10:4:-10:2:0,both+fix:-10:4:-10:2:1").split(",").map { Rule.parse(it) }
    val files = File(a["users"] ?: error("users=DIR")).listFiles { f -> f.name.matches(Regex("u\\d+\\.txt")) }!!.sortedBy { it.name.drop(1).dropLast(4).toInt() }
    val out = java.io.PrintWriter(File(a["out"] ?: error("out=FILE")))
    val kinds = listOf("N", "S")
    val ks = intArrayOf(2, 3, 4, 6)
    for (split in listOf("dev", "test")) {
        // per rule: [kind][k] -> (known after k uses, strings with >= k uses); slips known at end / distinct; slips kept; words
        class Acc { val known = Array(2) { IntArray(ks.size) }; val tot = Array(2) { IntArray(ks.size) }; val firstSum = DoubleArray(2); val firstN = IntArray(2)
            var strN = IntArray(2); var slipDistinct = 0; var slipKnown = 0; var slipKept = 0L; var words = 0L; var rareKnown = 0; var rare = 0; var slipFlag = 0; var genFlag = IntArray(2) }
        val accs = rules.map { Acc() }
        for ((wi, f) in files.withIndex()) {
            val isDev = (wi % 2 == 0)   // u1, u3, ... (index 0, 2, ...) are the development writers
            if ((split == "dev") != isDev) continue
            val rnd = Random(seed * 1000 + wi)
            val lines = f.readLines()
            val raw = ArrayList<String>()
            for (l in lines) { var first = true
                for (m in Regex("[A-Za-z][A-Za-z']*[A-Za-z]|[A-Za-z]").findAll(l)) { val t = m.value; raw.add((if (first) "^" else "") + t); first = false }
                if (raw.size >= nWords) break }
            // classes of the writer's strings outside the lexicon
            val uses = HashMap<String, Int>(); val caps = HashMap<String, Int>()
            for (r in raw) { val mid = !r.startsWith("^"); val t = r.removePrefix("^"); val l = t.lowercase(); if (lex.indexOf(l) >= 0) continue
                uses.merge(l, 1, Int::plus); if (mid && t[0].isUpperCase()) caps.merge(l, 1, Int::plus) }
            fun cls(l: String): Int { val u = uses[l] ?: return -1; if (u < 3) return 2; return if ((caps[l] ?: 0) * 10 >= u * 6) 0 else if (u >= 5) 1 else 2 }
            // events: (string, label 0 N, 1 S, 2 R, 3 slip, -1 dictionary word), u for "left", fixLater
            class Ev(val s: String, val label: Int, val u: Double, val fix: Boolean, val v: Double = rnd.nextDouble())
            val habitual = HashMap<String, String>()
            val evs = ArrayList<Ev>()
            for (r in raw) {
                val l = r.removePrefix("^").lowercase()
                if (lex.indexOf(l) < 0) { evs.add(Ev(l, cls(l), 0.0, rnd.nextDouble() < 0.01)); continue }
                if (l.length >= 4 && rnd.nextDouble() < stray && rnd.nextDouble() >= repair) {
                    val k = if (rnd.nextDouble() < 0.7) l.length - 1 else 2 + rnd.nextInt(l.length - 3)
                    val p = l.substring(0, k); val q = l.substring(k)
                    evs.add(Ev(if (lex.indexOf(p) < 0) p else l, if (lex.indexOf(p) < 0) 3 else -1, 0.0, rnd.nextDouble() < fixP))
                    if (lex.indexOf(q) < 0) evs.add(Ev(q, 3, 0.0, rnd.nextDouble() < fixP))
                    continue
                }
                evs.add(Ev(l, -1, 0.0, false))
                if (l.length >= 3 && rnd.nextDouble() < typo) {
                    val e = if (rnd.nextDouble() < habit) habitual.getOrPut(l) { fragTypo(l, Random(l.hashCode().toLong() + seed)) } else fragTypo(l, rnd)
                    if (e != l && lex.indexOf(e) < 0) evs[evs.size - 1] = Ev(e, 3, rnd.nextDouble(), rnd.nextDouble() < fixP)
                }
            }
            for ((ri, rule) in rules.withIndex()) {
                val ac = accs[ri]; val model = PersonalModel(PersonalParams(slipDivisor = rule.div, fixShare = rule.share)); val count = HashMap<String, Int>(); val firstKnown = HashMap<String, Int>()
                val verdict = HashMap<String, Boolean>(); var hour = 100000L; var n = 0
                val slipStr = HashSet<String>(); val genSeen = HashMap<String, Int>()
                for (e in evs) {
                    if (e.label < 0) { n++; if (n % 5000 == 0) hour++; continue }
                    val known = model.userF(e.s) >= 1
                    if (e.label == 3) {
                        // a slip is committed (left) with probability left, or prot while the store knows it; the typed word counted once either way
                        val committed = e.u < left || (known && e.u < prot)
                        if (!committed) { n++; if (n % 5000 == 0) hour++; continue }
                        if (known && e.v < pick) { if (rule.fixes) model.noteFixed(e.s); n++; if (n % 5000 == 0) hour++; continue }   // the user picks the correction from the strip over the protected string
                        if (known) ac.slipKept++
                        slipStr.add(e.s)
                    }
                    n++; if (n % 5000 == 0) hour++
                    val sus = verdict.getOrPut(e.s) { rule.suspect(lex, e.s) }
                    val k = (count[e.s] ?: 0) + 1; count[e.s] = k
                    val became = model.observe(e.s, null, null, hour, suspect = sus)
                    if (became && e.label in 0..1) firstKnown.putIfAbsent(e.s, k)
                    if (e.label in 0..1) genSeen[e.s] = k
                    if (rule.fixes && e.fix) model.noteFixed(e.s)
                }
                ac.words += n
                for ((s, c) in genSeen) { val kind = cls(s); if (kind !in 0..1) continue
                    ac.strN[kind]++; if (verdict[s] == true) ac.genFlag[kind]++
                    for ((j, kk) in ks.withIndex()) if (c >= kk) { ac.tot[kind][j]++; if ((firstKnown[s] ?: 99) <= kk) ac.known[kind][j]++ }
                    firstKnown[s]?.let { ac.firstSum[kind] += it; ac.firstN[kind]++ } }
                ac.slipDistinct += slipStr.size; for (s in slipStr) { if (model.userF(s) >= 1) ac.slipKnown++; if (verdict[s] == true) ac.slipFlag++ }
                for ((s, c) in count) if (cls(s) == 2 && c >= 1) { ac.rare++; if (model.userF(s) >= 1) ac.rareKnown++ }
            }
        }
        out.println("== $split writers, typo=$typo left=$left habit=$habit stray=$stray repair=$repair prot=$prot fix=$fixP words=$nWords")
        for ((ri, rule) in rules.withIndex()) {
            val ac = accs[ri]
            val g = kinds.indices.joinToString("  ") { i -> kinds[i] + ": " + ks.indices.joinToString(" ") { j -> "k${ks[j]}=" + "%.1f".format(100.0 * ac.known[i][j] / maxOf(1, ac.tot[i][j])) + "%" } + " first=" + "%.2f".format(ac.firstSum[i] / maxOf(1, ac.firstN[i])) + " flag=" + "%.0f".format(100.0 * ac.genFlag[i] / maxOf(1, ac.strN[i])) + "%" }
            out.println("${rule.name}\tslips known at end ${ac.slipKnown}/${ac.slipDistinct} (flagged ${ac.slipFlag})\tslips kept while known per 100k words %.1f".format(1e5 * ac.slipKept / maxOf(1L, ac.words)) + "\trare known ${ac.rareKnown}/${ac.rare}\t$g")
        }
        out.flush()
    }
    out.close()
}

private class Rule(val name: String, val p: SlipEvidence.Params, val fixes: Boolean, val div: Int = 2, val share: Double = 1.0) {
    fun suspect(lex: Lexicon, s: String) = SlipEvidence.suspect(lex, s, p)
    companion object {
        fun parse(s: String): Rule { val f = s.split(":")
            return Rule(f[0], SlipEvidence.Params(neighbourLp = f[1].toDouble(), neighbourMinLen = f[2].toInt(), fragmentLp = f[3].toDouble(), fragmentMinLen = f[4].toInt(),
                useNeighbour = f[1].toDouble() > -90, useFragment = f[3].toDouble() > -90), f[5] == "1", f.getOrNull(6)?.toInt() ?: 2, f.getOrNull(7)?.toDouble() ?: 1.0) }
    }
}

private val ROWS = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
private fun fragNear(c: Char): String { for ((r, row) in ROWS.withIndex()) { val i = row.indexOf(c); if (i >= 0) { val sb = StringBuilder(); if (i > 0) sb.append(row[i - 1]); if (i < row.length - 1) sb.append(row[i + 1]); if (r > 0) sb.append(ROWS[r - 1].getOrNull(i) ?: ' '); if (r < 2) sb.append(ROWS[r + 1].getOrNull(i) ?: ' '); return sb.toString().trim() } }; return "e" }
private fun fragTypo(w: String, rnd: Random): String {
    val i = 1 + rnd.nextInt(w.length - 1)   // never the first letter
    return when (rnd.nextInt(4)) {
        0 -> w.removeRange(i, i + 1)
        1 -> if (i + 1 < w.length) w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2) else w + w.last()
        2 -> { val n = fragNear(w[i]); if (w[i] == '\'' || n.isEmpty()) w else w.substring(0, i) + n[rnd.nextInt(n.length)] + w.substring(i + 1) }
        else -> w.substring(0, i) + w[i] + w.substring(i)
    }
}
