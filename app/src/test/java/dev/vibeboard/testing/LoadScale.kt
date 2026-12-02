// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.testing

/**
 * Speed bounds that hold on a quiet machine AND under load. A test that says "under N ms" compares against a calibration loop measured in the
 * same run, instead of a wall clock that says nothing about the code when other builds share the machine:
 *
 *     val s = LoadScale.span()            // before the timed section: calibrates now
 *     ... the timed section ...
 *     assertTrue(ms < s.bound(1.0))       // N ms on an idle machine, N times (how much slower the calibration loop ran in this run) otherwise
 *
 * The factor is never below 1 (a quiet machine judges exactly the nominal bound) and is the larger of the factor before and after the timed
 * section. The loop is single-threaded integer work, so it slows down by the same cause as the code under test (shared cores, SMT siblings,
 * memory bandwidth, a busy JIT); a real regression of the code (10 times slower) still fails, as long as the machine is not 10 times slower too.
 * Keep the copies of this file in app/src/test and engine/src/test identical.
 */
object LoadScale {
    /** the median time of one [kernel] run on an idle build machine (c3d, one test JVM running); a faster machine measures its own best run instead */
    private const val IDLE_NS = 4_000_000.0

    @Volatile private var best = Double.MAX_VALUE
    @Volatile private var sink = 0L
    @Volatile private var last = 0.0

    /** the median kernel time of the latest [factor] call, in nanoseconds (for the calibration of [IDLE_NS]) */
    fun lastMedianNs(): Double = last

    private fun kernel(): Long {
        var h = -7046029254386353131L
        val a = LongArray(4096)
        for (r in 0 until 400) for (i in a.indices) { h = (h xor a[i]) * 1099511628211L + i; a[i] = h ushr 7 }
        return h
    }

    /** how many times slower than an idle machine this machine runs single-threaded code right now (at least 1.0) */
    fun factor(): Double {
        var s = 0L
        if (best == Double.MAX_VALUE) repeat(3) { s += kernel() }          // warm-up of the JIT, once per JVM
        val t = DoubleArray(5)
        for (k in t.indices) { val t0 = System.nanoTime(); s += kernel(); t[k] = (System.nanoTime() - t0).toDouble() }
        sink = s
        t.sort()
        if (t[0] < best) best = t[0]
        last = t[2]
        val ref = minOf(IDLE_NS, best)
        return maxOf(1.0, t[2] / ref)
    }

    class Span internal constructor(private val before: Double) {
        /** [nominalMs] (or any unit) on an idle machine, scaled by the slowest calibration of this span */
        fun bound(nominalMs: Double): Double {
            val f = maxOf(before, factor())
            if (f > 1.5) println("LOAD-SCALE x%.2f: bound %.3f scaled to %.3f".format(f, nominalMs, nominalMs * f))
            return nominalMs * f
        }
        fun bound(nominalMs: Long): Long = Math.ceil(bound(nominalMs.toDouble())).toLong()
    }

    fun span() = Span(factor())

    /** a bound judged by the calibration of this moment alone (for a check made right after a short timed step) */
    fun bound(nominalMs: Double): Double = span().bound(nominalMs)
    fun bound(nominalMs: Long): Long = span().bound(nominalMs)
}
