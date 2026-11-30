// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/**
 * `EvalMain typistcheck export=PATH taps=TSV mode=grid|check ...`: checks a simulated typist against real labeled taps that were NOT used to fit it.
 * [export]: the typist's tap statistics in the collect-export format (its key table is the keyboard the taps were made on); [taps]: held-out taps, one per
 * line `aimed code<TAB>registered code<TAB>x px<TAB>y px` on that keyboard.
 *
 * mode=grid: mean held-out log-likelihood per tap of the fitted touch model for every tail weight x tail scale x slip share of the grid
 * (`ws=`, `ss=`, `slips=` comma lists), lines `GRID w s slip ll n`.
 * mode=check (`tail=W,S slip=X draws=N seed=S`): for every held-out tap, N taps drawn from the fitted model for the same aimed key, registered by the
 * keyboard's cells; lines `CHECK class real sim` count, per aimed kind (letter, space), what the real and the simulated taps registered: the aimed key,
 * an adjacent letter in the same row / the row above / the row below, a letter further away, the space bar, or another key.
 */
fun typistCheck(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val ex = ExportReader.read(a["export"] ?: error("export=PATH"))
    val ref = ex.referenceProfile()
    val geometry = ref.geometry()
    val sums = ex.modelSums(ref)
    val taps = File(a["taps"] ?: error("taps=TSV")).readLines().filter { it.isNotBlank() }.map { l -> l.split('\t').let { doubleArrayOf(it[0].toDouble(), it[1].toDouble(), it[2].toDouble(), it[3].toDouble()) } }
        .filter { geometry.byCode[it[0].toInt()]?.let { k -> k.isLetter || k.code == 32 } == true }
    fun list(k: String, d: String) = (a[k] ?: d).split(',').map { it.toDouble() }
    when (a["mode"] ?: "check") {
        "grid" -> {
            for (w in list("ws", "0,0.02,0.04,0.07,0.1,0.15")) for (s in list("ss", "2,3,4,6,9,14")) {
                if (w == 0.0 && s != list("ss", "2,3,4,6,9,14").first()) continue
                val base = TouchModel.fit(geometry, sums, FitOptions(tailWeight = w, tailScale = s))
                for (sl in list("slips", "0,0.005,0.01,0.02,0.04")) {
                    val m = if (sl > 0) base.withSlip(sl) else base
                    var ll = 0.0
                    for (t in taps) ll += m.logDensity(t[0].toInt(), t[2], t[3])
                    println(String.format(java.util.Locale.US, "GRID\t%s\t%s\t%s\t%.5f\t%d", w, s, sl, ll / taps.size, taps.size))
                }
            }
        }
        else -> {
            val tail = (a["tail"] ?: "0,4").split(',').map { it.toDouble() }
            val slip = (a["slip"] ?: "0").toDouble()
            val base = TouchModel.fit(geometry, sums, FitOptions(tailWeight = tail[0], tailScale = tail[1]))
            val m = if (slip > 0) base.withSlip(slip) else base
            val draws = (a["draws"] ?: "50").toInt()
            val rnd = Random((a["seed"] ?: "1").toLong())
            val p = geometry.pitch
            fun cls(aim: Int, got: Int): String {
                val ka = geometry.byCode[aim]!!
                val kind = if (aim == 32) "space" else "letter"
                if (got == aim) return "$kind:ok"
                val kg = geometry.byCode[got]
                if (kg == null || !(kg.isLetter || kg.code == 32)) return "$kind:other"
                if (aim == 32) return "$kind:letter"
                if (got == 32) return "$kind:bar"
                if (!TapField.adjacent(ka, kg, p)) return "$kind:far"
                return "$kind:" + if (Math.abs(kg.cy - ka.cy) < 0.3 * p) "row" else if (kg.cy < ka.cy) "above" else "below"
            }
            val real = HashMap<String, Double>(); val sim = HashMap<String, Double>()
            var agree = 0
            for (t in taps) {
                val aim = t[0].toInt(); val got = t[1].toInt()
                real.merge(cls(aim, got), 1.0, Double::plus)
                if (geometry.printedKey(t[2], t[3]).code == got) agree++
                repeat(draws) { val q = m.sample(aim, rnd); sim.merge(cls(aim, geometry.printedKey(q[0], q[1]).code), 1.0 / draws, Double::plus) }
            }
            println(String.format(java.util.Locale.US, "INFO\ttaps %d, cells register the logged key for %.4f", taps.size, agree.toDouble() / taps.size))
            for (k in (real.keys + sim.keys).toSortedSet()) println(String.format(java.util.Locale.US, "CHECK\t%s\t%.0f\t%.3f", k, real[k] ?: 0.0, sim[k] ?: 0.0))
        }
    }
}
