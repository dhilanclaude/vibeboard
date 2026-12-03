// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

/**
 * "Only what typing needs" (setting `vb_quiet`, off by default; docs/engine-decoder.md, section "Battery": the quiet switch). One flag that stops all
 * measuring-only work at once. It is read at every field start ([VbCollect.refreshConfig], which applies it to the individual switches) and by the few
 * places that have no switch of their own (counters, the learner, the shadow scoring). The individual switches keep their values and keep working with it off.
 */
object Quiet {
    const val PREF = "vb_quiet"
    const val DEFAULT = false

    /** the effective state; false until the first read of the setting */
    @Volatile @JvmField var on = DEFAULT

    /** counters that are still counted with the switch on: the battery line itself and the words (the data screen's word count) */
    @JvmStatic fun countsAnyway(name: String): Boolean = name.startsWith("cpu.") || name.startsWith("words.") || name.startsWith(dev.vibeboard.engine.FnKeys.PREFIX) /* what the function keys learn from (only with that option) */ || name == "chars_typed"
}

/**
 * The battery account: thread CPU time of what the keyboard computes, by stage and group, per 100 committed words. Thread CPU time is
 * `Debug.threadCpuTimeNanos()` (the time the calling thread was on a core, not the time it waited), taken around a stage with [begin] and [end]: two clock
 * reads and three atomic additions, about a microsecond on a phone. The model's threads are read from the kernel ([dev.vibeboard.llm.ThreadCpu]).
 * The meter's own cost is estimated from a calibration (calls x cost of one pair) and counted in the group "measuring only", stage [Stage.METER].
 *
 * The totals live in memory and are added to the stored counters (`cpu.q0.<stage>.us` while the quiet switch was off, `cpu.q1....` while on, with `.n`
 * calls, `cpu.q?.words`, `cpu.q?.proc_us`: CPU time of the whole process) at every save and export ([flushInto]). Numbers only.
 */
object Cpu {
    const val NEEDED = 0
    const val DECISIONS = 1
    const val PREDICTIONS = 2
    const val MEASURE = 3
    val GROUPS = listOf("needed", "decisions", "predictions", "measure")
    val GROUP_LABELS = listOf("needed for typing", "language model decisions", "language model predictions", "measuring only")

    /** Every stage has one group and is measured at one place (never nested in another stage, so that sums do not count twice). */
    enum class Stage(val group: Int, val label: String) {
        // needed for the text
        TAP_LINK(NEEDED, "taps tied to their word"),
        KEY_PRIOR(NEEDED, "key targets ahead of the touch"),
        KEY_LABELS(NEEDED, "key label positions"),
        DECODE_LIVE(NEEDED, "the decoder's decision"),
        TOUCH_LEARN(NEEDED, "touch statistics of labeled words"),
        TOUCH_MODEL(NEEDED, "touch model of the decoder"),
        LEXICON(NEEDED, "lexicon, n-gram, own words"),
        PERSONAL(NEEDED, "personal store, learned words and corrections"),
        POSTURE(NEEDED, "posture of the thumbs"),
        KEY_VIZ(NEEDED, "key shape pictures (the trace of the regions)"),
        DRAW(NEEDED, "drawing the keyboard (main thread and render thread)"),
        STRAY_JOIN(NEEDED, "stray-space join"),
        // language model, decisions
        LLM_DECISION(DECISIONS, "model: decisions and context"),
        LLM_GLUE_DECISION(DECISIONS, "model decisions, keyboard side"),
        KEY_MODEL(DECISIONS, "model-mixed key targets"),
        // language model, predictions
        LLM_PREDICT(PREDICTIONS, "model: next-word predictions"),
        LLM_GLUE_PREDICT(PREDICTIONS, "predictions, keyboard side"),
        INDEX_BUILD(PREDICTIONS, "prediction index build (tokenizing on the model worker, indexing)"),
        // measuring only
        LLM_SHADOW(MEASURE, "shadow scoring (model and keyboard side)"),
        DECODER_SHADOW(MEASURE, "decoder in shadow"),
        KEY_SHADOW(MEASURE, "key targets in shadow"),
        TAP_COLLECT(MEASURE, "per-tap statistics and samples"),
        STATS_EXTRA(MEASURE, "confusion, race, sample rows"),
        POSTURE_SHADOW(MEASURE, "posture in shadow"),
        TUNING_LOG(MEASURE, "word records (tuning log)"),
        LEARNER(MEASURE, "learner"),
        OVERLAY(MEASURE, "overlays"),
        STORE_SAVE(MEASURE, "saving the statistics"),
        METER(MEASURE, "this account (estimated)");

        val key: String = name.lowercase()
    }

    private val N = Stage.values().size

    /** the clock: the calling thread's CPU time in ns; tests replace it */
    @Volatile @JvmField var clock: () -> Long = { try { android.os.Debug.threadCpuTimeNanos() } catch (_: Throwable) { 0L } }

    /** false: [begin] returns 0 and nothing is measured */
    @Volatile @JvmField var enabled = true

    private val ns = AtomicLongArray(N)
    private val calls = AtomicLongArray(N)
    private val pairs = AtomicLong()
    private val words = AtomicLong()
    private val flushedNs = LongArray(N)
    private val flushedCalls = LongArray(N)
    private var flushedPairs = 0L
    private var flushedWords = 0L
    private var flushedProcMs = try { android.os.Process.getElapsedCpuTime() } catch (_: Throwable) { -1L }   // from the first use of the account (the keyboard starting), not from the process start
    @Volatile private var pairNs = 0L

    @JvmStatic fun begin(): Long {
        if (!enabled || Keep.isPassword()) return 0L   // nothing is measured in a password field
        val t = clock()   // 0: no thread clock on this device (or a test): nothing is measured
        if (t != 0L) pairs.incrementAndGet()
        return t
    }

    @JvmStatic fun end(stage: Stage, t0: Long) {
        if (t0 == 0L || Keep.isPassword()) return
        val d = clock() - t0
        if (d >= 0) ns.addAndGet(stage.ordinal, d)
        calls.incrementAndGet(stage.ordinal)
    }

    /** CPU time measured elsewhere (the model's threads) */
    @JvmStatic fun add(stage: Stage, nanos: Long, count: Int = 1) {
        if (!enabled || Keep.isPassword() || nanos < 0) return
        ns.addAndGet(stage.ordinal, nanos); calls.addAndGet(stage.ordinal, count.toLong())
    }

    inline fun <T> measure(stage: Stage, block: () -> T): T {
        val t = begin()
        try { return block() } finally { end(stage, t) }
    }

    /** one committed word typed or picked (not a prediction picked): the denominator of every figure */
    @JvmStatic fun word() { if (!Keep.isPassword()) words.incrementAndGet() }

    fun nanosOf(stage: Stage): Long = ns.get(stage.ordinal)
    fun callsOf(stage: Stage): Long = calls.get(stage.ordinal)
    fun wordsNow(): Long = words.get()

    /** The cost of one begin/end pair in ns on this thread, measured once (2000 pairs). */
    @JvmStatic fun calibrate(): Long {
        if (pairNs > 0) return pairNs
        val c = clock
        if (c() == 0L) return 0L
        var sink = 0L
        val t0 = System.nanoTime()
        for (i in 0 until 2000) { val a = c(); sink += c() - a }
        pairNs = ((System.nanoTime() - t0) / 2000).coerceAtLeast(1L)
        if (sink == Long.MIN_VALUE) pairNs++
        return pairNs
    }

    /** the render thread's CPU at the last flush (ns; -1 until the first read, which only sets the baseline) */
    private var flushedRender = -1L

    private fun procMs(): Long = try { android.os.Process.getElapsedCpuTime() } catch (_: Throwable) { 0L }

    /**
     * Adds what was measured since the last call to the counters of [store] in [week] (under `cpu.q1.` while [quiet], else `cpu.q0.`). Called at save and export, and
     * when the switch changes. The counting itself refuses in a private field ([Keep]); the baselines move on either way.
     */
    @Synchronized fun flushInto(store: StatsStore, week: Int, quiet: Boolean) {
        val q = if (quiet) "cpu.q1." else "cpu.q0."
        // Only the account of itself (a save, the meter) and the process time since the last flush: nothing is added, so that a flush which finds nothing new does not make
        // the store look changed (a save would follow it); everything comes with the next flush that has activity
        var any = words.get() != flushedWords
        for (s in Stage.values()) if (!any && s != Stage.METER && s != Stage.STORE_SAVE && (ns.get(s.ordinal) != flushedNs[s.ordinal] || calls.get(s.ordinal) != flushedCalls[s.ordinal])) any = true
        if (!any) return
        // the render thread's CPU since the last flush belongs to the stage DRAW (read from the kernel like the model's threads; counted with no call)
        try {
            val rt = dev.vibeboard.llm.ThreadCpu.modelNanos("RenderThread")
            if (flushedRender >= 0 && rt > flushedRender) add(Stage.DRAW, rt - flushedRender, 0)
            if (rt > 0) flushedRender = rt
        } catch (_: Throwable) {}
        val per = calibrate()
        val p = pairs.get()
        val meterNs = (p - flushedPairs) * per
        flushedPairs = p
        for (s in Stage.values()) {
            val i = s.ordinal
            var d = ns.get(i) - flushedNs[i]; val n = calls.get(i) - flushedCalls[i]
            flushedNs[i] = ns.get(i); flushedCalls[i] = calls.get(i)
            if (s == Stage.METER) { d = meterNs }
            if (d > 0) store.count(week, q + s.key + ".us", d / 1000)
            if (n > 0 && s != Stage.METER) store.count(week, q + s.key + ".n", n)
        }
        val w = words.get(); val dw = w - flushedWords; flushedWords = w
        if (dw > 0) store.count(week, q + "words", dw)
        val pm = procMs()
        if (flushedProcMs >= 0 && pm > flushedProcMs) store.count(week, q + "proc_us", (pm - flushedProcMs) * 1000)
        flushedProcMs = pm
        flushModel(store, week, dw)
    }

    /** the group sums of the unflushed part plus nothing else: for tests and the overlay */
    fun groupNanos(group: Int): Long = Stage.values().filter { it.group == group }.sumOf { ns.get(it.ordinal) }

    fun resetForTest() {
        for (i in 0 until N) { ns.set(i, 0); calls.set(i, 0); flushedNs[i] = 0; flushedCalls[i] = 0 }
        pairs.set(0); words.set(0); flushedPairs = 0; flushedWords = 0; flushedProcMs = -1L; pairNs = 0
        for (i in 0 until M_SLOTS) { mCalls.set(i, 0); mWallNs.set(i, 0); mCpuNs.set(i, 0); mFlushedCalls[i] = 0; mFlushedWall[i] = 0; mFlushedCpu[i] = 0 }
        mFlushedTotal = -1L; mFlushedWords = 0; mLastSlot = -1; flushedRender = -1L
    }


    // ---- the model's thread settings and what they cost (schema 34, battery.model; docs/engine-decoder.md section 71)
    // Per model call: wall time, CPU time of the model's threads inside the call; per flush: CPU time of the model's threads outside any call (spinning
    // or waking: the part that "threads wait instead of spinning" is meant to remove), and the words typed. Everything is kept per build and per setting in
    // effect (threads, waiting or spinning), so that one export compares the settings the user tried. Counters cpu.m.BUILD.tN.wW.{calls,wall_us,cpu_us,idle_us,words}.

    private const val M_SLOTS = 17 * 2
    private val mCalls = AtomicLongArray(M_SLOTS)
    private val mWallNs = AtomicLongArray(M_SLOTS)
    private val mCpuNs = AtomicLongArray(M_SLOTS)
    private val mFlushedCalls = LongArray(M_SLOTS)
    private val mFlushedWall = LongArray(M_SLOTS)
    private val mFlushedCpu = LongArray(M_SLOTS)
    private var mFlushedTotal = -1L
    private var mFlushedWords = 0L
    @Volatile private var mLastSlot = -1

    private fun slot(threads: Int, poll: Int) = threads.coerceIn(0, 16) * 2 + (if (poll == 0) 1 else 0)

    /** One model call: [wallNs] from the start to the end of the job, [cpuNs] of the model's threads in it, under the settings in effect. */
    @JvmStatic fun modelCall(wallNs: Long, cpuNs: Long, threads: Int, poll: Int) {
        if (!enabled || Keep.isPassword() || wallNs < 0) return
        val s = slot(threads, poll)
        mLastSlot = s
        mCalls.incrementAndGet(s); mWallNs.addAndGet(s, wallNs); mCpuNs.addAndGet(s, cpuNs.coerceAtLeast(0L))
    }

    private fun mKey(s: Int) = "cpu.m." + BuildMark.versionCode + ".t" + s / 2 + ".w" + s % 2 + "."

    /** called by [flushInto] with the words counted since the last flush */
    private fun flushModel(store: StatsStore, week: Int, newWords: Long) {
        var jobCpu = 0L
        for (s in 0 until M_SLOTS) {
            val c = mCalls.get(s); val w = mWallNs.get(s); val u = mCpuNs.get(s)
            val dc = c - mFlushedCalls[s]; val dw = w - mFlushedWall[s]; val du = u - mFlushedCpu[s]
            mFlushedCalls[s] = c; mFlushedWall[s] = w; mFlushedCpu[s] = u
            jobCpu += du
            if (dc > 0) { val k = mKey(s); store.count(week, k + "calls", dc); store.count(week, k + "wall_us", dw / 1000); store.count(week, k + "cpu_us", du / 1000) }
        }
        val last = mLastSlot
        if (last < 0) { mFlushedWords += newWords; return }   // no model call yet: nothing to attribute the words to
        val total = if (mFlushedTotal >= 0 || jobCpu > 0 || newWords > 0) dev.vibeboard.llm.ThreadCpu.modelNanos() else 0L
        if (total > 0) {
            if (mFlushedTotal >= 0 && total >= mFlushedTotal) {
                val idle = (total - mFlushedTotal - jobCpu).coerceAtLeast(0L)   // the threads were not in a job: spinning, waking, or the load and priming
                if (idle > 0) store.count(week, mKey(last) + "idle_us", idle / 1000)
            }
            mFlushedTotal = total
        }
        if (newWords > 0) store.count(week, mKey(last) + "words", newWords)
    }

    /** One row of battery.model: what the model cost under one setting in one build. */
    class ModelRow(val build: Long, val threads: Int, val wait: Boolean, val calls: Long, val wallUs: Long, val cpuUs: Long, val idleUs: Long, val words: Long) {
        fun cpuPerCallMs(): Double? = if (calls <= 0) null else cpuUs / 1000.0 / calls
        fun wallPerCallMs(): Double? = if (calls <= 0) null else wallUs / 1000.0 / calls
        /** model CPU time in calls plus outside them, per 100 words, in ms */
        fun cpuPer100WordsMs(): Double? = if (words <= 0) null else (cpuUs + idleUs) / 1000.0 * 100.0 / words
        fun wallPer100WordsMs(): Double? = if (words <= 0) null else wallUs / 1000.0 * 100.0 / words
    }

    /** Reads the counters cpu.m.* (summed over the weeks) into rows, ordered by build, threads, waiting. */
    fun modelRows(counterSums: Map<String, Long>): List<ModelRow> {
        val parts = HashMap<String, LongArray>()   // "build.t.w" -> calls, wall, cpu, idle, words
        for ((name, v) in counterSums) {
            if (!name.startsWith("cpu.m.")) continue
            val f = name.removePrefix("cpu.m.").split('.')
            if (f.size != 4) continue
            val i = when (f[3]) { "calls" -> 0; "wall_us" -> 1; "cpu_us" -> 2; "idle_us" -> 3; "words" -> 4; else -> continue }
            parts.getOrPut(f[0] + "." + f[1] + "." + f[2]) { LongArray(5) }[i] += v
        }
        return parts.map { (k, a) ->
            val f = k.split('.')
            ModelRow(f[0].toLongOrNull() ?: 0L, f[1].removePrefix("t").toIntOrNull() ?: 0, f[2] == "w1", a[0], a[1], a[2], a[3], a[4])
        }.sortedWith(compareBy({ it.build }, { it.threads }, { it.wait }))
    }

    /** the thread settings of the latest model call: (threads, 1 when waiting else 0); null before the first call */
    @JvmStatic fun modelInEffect(): Pair<Int, Int>? = mLastSlot.let { if (it < 0) null else (it / 2) to (it % 2) }

    /** the data screen's lines for the model rows that have enough calls (newest build first) */
    fun modelLines(rows: List<ModelRow>, minCalls: Long = 30): List<String> = rows.filter { it.calls >= minCalls }.sortedByDescending { it.build }.take(4).map { r ->
        "Model, build " + r.build + ", " + r.threads + " threads " + (if (r.wait) "waiting" else "spinning") + ": " + r.calls + " calls, CPU per call " +
            String.format(java.util.Locale.ROOT, "%.1f", r.cpuPerCallMs()!!) + " ms, wall per call " + String.format(java.util.Locale.ROOT, "%.1f", r.wallPerCallMs()!!) + " ms" +
            (r.cpuPer100WordsMs()?.let { ", CPU per 100 words " + fmt(it) } ?: "")
    }

    /** One column of the battery line: microseconds per group over [words] words, for the quiet state [quiet]. */
    class Column(val quiet: Boolean, val words: Long, val procUs: Long, val groupUs: LongArray, val stageUs: Map<String, Long>) {
        /** milliseconds of CPU time per 100 words of [group], null with no words */
        fun per100Ms(group: Int): Double? = if (words <= 0) null else groupUs[group] * 100.0 / words / 1000.0
        fun procPer100Ms(): Double? = if (words <= 0 || procUs <= 0) null else procUs * 100.0 / words / 1000.0
        fun stagePer100Ms(key: String): Double? = if (words <= 0) null else (stageUs[key] ?: 0L) * 100.0 / words / 1000.0
    }

    /** Reads the stored counters (summed over weeks) into the columns "quiet off" and "quiet on". [counterSum] gives the sum of one counter name over all weeks. */
    fun columns(counterSum: (String) -> Long?): List<Column> = listOf(false, true).map { quiet ->
        val q = if (quiet) "cpu.q1." else "cpu.q0."
        val g = LongArray(GROUPS.size)
        val per = LinkedHashMap<String, Long>()
        for (s in Stage.values()) { val v = counterSum(q + s.key + ".us") ?: 0L; per[s.key] = v; g[s.group] += v }
        Column(quiet, counterSum(q + "words") ?: 0L, counterSum(q + "proc_us") ?: 0L, g, per)
    }

    /** the battery line as text, two lines (quiet off, quiet on) or one when only one state has words; "no data yet" otherwise */
    fun lines(cols: List<Column>, minWords: Long = 20): List<String> {
        val out = ArrayList<String>()
        for (c in cols) {
            if (c.words < minWords) continue
            fun f(g: Int) = fmt(c.per100Ms(g)!!)
            out.add((if (c.quiet) "Quiet on" else "Quiet off") + " (" + c.words + " words), CPU per 100 words: needed " + f(NEEDED) + " | model decisions " + f(DECISIONS) +
                " | model predictions " + f(PREDICTIONS) + " | measuring only " + f(MEASURE) + (c.procPer100Ms()?.let { " | whole keyboard process " + fmt(it) } ?: ""))
        }
        return out
    }

    fun fmt(ms: Double): String = if (ms >= 1000) String.format(java.util.Locale.ROOT, "%.1f s", ms / 1000) else String.format(java.util.Locale.ROOT, "%.0f ms", ms)
}
