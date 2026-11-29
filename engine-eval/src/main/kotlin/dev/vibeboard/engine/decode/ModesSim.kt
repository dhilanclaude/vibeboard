// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.learn.GammaEstimator
import dev.vibeboard.engine.learn.GammaTap
import java.util.Random

/**
 * `modes=FILE` of `EvalMain keyprior` (docs/engine-decoder.md "Comparing the key-target modes on every tap"): the app's comparison of key-target modes,
 * simulated with known aims. Every tap of each system with a field (the configuration in effect) is also decided by every configuration of FILE (lines
 * `ID field=protected|balanced|free gamma=G [ttail=1] [fcap=C]`; the other options of the system line apply to them too) under the same prior; the
 * word's final text is then simulated as the app sees it (the decoder's output; a wrong word is fixed by the user with probability `mnotice=`, default
 * 0.7, else kept) and the taps are labeled from it by position as the app labels them (a final text of another length labels nothing). Counters (in the
 * system's RESULT line), per configuration ID:
 * - truth over every letter tap: `md_ID_n`, `md_ID_twrong` (its key is not the aim), `md_ID_tdiff` (its key is not the system's), `md_ID_tc` / `md_ID_ta`
 *   (of those, the aim is its key / the system's), `md_ID_tcl` (a center lost: the tap in the central half of the aimed key, which is the printed one, and
 *   another key given);
 * - the labeled taps: `md_ID_ln`, `md_ID_ldiff`, `md_ID_lc` / `md_ID_la` (the label is its key / the system's), `md_ID_ltc` / `md_ID_lta` (the same with the
 *   aim, on the labeled taps), `md_ID_lcl` (a center lost by the label); each also with suffix `_p` for words kept as typed (the plain tier);
 * - `md_unlabeled` (letter taps of words whose final text has another length).
 * Per system and configuration two learners of the context weight ([GammaEstimator], the app's) are fed: from the labels of the labeled taps (as the app
 * would feed a configuration in shadow, its gLive NaN) and from the aims of every tap (the estimand without label bias); printed as MDLEARN lines.
 */
class ModesSim(val ids: List<String>, val params: List<TapFieldParams>, private val notice: Double, seed: Long) {
    /** one letter tap of the token being typed */
    class T(val x: Double, val y: Double, val pc: Int, val aim: Int, val ka: Int, val ks: IntArray, val fields: Array<TapField>, val central: Boolean)
    private val buf = ArrayList<T>()
    private val rnd = Random(seed * 131 + 7)
    /** per system label: per configuration the learners fed from the labels [0] and from the aims [1] */
    private val learners = LinkedHashMap<String, Array<Array<GammaEstimator>>>()

    private fun learnersOf(sys: String) = learners.getOrPut(sys) { Array(ids.size) { c -> Array(2) { GammaEstimator(0.5, params[c].capNats) } } }

    /** a letter tap the system [sys] decided [ka] (the fields of the configurations under the tap's prior: [fields]) */
    fun tap(x: Double, y: Double, printed: Key, pitch: Double, aim: Int, ka: Int, fields: Array<TapField>) {
        val ks = IntArray(fields.size) { fields[it].decide(x, y, printed.code) }
        buf += T(x, y, printed.code, aim, ka, ks, fields, PriorRule.inCore(x, y, printed, pitch, 0.5))
    }

    /** the token typed so far ended: [intended] the word aimed at (null: none), [literal] the keys decided, [output] the decoder's output */
    fun token(sys: String, m: Metrics, intended: String?, literal: String, output: String) {
        if (buf.isEmpty()) return
        val ls = learnersOf(sys)
        for (t in buf) for (c in ids.indices) {
            val id = ids[c]; val k = t.ks[c]
            m.add("md_${id}_n")
            if (k != t.aim) m.add("md_${id}_twrong")
            if (k != t.ka) { m.add("md_${id}_tdiff"); if (k == t.aim) m.add("md_${id}_tc") else if (t.ka == t.aim) m.add("md_${id}_ta") }
            if (t.central && t.aim == t.pc && k != t.pc) m.add("md_${id}_tcl")
            gammaTap(t.fields[c], t.x, t.y, t.pc, t.aim)?.let { ls[c][1].observe(it, 0, Double.NaN) }
        }
        val i0 = intended?.lowercase()?.filter { it in 'a'..'z' || it in '0'..'9' }
        val lit = literal.lowercase()
        val out = output.lowercase()
        var final: String? = null; var plain = false; var tier = 0
        if (i0 != null && !out.contains(' ')) {
            val o = out.filter { it in 'a'..'z' || it in '0'..'9' }
            if (o == i0) { final = i0; plain = o == lit; tier = if (plain) 0 else 1 }
            else if (rnd.nextDouble() < notice) { final = i0; tier = 2 }
            else { final = o; plain = o == lit; tier = if (plain) 0 else 1 }
        }
        if (final == null || final.length != buf.size) { m.add("md_unlabeled", buf.size.toDouble()); buf.clear(); return }
        for ((i, t) in buf.withIndex()) {
            val label = final[i].code
            for (c in ids.indices) {
                val id = ids[c]; val k = t.ks[c]
                fun add(w: String) { m.add("md_${id}_$w"); if (plain) m.add("md_${id}_${w}_p") }
                add("ln")
                if (k != t.ka) {
                    add("ldiff")
                    if (k == label) add("lc") else if (t.ka == label) add("la")
                    if (k == t.aim) add("ltc") else if (t.ka == t.aim) add("lta")
                }
                if (t.central && label == t.pc && k != t.pc) add("lcl")
                gammaTap(t.fields[c], t.x, t.y, t.pc, label)?.let { ls[c][0].observe(it, tier, Double.NaN) }
            }
        }
        buf.clear()
    }

    /** the learners' estimates: MDLEARN lines (system, configuration, from labels | aims, estimate, low, high, effective taps, ready, fewest wrong) */
    fun report(): List<String> = learners.flatMap { (sys, arr) ->
        ids.indices.flatMap { c -> listOf("labels", "aims").mapIndexed { k, kind ->
            val g = arr[c][k]; g.refresh(); val e = g.estimate
            "MDLEARN\t$sys\t${ids[c]}\t$kind\t" + listOf(e.value, e.lo, e.hi, e.nEff, if (e.ready) 1.0 else 0.0, g.fewestWrong()).joinToString(",") { String.format(java.util.Locale.ROOT, "%.4f", it) }
        } }
    }

    companion object {
        /** the label against its touch-nearest plausible competitor under [f] (the app's TapTerms.gammaTap) */
        fun gammaTap(f: TapField, x: Double, y: Double, pc: Int, target: Int): GammaTap? {
            if (!f.isCandidate(target)) return null
            val comp = f.competitor(x, y, pc, target)
            if (comp < 0) return null
            val ltT = f.logTouch(target, x, y); val ltC = f.logTouch(comp, x, y)
            if (!ltT.isFinite() || !ltC.isFinite() || ltC < ltT - 8.0 || ltT < ltC - 8.0) return null
            val mx = f.maxLnPrior
            val rl = f.lnPrior(target) - mx; val rc = f.lnPrior(comp) - mx
            if (!rl.isFinite() || !rc.isFinite()) return null
            val rp = if (f.isCandidate(pc)) f.lnPrior(pc) - mx else rl
            return GammaTap(ltT - ltC, rl, rc, if (rp.isFinite()) rp else rl, f.inCore(x, y, pc), target == pc, comp == pc)
        }

        /** the configurations of a `modes=` file */
        fun parse(lines: List<String>, notice: Double, seed: Long): ModesSim {
            val ls = lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            val ids = ArrayList<String>(); val ps = ArrayList<TapFieldParams>()
            for (l in ls) {
                val t = l.split(Regex("\\s+")); val o = t.drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
                val p0 = TapFieldParams.of(TapMode.of(o["field"]) ?: error("modes: field= in '$l'"), (o["gamma"] ?: "0.5").toDouble(), o["ttail"] == "1")!!
                ids += t[0]; ps += o["fcap"]?.let { p0.withCap(it.toDouble()) } ?: p0
            }
            return ModesSim(ids, ps, notice, seed)
        }
    }
}
