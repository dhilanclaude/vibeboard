// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Held-out log-likelihood of variants of the touch model on the export's labelled tap sample (real taps, five folds, each fold fitted from the
 * other four only). The statistics cells are not used: they contain the sample's taps.
 */
object TouchValidation {
    class Row(val variant: String, val llAll: Double, val llLeft: Double, val llRight: Double, val n: Int)

    fun run(ex: ExportData, folds: Int = 5): List<Row> {
        val ref = ex.referenceProfile(); val geo = ref.geometry(); val ids = ex.profilesLike(ref)
        val rows = ex.sample.filter { it.profile in ids && it.target in 'a'.code..'z'.code }
        val variants = ArrayList<Pair<String, FitOptions>>()
        variants += "isotropic, printed centres" to FitOptions(variant = TouchVariant.ISOTROPIC_CENTRES)
        variants += "row-and-hand group only" to FitOptions(variant = TouchVariant.GROUP_ONLY)
        variants += "per key, no shrinkage" to FitOptions(variant = TouchVariant.PER_KEY_RAW)
        for (k in listOf(3.0, 10.0, 30.0, 100.0)) variants += "per key, shrunk kappa=${k.toInt()}" to FitOptions(kappaMean = k, kappaCov = k * 1.5)
        for (w in listOf(0.03, 0.06, 0.1, 0.2)) for (s in listOf(3.0, 5.0)) {
            variants += "per key + tail w=$w scale=${s.toInt()}" to FitOptions(tailWeight = w, tailScale = s)
        }
        variants += "group + tail w=0.1 scale=4" to FitOptions(variant = TouchVariant.GROUP_ONLY, tailWeight = 0.1, tailScale = 4.0)
        val out = ArrayList<Row>()
        for ((name, opt) in variants) {
            var sum = 0.0; var sl = 0.0; var sr = 0.0; var n = 0; var nl = 0; var nr = 0
            for (f in 0 until folds) {
                val train = rows.filterIndexed { i, _ -> i % folds != f }
                val test = rows.filterIndexed { i, _ -> i % folds == f }
                val m = TouchModel.fit(geo, ex.sampleSums(train), opt)
                for (r in test) {
                    val k = geo.byCode[r.target] ?: continue
                    val ll = m.logDensity(r.target, k.cx + r.dx * geo.pitch, k.cy + r.dy * geo.pitch)
                    sum += ll; n++
                    if (geo.hand(k) == 0) { sl += ll; nl++ } else { sr += ll; nr++ }
                }
            }
            out += Row(name, sum / n, sl / nl, sr / nr, n)
        }
        return out
    }

    /** Which key a tap is attributed to: nearest printed centre, nearest shifted centre, maximum likelihood (per mille wrong), 5-fold. */
    fun keyDecision(ex: ExportData, opt: FitOptions, folds: Int = 5): Triple<Double, Double, Double> {
        val ref = ex.referenceProfile(); val geo = ref.geometry(); val ids = ex.profilesLike(ref)
        val rows = ex.sample.filter { it.profile in ids && it.target in 'a'.code..'z'.code }
        val letters = geo.keys.filter { it.isLetter }
        var w0 = 0; var w1 = 0; var w2 = 0; var n = 0
        for (f in 0 until folds) {
            val train = rows.filterIndexed { i, _ -> i % folds != f }
            val m = TouchModel.fit(geo, ex.sampleSums(train), opt)
            for ((i, r) in rows.withIndex()) {
                if (i % folds != f) continue
                val k = geo.byCode[r.target]!!
                val x = k.cx + r.dx * geo.pitch; val y = k.cy + r.dy * geo.pitch
                n++
                if (letters.minByOrNull { (it.cx - x) * (it.cx - x) + (it.cy - y) * (it.cy - y) }!!.code != r.target) w0++
                if (letters.minByOrNull { val c = m.shiftedCentre(it.code); (c[0] - x) * (c[0] - x) + (c[1] - y) * (c[1] - y) }!!.code != r.target) w1++
                if (letters.maxByOrNull { m.logDensity(it.code, x, y) }!!.code != r.target) w2++
            }
        }
        return Triple(1000.0 * w0 / n, 1000.0 * w1 / n, 1000.0 * w2 / n)
    }
}

/** Wrong-key rate (per 1000 taps, nearest printed key) of the real sample against taps drawn from a fitted model, keys weighted as in the sample. */
fun selfConsistency(ex: ExportData, opt: FitOptions, draws: Int = 200000): Pair<Double, Double> {
    val ref = ex.referenceProfile(); val geo = ref.geometry(); val ids = ex.profilesLike(ref)
    val rows = ex.sample.filter { it.profile in ids && it.target in 'a'.code..'z'.code }
    val letters = geo.keys.filter { it.isLetter }
    fun wrong(x: Double, y: Double, t: Int) = letters.minByOrNull { (it.cx - x) * (it.cx - x) + (it.cy - y) * (it.cy - y) }!!.code != t
    var w = 0
    for (r in rows) { val k = geo.byCode[r.target]!!; if (wrong(k.cx + r.dx * geo.pitch, k.cy + r.dy * geo.pitch, r.target)) w++ }
    val m = TouchModel.fit(geo, ex.modelSums(ref), opt)
    val rnd = java.util.Random(11); var ws = 0
    for (i in 0 until draws) {
        val t = rows[rnd.nextInt(rows.size)].target
        val p = m.sample(t, rnd)
        if (wrong(p[0], p[1], t)) ws++
    }
    return Pair(1000.0 * w / rows.size, 1000.0 * ws / draws)
}
