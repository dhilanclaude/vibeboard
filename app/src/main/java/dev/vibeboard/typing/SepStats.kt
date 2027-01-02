// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import java.io.RandomAccessFile

/**
 * Where the time of one separator (space, Enter, a mark) goes, as timing stages (histograms, numbers only, recorded only in collected fields like the other timing
 * stages; see [dev.vibeboard.collect.Timing.recordHist]). Measurement only: nothing here changes what is committed or when.
 * [begin] and [end] bracket InputLogic.handleSeparatorEvent; the stage calls sit in InputLogic.commitCurrentAutoCorrection. A stage that did not run for this
 * separator records nothing. Each stage has three names: the wall time (ms), `_cpu` (the main thread's CPU time in it, ms) and `_rq` (the time the main thread was
 * runnable but waiting for a CPU, ms, the second field of /proc/thread-self/schedstat). So: blocked = wall - cpu - rq, and a large rq means the phone was busy
 * with other work, a large blocked means the thread waited for another thread or the editor.
 *
 *   feel_sep_total                 the time stamp of the separator's touch-up event to the end of the separator handling (includes the delay until the main thread
 *                                  took the event, see [InputDelay]); its _cpu and _rq cover begin to end only
 *   feel_sep_s1_suggest_wait       the synchronous suggestion update that waits for the suggestion thread, run when a delayed update was still pending
 *                                  (counter feel.sep.pending_suggest = how many separators found one)
 *   feel_sep_s2_recompute          the decision recomputed on the main thread because the decoder's decision was stale for this word
 *   feel_sep_s3_model_wait         the wait for the model's answer (the same interval as the cascade_wait_* stages, which split it by outcome; never add the two)
 *   feel_sep_s3b_second_suggest    the second synchronous suggestion update after a model answer arrived (counter feel.sep.second_suggest)
 *   feel_sep_s4_join_repair        from the end of the model wait to the start of the commit: SpaceRepair, handle and address checks, StrayJoin
 *   feel_sep_s5_commit             commitChosenWord to the end of the separator handling (writes to the editor, automatic space, strip and prediction requests)
 *
 * Cost: the CPU time is read at each stage start and end (Debug.threadCpuTimeNanos, a clock read); the scheduler's run-queue time needs a small file read
 * ([SchedStat], about a few microseconds) and is taken for one separator in four only; the others record wall and CPU.
 * No allocation: names are constants, the bookkeeping is in fixed arrays, everything runs on the main thread.
 */
object SepStats {
    const val S1 = 0
    const val S2 = 1
    const val S3 = 2
    const val S3B = 3
    const val S4 = 4
    const val S5 = 5
    private const val N = 6

    @JvmField val WALL = arrayOf("feel_sep_s1_suggest_wait", "feel_sep_s2_recompute", "feel_sep_s3_model_wait", "feel_sep_s3b_second_suggest", "feel_sep_s4_join_repair", "feel_sep_s5_commit")
    private val CPU = Array(N) { WALL[it] + "_cpu" }
    private val RQ = Array(N) { WALL[it] + "_rq" }
    const val TOTAL = "feel_sep_total"
    private const val TOTAL_CPU = "feel_sep_total_cpu"
    private const val TOTAL_RQ = "feel_sep_total_rq"
    const val PENDING = "feel.sep.pending_suggest"
    const val SECOND = "feel.sep.second_suggest"

    /** every stage this file records (all of them are on the share allowlist, see ShareAllowlist.STAGES) */
    @JvmField val ALL_STAGES: Set<String> = (WALL.toList() + CPU.toList() + RQ.toList() + listOf(TOTAL, TOTAL_CPU, TOTAL_RQ)).toSet()

    /** the clocks (tests replace them); every method reads the calling thread's own values */
    interface Clock {
        fun wallNs(): Long
        fun cpuNs(): Long
        /** the calling thread's run-queue wait so far in ns, or -1 when not readable */
        fun runqNs(): Long
    }
    private object RealClock : Clock {
        override fun wallNs(): Long = System.nanoTime()
        override fun cpuNs(): Long = try { android.os.Debug.threadCpuTimeNanos() } catch (_: Throwable) { -1L }
        override fun runqNs(): Long = SchedStat.waitNs()
    }
    @JvmField @Volatile var clock: Clock = RealClock

    /** tests: where records and counters go instead of [Timing] and [VbCollect], and whether a field is collected from; [everyNth]: the run-queue sampling */
    @JvmField @Volatile var sink: ((String, Float, Int) -> Unit)? = null
    @JvmField @Volatile var countSink: ((String) -> Unit)? = null
    @JvmField @Volatile var collectingTest: Boolean? = null
    @JvmField @Volatile var everyNth = 4

    private fun collecting(): Boolean = collectingTest ?: try { VbCollect.collecting() } catch (_: Throwable) { false }

    private fun emit(stage: String, ms: Float) {
        val s = sink
        if (s != null) s(stage, ms, 1) else Timing.recordHist(stage, ms, 1)
    }

    private fun count(name: String) {
        val s = countSink
        if (s != null) s(name) else try { VbCollect.countOnly(name) } catch (_: Throwable) {}
    }

    // ---- state of the separator in progress (main thread) ----
    private var active = false
    private var sampled = false
    private var seq = 0
    private var upNs = 0L
    private var w0 = 0L; private var c0 = 0L; private var r0 = -1L
    private val sw = LongArray(N); private val sc = LongArray(N); private val sr = LongArray(N)
    private val open = BooleanArray(N)

    /** a separator is about to be handled (main thread; InputLogic, around handleSeparatorEvent) */
    @JvmStatic fun begin() {
        active = false
        if (!collecting()) return
        val c = clock
        active = true
        sampled = (++seq % everyNth) == 0 && !SchedStat.unreadable
        for (i in 0 until N) open[i] = false
        upNs = InputDelay.takeUpEventNs()
        w0 = c.wallNs(); c0 = c.cpuNs(); r0 = if (sampled) c.runqNs() else -1L
    }

    /** the separator is handled: closes the commit stage and records the total */
    @JvmStatic fun end() {
        if (!active) return
        stop(S5)
        active = false
        if (upNs <= 0L) return
        val c = clock
        val w = c.wallNs()
        emit(TOTAL, (w - upNs) / 1e6f)
        val cpu = c.cpuNs()
        if (c0 >= 0L && cpu >= 0L) emit(TOTAL_CPU, (cpu - c0) / 1e6f)
        if (r0 >= 0L) { val r = c.runqNs(); if (r >= 0L) emit(TOTAL_RQ, (r - r0) / 1e6f) }
    }

    /** stage [stage] starts (one of S1..S5) */
    @JvmStatic fun start(stage: Int) {
        if (!active) return
        val c = clock
        sw[stage] = c.wallNs(); sc[stage] = c.cpuNs(); sr[stage] = if (sampled) c.runqNs() else -1L
        open[stage] = true
    }

    /** stage [stage] ends: its three numbers are recorded */
    @JvmStatic fun stop(stage: Int) {
        if (!active || !open[stage]) return
        open[stage] = false
        val c = clock
        emit(WALL[stage], (c.wallNs() - sw[stage]) / 1e6f)
        val cpu = c.cpuNs()
        if (sc[stage] >= 0L && cpu >= 0L) emit(CPU[stage], (cpu - sc[stage]) / 1e6f)
        if (sr[stage] >= 0L) { val r = c.runqNs(); if (r >= 0L) emit(RQ[stage], (r - sr[stage]) / 1e6f) }
    }

    /** a delayed suggestion update was still pending when the separator came */
    @JvmStatic fun pendingSuggest() { if (active) count(PENDING) }

    /** an answer of the model came that no decision used yet: the suggestions are computed a second time */
    @JvmStatic fun secondSuggest() { if (active) count(SECOND) }

    /** tests */
    @JvmStatic fun resetForTest() {
        active = false; sampled = false; seq = 0; upNs = 0L; sink = null; countSink = null; collectingTest = null; everyNth = 4; clock = RealClock
        for (i in 0 until N) open[i] = false
    }
}

/**
 * The run-queue wait of the calling thread: the second field of /proc/thread-self/schedstat (nanoseconds the thread was runnable but not running, since it
 * started). One cheap read of a file that stays open (the descriptor belongs to the thread that opened it: a call from another thread reopens), no allocation.
 * A file that cannot be opened or read is counted once (feel.schedstat.unreadable) and never tried again.
 */
object SchedStat {
    @JvmField @Volatile var path = "/proc/thread-self/schedstat"
    @Volatile @JvmField var unreadable = false
    private var counted = false
    private var file: RandomAccessFile? = null
    private var owner: Thread? = null
    private val buf = ByteArray(96)

    /** the run-queue wait so far in ns, or -1 when the file cannot be read */
    @Synchronized @JvmStatic fun waitNs(): Long {
        if (unreadable) return -1L
        try {
            var f = file
            val me = Thread.currentThread()
            if (f == null || owner !== me) {
                try { f?.close() } catch (_: Throwable) {}
                f = RandomAccessFile(path, "r"); file = f; owner = me
            }
            f.seek(0)
            val n = f.read(buf)
            if (n <= 0) return fail()
            // "run_ns wait_ns timeslices": skip the first number, read the second
            var i = 0
            while (i < n && buf[i] >= '0'.code.toByte() && buf[i] <= '9'.code.toByte()) i++
            if (i == 0 || i >= n || buf[i] != ' '.code.toByte()) return fail()
            i++
            var v = 0L; var digits = 0
            while (i < n && buf[i] >= '0'.code.toByte() && buf[i] <= '9'.code.toByte()) { v = v * 10 + (buf[i] - '0'.code.toByte()); i++; digits++ }
            return if (digits == 0) fail() else v
        } catch (_: Throwable) { return fail() }
    }

    private fun fail(): Long {
        unreadable = true
        try { file?.close() } catch (_: Throwable) {}
        file = null; owner = null
        if (!counted) {
            counted = true
            try { VbCollect.countOnly("feel.schedstat.unreadable") } catch (_: Throwable) {}
        }
        return -1L
    }

    /** tests */
    @Synchronized @JvmStatic fun resetForTest() {
        try { file?.close() } catch (_: Throwable) {}
        file = null; owner = null; unreadable = false; counted = false; path = "/proc/thread-self/schedstat"
    }
}
