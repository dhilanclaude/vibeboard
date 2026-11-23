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
        val times = ArrayList<Double>()
        repeat(10) { for ((x, y) in inputs) { val t0 = System.nanoTime(); d.decode(x, y, emptyList()); times += (System.nanoTime() - t0) / 1e6 } }
        times.sort()
        val mean = times.average(); val p99 = times[(times.size * 0.99).toInt()]
        println("LIVE-SPEED 150k words, beam 32, 4-8 touches: mean %.3f ms, median %.3f ms, p99 %.3f ms".format(mean, times[times.size / 2], p99))
        // The bound holds on a normally loaded machine (the merge gate waits for a quiet build VM before its tests). Only an extreme overload (load above twice the
        // CPU count, where a wall clock says nothing about the code) skips it, and the reason and the measurement are printed.
        val load = java.lang.management.ManagementFactory.getOperatingSystemMXBean().systemLoadAverage
        val cpus = Runtime.getRuntime().availableProcessors()
        if (load > 2.0 * cpus) println("LIVE-SPEED not judged: load %.1f on %d CPUs (above twice the CPU count), mean %.3f ms".format(load, cpus, mean))
        org.junit.Assume.assumeTrue("extreme overload (load %.1f on %d CPUs): speed not judged, mean %.3f ms".format(load, cpus, mean), load < 0 || load <= 2.0 * cpus)
        assertTrue(mean < 1.0, "mean $mean ms")
    }
}
