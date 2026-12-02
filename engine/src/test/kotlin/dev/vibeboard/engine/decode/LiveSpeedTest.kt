// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/** The live decision runs at every keystroke on the main thread: it has to stay well under a millisecond with a 150,000-word lexicon. */
class LiveSpeedTest {
    private val geo = KeyboardGeometry.standard()

    @Test fun decisionOnA150kWordLexiconStaysUnderAMillisecond() {
        val rnd = Random(11)
        val freq = "etaoinshrdlcumwfgypbvkjxqz"                  // letters drawn with English-like skew
        fun letter(): Char { val u = rnd.nextDouble(); return freq[(Math.pow(u, 2.2) * 26).toInt().coerceAtMost(25)] }
        val ws = LinkedHashSet<String>()
        while (ws.size < 150_000) { val n = 3 + rnd.nextInt(4) + rnd.nextInt(4); ws += String(CharArray(n) { letter() }) }
        val l = Lexicon(ws.toTypedArray(), LongArray(ws.size) { 1_000_000_000L / (it + 20) + 1 })
        val model = TouchModel.simple(geo, 0.3, tailWeight = 0.04, tailScale = 3.0)
        val d = Decoder(l, model, UnigramLm(l, CharModel(l.words)), DecoderParams(alpha = 1.6, margin = 3.0, apostropheMargin = 3.0, beam = 32))
        val words = ws.toList().filter { it.length in 4..8 }.shuffled(rnd).take(400)
        fun touches(w: String): Pair<DoubleArray, DoubleArray> {
            val xs = DoubleArray(w.length) { geo.byCode[w[it].code]!!.cx + rnd.nextGaussian() * 25 }
            val ys = DoubleArray(w.length) { geo.byCode[w[it].code]!!.cy + rnd.nextGaussian() * 25 }
            return xs to ys
        }
        val inputs = words.map { touches(it) }
        repeat(5) { for ((x, y) in inputs) d.decode(x, y, emptyList()) }          // warm-up
        val scale = dev.vibeboard.testing.LoadScale.span()      // calibration loop of this run: the bound below is 1 ms on an idle machine and scales with how much slower this machine runs now
        val times = ArrayList<Double>()
        repeat(10) { for ((x, y) in inputs) { val t0 = System.nanoTime(); d.decode(x, y, emptyList()); times += (System.nanoTime() - t0) / 1e6 } }
        times.sort()
        val mean = times.average(); val p99 = times[(times.size * 0.99).toInt()]
        println("LIVE-SPEED 150k words, beam 32, 4-8 touches: mean %.3f ms, median %.3f ms, p99 %.3f ms".format(mean, times[times.size / 2], p99))
        // The bound is 1 ms on an idle machine and is scaled by the calibration loop measured in this run (LoadScale: never below 1), so other builds on the machine
        // cannot fail it and no run is skipped; a decoder that got several times slower still fails (the former skip under a load above twice the CPU count is gone).
        // The statistics are the MEDIAN call (1 ms, as the plain mean was) and the mean of the fastest 90 % of the calls (2 ms): under load a whole JVM stalls for 25-35 ms now and then
        // (collector, a core taken away), in about 1 % of the calls, and those stalls are not the cost of a decision. Measured with three suites at once on 8 vCPUs and other builds
        // besides (load average 15-20): median 0.78-0.82 ms, mean of the fastest 90 % 1.05 ms, plain mean 1.9-3.3 ms, p99 25-35 ms; on a quiet machine: 0.64 / 0.70 / 0.71 / 2 ms. The
        // calibration loop (compute only) does not see the memory contention that slows this 150,000-word lexicon, so the bounds are not relaxed by the machine's load much: a decoder
        // that is slower in EVERY call (median above 1 ms, or fastest-90 mean above 2 ms: three times today's) still fails.
        val median = times[times.size / 2]
        val fastest90 = times.take(times.size * 9 / 10).average()
        println("LIVE-SPEED median %.3f ms (bound %.3f ms), mean of the fastest 90 %% %.3f ms (bound %.3f ms)".format(median, scale.bound(1.0), fastest90, scale.bound(2.0)))
        assertTrue(median < scale.bound(1.0), "median $median ms (bound ${scale.bound(1.0)} ms; plain mean $mean ms)")
        assertTrue(fastest90 < scale.bound(2.0), "mean of the fastest 90 % of the calls $fastest90 ms (bound ${scale.bound(2.0)} ms; plain mean $mean ms)")
    }
}
