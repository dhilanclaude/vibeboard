// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.Context
import android.os.Build
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmRuntime
import dev.vibeboard.llm.ThreadCpu
import dev.vibeboard.llm.ThreadSetup
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread priorities of the keyboard (LoadPerf step 4, switch [LoadPerf.STEP_PRIORITY], on by default; off = the old values, restored at the next field).
 * The one place that owns the table: a thread the user is waiting for runs at a higher priority (a lower nice value), background work at a lower one.
 * Nothing is changed per key: a thread gets its value once (at its creation or at the start of a field) and keeps it.
 *
 * Android: Process.setThreadPriority(tid, nice) sets the Linux nice value (-20 most favorable .. 19 least) and, at 10 and above, moves the thread to the
 * background scheduling group (far less CPU under load). The Java Thread.setPriority values map to nice through ART's table: MIN_PRIORITY (1) = 19 (background
 * group), 2 = 16, 3 = 13, NORM_PRIORITY - 1 (4) = 10 (background group), NORM_PRIORITY (5) = 0, 6 = -2, 7 = -4. What an app may lower its nice to is limited by the
 * system (RLIMIT_NICE): [apply] therefore walks a ladder of values (best first), reads the value back, and counts what was accepted or refused
 * (counters priority.raised|lowered|refused|kept|seen.ROLE.VALUE, numbers only; "n4" is nice -4; "seen.main" is the main thread's own nice, "kept" a thread that
 * already had the wanted value or better). The emulator probe (file vb_test_prioprobe.txt, see [probe]) writes
 * what the system accepts, and the real value of every thread, into files/vb_test_prioprobe.out.
 *
 * Rules: (1) a thread's priority is never lowered by accident: the main thread's nice is read first (the framework already boosts it, about -10), a thread is only
 * raised (made more negative) when it is worse than the value wanted, and the main thread itself is left alone unless its nice is worse than 0. (2) The threads the
 * main thread waits for are always kept strictly worse (a higher nice) than the main thread's own nice, so they can never starve input: a ladder value at or below
 * the main thread's nice is skipped, and a thread of ours that turns out better than the main thread is put one above it at the next field.
 *
 * Table (nice values; "before" is what the code did before this step):
 *   thread (role)                                        creation site                              before            after (step on)
 *   keyboard main thread (main)                          the process                                usually about -10 (framework boost)  unchanged; only when worse than 0: -4, else -2, else 0
 *   InputLogicHandler, the suggest/decision thread       InputLogicHandler (HandlerThread)          0                 first accepted of -8, -6, -4, -2 that is worse than the main thread's nice
 *   vb-llm: live model worker + its compute threads      LlmEngine.thread, LlmBackend.setWorkerNice 0 (setup NORMAL)  -4, else -2, worse than the main thread's nice (LlmEngine.niceOverride; only when the model setup is NORMAL,
 *        the commit waits for it (CascadeLive, Suggest); compute threads inherit the worker's value at their creation;    the presets Foreground and the low one keep their own value)
 *        log-only and shadow jobs run on this worker too, behind every decision job; a running one delays nothing more than before (no preemption)
 *   vb-key-priors (key prior thread)                     KeyPriors.executor                          main + 1 (clamped -4..1, set by KeyPriors itself, follows the main thread)  unchanged code: -3 with the main thread at -4
 *   vb-llm2: comparison model worker + compute threads   LlmEngine.thread (slot 1)                   0                 5 (LESS_FAVORABLE-ish, stays in the foreground group: it feeds the comparison feature)
 *   vb-inspector (decision inspector evaluations)        DecisionInspector.executor                  0                 10 (BACKGROUND; a debug view)
 *   unchanged, listed so the whole inventory is in one place:
 *   vb-stray-join, vb-space-repair (Java NORM - 1)       shadow/StrayJoin, SpaceRepair               10 (background group)     unchanged (background, as the job wants)
 *   vb-key-viz (render), vb-symbol-hints, vb-key-labels  engine/KeyViz, SymbolPos, KeyLabels        19 (MIN_PRIORITY)         unchanged (already the lowest; the probe reads the real value)
 *   vb-decoder, vb-lexicon (decoder shadow)              shadow/DecoderShadow                       19                unchanged
 *   vb-save-hub, vb-collect, vb-personal, vb-learner,    SaveHub, VbCollect, VbPersonal, VbLearner,  19               unchanged (store saves, compaction, exports all run on these)
 *   vb-corr, vb-caps, vb-numrow-shadow, vb-modes,        LearnedCorrections, LearnedCapitals, NumRowShadow, ModesShadow,
 *   vb-punct-shadow, vb-predict-index                    PunctShadow, PredictIndexStore             19 (vb-predict-index: an earlier build starved the index build with a lower class: left as it was)
 *   vb-personal-predict, fixmsg (the user waits for them) VbPredict.personalWorker, FixMessage       0                 unchanged
 *   emoji-*, vb-inherited, vb-llm-clean, coroutine pools (Dispatchers.IO / Default)  various one-shot builds and settings screens   0   unchanged (short, or shared with the UI)
 *
 * [apply] runs at every field start on the main thread and is cheap: the scan of the model threads by name (/proc) runs on its own short thread, at most once per
 * field start (and not twice within a second), and once after every model load completes (the compute threads are made then, and the load put the worker back
 * to the default value); the worker also asks [LlmEngine.niceProvider] for its value at each load, before the compute threads exist, so they inherit it.
 * Each scan judges the threads by their real nice value, never by what this object remembers.
 */
object ThreadPrio {
    const val MAIN = "main"
    const val HANDLER = "handler"
    const val MODEL = "model"
    const val COMPARE = "compare"
    const val FEATURE_BG = "feature_bg"
    const val LOG_BG = "log_bg"

    const val NICE_INPUT = -4        // Process.THREAD_PRIORITY_DISPLAY
    const val NICE_FALLBACK = -2     // Process.THREAD_PRIORITY_FOREGROUND
    /** what the main thread is raised to, in this order, only when its nice is worse than 0 (normally it already has the framework's boost) */
    @JvmField val MAIN_LADDER = intArrayOf(-4, -2, 0)
    /** the suggest/decision thread, best first */
    @JvmField val HANDLER_LADDER = intArrayOf(-8, -6, -4, -2)
    /** the model worker and its compute threads, best first */
    @JvmField val MODEL_LADDER = intArrayOf(-4, -2)
    const val NICE_FEATURE_BG = 5
    const val NICE_LOG_BG = 10       // Process.THREAD_PRIORITY_BACKGROUND
    private const val NICE_DEFAULT = 0
    /** at most one scan of the model threads per field start, and never two within this time (a burst of field starts) */
    private const val MIN_RESCAN_MS = 1_000L

    // ---- seams for tests (a plain JVM has no Process) ----
    @JvmField var setNice: (Int, Int) -> Unit = { tid, nice -> android.os.Process.setThreadPriority(tid, nice) }
    @JvmField var getNice: (Int) -> Int = { tid -> android.os.Process.getThreadPriority(tid) }
    @JvmField var myTid: () -> Int = { android.os.Process.myTid() }
    @JvmField var mainTid: () -> Int = { android.os.Process.myPid() }
    /** tests: replaces the check for a real Android (SDK_INT > 0) */
    @JvmField var available: () -> Boolean = { Build.VERSION.SDK_INT > 0 }
    /** tests: the two engines (live, comparison) if they exist, and the threads of a name, and the runner of the scan (a thread of its own) */
    @JvmField var engines: () -> Pair<LlmEngine?, LlmEngine?> = { LlmRuntime.liveEngineIfCreated() to LlmRuntime.comparisonEngineIfCreated() }
    @JvmField var tidsOf: (String) -> IntArray = { ThreadCpu.tidsOf(it) }
    @JvmField var runScan: (Runnable) -> Unit = { r -> Thread(r, "vb-prio").also { it.isDaemon = true }.start() }

    // ---- counters: collected in memory, written into the collected fields' counters when a field is collected from ----
    private val pending = ConcurrentHashMap<String, AtomicLong>()

    /** a numbers-only counter of the load-performance steps (priority.*, adpf.*); [flushCounters] writes them */
    @JvmStatic fun count(name: String, by: Long = 1) { pending.getOrPut(name) { AtomicLong() }.addAndGet(by) }

    @JvmStatic fun flushCounters() {
        if (pending.isEmpty()) return
        try {
            if (!VbCollect.collectingTaps()) return // stays in memory until a field is collected from
            for ((k, v) in pending) { val n = v.getAndSet(0); if (n > 0) VbCollect.countOnly(k, n) }
        } catch (_: Throwable) {}
    }

    /** tests */
    @JvmStatic fun pendingForTest(): Map<String, Long> = pending.mapValues { it.value.get() }.filterValues { it > 0 }
    @JvmStatic fun resetForTest() {
        pending.clear(); applied.clear(); original.clear(); handlerTidValue = 0; modelTids = IntArray(0)
        scannedLive = null; scannedCmp = null; scannedOn = null; scannedAt = 0L; scannedLoads = -1; mainSeen = Int.MIN_VALUE; modelAccepted = ThreadSetup.NO_NICE
        scanning.set(false); rescanAgain.set(false); scans = 0; hooksInstalled.set(false)
    }

    /** tests: the number of scans of the model threads started */
    @Volatile @JvmField var scans = 0

    private fun valueName(v: Int) = if (v < 0) "n${-v}" else v.toString()
    private fun tally(kind: String, role: String, v: Int) = count("priority.$kind.$role.${valueName(v)}")

    // ---- state ----
    private val applied = ConcurrentHashMap<Int, Int>()      // tid -> the nice value this object set
    private val original = ConcurrentHashMap<Int, Int>()     // tid -> its nice value before
    @Volatile private var handlerTidValue = 0
    /** the thread ids of the live model (worker and compute threads) as of the last scan; the performance hint session uses them */
    @Volatile @JvmField var modelTids: IntArray = IntArray(0)
    @JvmStatic fun handlerTid(): Int = handlerTidValue
    private var scannedLive: Any? = null
    private var scannedCmp: Any? = null
    private var scannedOn: Boolean? = null
    private var scannedAt = 0L
    private var scannedLoads = -1
    private val scanning = AtomicBoolean()
    private val rescanAgain = AtomicBoolean()
    @Volatile private var mainSeen = Int.MIN_VALUE                       // the main thread's nice as last counted
    @Volatile private var modelAccepted = ThreadSetup.NO_NICE            // the model value the system accepted last

    /** the main thread's nice now (read every time: the framework changes it with the process state); counted as priority.seen.main.VALUE when it changes */
    private fun mainNow(): Int {
        val m = try { getNice(mainTid()) } catch (_: Throwable) { NICE_DEFAULT }
        if (m != mainSeen) { mainSeen = m; tally("seen", MAIN, m) }
        return m
    }

    /** the first value of [ladder] that is strictly worse than the main thread's nice [main] (the model worker's wanted value), or [ThreadSetup.NO_NICE] when none is */
    @JvmStatic fun modelWant(main: Int): Int {
        val a = modelAccepted
        if (a != ThreadSetup.NO_NICE && a > main) return a
        for (v in MODEL_LADDER) if (v > main) return v
        return ThreadSetup.NO_NICE
    }

    /** the suggest/decision handler thread has started (called once per InputLogicHandler, from its constructor); [tid] is the thread id */
    @JvmStatic fun handlerStarted(tid: Int) {
        handlerTidValue = tid
        installHooks()
        try { if (available() && LoadPerf.on(LoadPerf.STEP_PRIORITY)) applyTo(tid, HANDLER, true, mainNow()) } catch (_: Throwable) {}
    }

    /** the keyboard is being destroyed: the hint session goes, the counters are written */
    @JvmStatic fun destroyed() { PerfHints.close(); flushCounters() }

    /** Called at every field start (main thread): puts the threads of the table at their values (or back, with the step off), starts the hint session (step 5). */
    @JvmStatic fun apply(context: Context?) {
        try {
            installHooks()
            if (available()) {
                val on = LoadPerf.on(LoadPerf.STEP_PRIORITY)
                val main = mainNow()
                applyTo(mainTid(), MAIN, on, main)
                val h = handlerTidValue
                if (h != 0) applyTo(h, HANDLER, on, main)
                models(on, main)
                if (context != null) probeIfAsked(context)
            }
        } catch (_: Throwable) {}
        try { PerfHints.apply(context) } catch (_: Throwable) {}
        flushCounters()
    }

    /** the calling thread of a background worker takes [nice] (step on only); call as the first thing a worker thread does (see [lowered]) */
    @JvmStatic fun lowerCurrent(role: String, nice: Int) {
        try {
            if (!available() || !LoadPerf.on(LoadPerf.STEP_PRIORITY)) return
            val tid = myTid()
            if (getNice(tid) >= nice) { tally("kept", role, nice); return } // already as low or lower: never made more favorable by a "lowering"
            setNice(tid, nice)
            tally(if (getNice(tid) == nice) "lowered" else "refused", role, nice)
        } catch (_: Throwable) { tally("refused", role, nice) }
    }

    /** a thread body that first lowers its own priority ([lowerCurrent]) */
    @JvmStatic fun lowered(body: Runnable, role: String, nice: Int): Runnable = Runnable { lowerCurrent(role, nice); body.run() }

    // ---- raising ----
    /**
     * Walks [ladder] (best first) for [tid], whose nice value is [cur] now: values at or below [floor] (the main thread's nice; pass -20 for the main thread itself)
     * are skipped, a thread that already has the value or better is kept as it is (never lowered), otherwise the value is set and read back. Every try is
     * counted. Returns the value the thread has now, or null when none was accepted.
     */
    private fun raise(tid: Int, role: String, ladder: IntArray, cur: Int, floor: Int): Int? {
        if (!applied.containsKey(tid)) original[tid] = cur
        for (v in ladder) {
            if (v <= floor) continue
            if (cur <= v) { tally("kept", role, cur); applied[tid] = cur; return cur }
            try {
                setNice(tid, v)
                if (getNice(tid) == v) { tally("raised", role, v); applied[tid] = v; return v }
            } catch (_: Throwable) {}
            tally("refused", role, v)
        }
        return null
    }

    /** [main] is the main thread's nice now */
    private fun applyTo(tid: Int, role: String, on: Boolean, main: Int) {
        val now = applied[tid]
        if (on) {
            if (role == MAIN) { if (now == null && main > 0) raise(tid, role, MAIN_LADDER, main, -20) }
            else if (now == null) raise(tid, role, HANDLER_LADDER, curNice(tid), main)
            else keepBelowMain(tid, role, main)
        } else if (now != null) {
            try { setNice(tid, original[tid] ?: NICE_DEFAULT) } catch (_: Throwable) {}
            applied.remove(tid)
        }
    }

    private fun curNice(tid: Int): Int = try { getNice(tid) } catch (_: Throwable) { NICE_DEFAULT }

    /** a thread of ours must stay strictly worse than the main thread: when the main thread's nice has moved past it, it goes one above it (never above 0) */
    private fun keepBelowMain(tid: Int, role: String, main: Int) {
        if (main >= 0) return
        val cur = curNice(tid)
        if (cur >= main + 1) return
        val v = main + 1
        try { setNice(tid, v); if (getNice(tid) == v) { tally("lowered", role, v); applied[tid] = v } } catch (_: Throwable) { tally("refused", role, v) }
    }

    // ---- the model threads ----
    // Why a scan by name: the worker's nice value is set by the engine itself before the model creates its compute threads (LlmEngine.niceProvider), but the worker is
    // put back to the default value at every model load and setup change, and the compute threads are made at a load: so the real threads are looked at by name
    // once at every field start (on a thread of its own, never per key) and once after every load completes, and every one that is not where it should be is set.
    private val hooksInstalled = AtomicBoolean()
    private val nicer: (LlmEngine) -> Int = { e -> providerNice(e) }
    private val afterLoad: (LlmEngine) -> Unit = { _ -> modelLoaded() }

    /** the engine asks for the live worker's value at a load (it may come before the first field start that looks at the engine) and tells when a load is done */
    private fun installHooks() {
        if (!hooksInstalled.compareAndSet(false, true)) return
        LlmEngine.niceProvider = nicer
        LlmEngine.loadedListener = afterLoad
    }

    /** the nice value the worker of [e] takes at a model load (its own thread, before the compute threads exist); only the live model's, only with the step on */
    private fun providerNice(e: LlmEngine): Int {
        if (!available() || !LoadPerf.on(LoadPerf.STEP_PRIORITY) || e.workerName != ThreadCpu.NAME) return ThreadSetup.NO_NICE
        return modelWant(mainNow())
    }

    /** a model load has completed (the engine's worker thread): its compute threads exist now */
    private fun modelLoaded() {
        try { if (available() && LoadPerf.on(LoadPerf.STEP_PRIORITY)) startScan() } catch (_: Throwable) {}
    }

    private fun models(on: Boolean, main: Int) {
        val (live, cmp) = engines()
        live?.niceOverride = if (on) modelWant(main) else ThreadSetup.NO_NICE
        cmp?.niceOverride = if (on) NICE_FEATURE_BG else ThreadSetup.NO_NICE
        if (live == null && cmp == null) { scannedLive = null; scannedCmp = null; scannedOn = on; scannedLoads = -1; return }
        val now = System.currentTimeMillis()
        val loads = live?.loadCount ?: 0
        val changed = live !== scannedLive || cmp !== scannedCmp || on != scannedOn || loads != scannedLoads
        if (!changed && now - scannedAt < MIN_RESCAN_MS) return
        scannedLive = live; scannedCmp = cmp; scannedOn = on; scannedLoads = loads; scannedAt = now
        startScan()
    }

    /** one scan of the model threads on a thread of its own; one asked for while another runs makes that one run again when it is done */
    private fun startScan() {
        if (!scanning.compareAndSet(false, true)) { rescanAgain.set(true); return }
        scans++
        try {
            runScan(Runnable {
                try { do { rescanAgain.set(false); scanModels() } while (rescanAgain.get()) } catch (_: Throwable) {} finally { scanning.set(false) }
            })
        } catch (_: Throwable) { scanning.set(false) }
    }

    /** looks at the real threads named like the model workers and sets each one that is not where it should be (runs off the main thread) */
    private fun scanModels() {
        val on = LoadPerf.on(LoadPerf.STEP_PRIORITY)
        val (live, cmp) = engines()
        val main = mainNow()
        val liveName = live?.workerName; val cmpName = cmp?.workerName
        val liveNormal = live?.threadSetup()?.priority == ThreadSetup.PRIORITY_NORMAL
        val cmpNormal = cmp?.threadSetup()?.priority == ThreadSetup.PRIORITY_NORMAL
        if (liveName != null) {
            val tids = tidsOf(liveName)
            modelTids = tids
            if (liveNormal) for (tid in tids) {
                if (on) modelRaise(tid, main) else modelNice(tid, MODEL, NICE_DEFAULT)
            }
            PerfHints.threadsChanged()
        }
        if (cmpName != null && cmpNormal) for (tid in tidsOf(cmpName)) modelNice(tid, COMPARE, if (on) NICE_FEATURE_BG else NICE_DEFAULT)
    }

    /**
     * One thread of the live model (step on), judged by its real nice value now: one that is strictly worse than the main thread's and already raised is left alone,
     * one that is better than the main thread's goes one above it, and one that is at 0 or worse (never set, put back to the default by a model load, or a new
     * compute thread) takes the ladder [MODEL_LADDER] below the main thread's nice. The accepted value is remembered for the next model load.
     */
    private fun modelRaise(tid: Int, main: Int) {
        val cur = curNice(tid)
        if (cur < 0 && cur > main && applied[tid] != null) return
        if (cur <= main && main < 0) { keepBelowMain(tid, MODEL, main); return }
        if (cur >= 0 && applied[tid].let { it != null && it != NICE_DEFAULT }) count("priority.reapplied.model")
        val v = raise(tid, MODEL, MODEL_LADDER, cur, main)
        if (v != null && v < 0) modelAccepted = v
    }

    /** sets [tid] to [want] (the compute threads of the comparison model; the live model's threads when the step goes off) */
    private fun modelNice(tid: Int, role: String, want: Int) {
        if (applied[tid] == want) return
        try {
            if (want > NICE_DEFAULT && curNice(tid) >= want) { tally("kept", role, want); applied[tid] = want; return } // already as low: no "lowering" that raises
            setNice(tid, want)
            val ok = getNice(tid) == want
            applied[tid] = want
            if (want != NICE_DEFAULT) tally(if (ok) (if (want < 0) "raised" else "lowered") else "refused", role, want)
        } catch (_: Throwable) { tally("refused", role, want) }
    }

    // ---- the emulator probe ----
    /**
     * When the file vb_test_prioprobe.txt exists in the app's files directory (the emulator rig puts it there; it is deleted here), a scratch thread tries a list of
     * nice values, reads each back, and writes the result and the real nice value and scheduling group of every thread into vb_test_prioprobe.out. Nothing is kept
     * or exported.
     */
    private fun probeIfAsked(context: Context) {
        val flag = File(context.filesDir, "vb_test_prioprobe.txt")
        if (!flag.isFile) return
        flag.delete()
        val out = File(context.filesDir, "vb_test_prioprobe.out")
        val t = Thread({
            try { out.writeText(probe()) } catch (e: Throwable) { try { out.writeText("probe failed " + e.javaClass.simpleName) } catch (_: Throwable) {} }
        }, "vb-prio-probe")
        t.isDaemon = true; t.start()
    }

    /** the text of the probe: sdk, for each value tried what the system did, then every thread's name, nice value and group */
    @JvmStatic fun probe(): String {
        val sb = StringBuilder()
        sb.append("sdk=").append(Build.VERSION.SDK_INT).append('\n')
        val tid = myTid()
        val before = getNice(tid)
        sb.append("scratch thread start=").append(before).append('\n')
        for (v in intArrayOf(-1, -2, -4, -6, -8, -10, -12, -16, -19, 1, 5, 9, 10, 19, 0)) {
            val r = try { setNice(tid, v); "read=" + getNice(tid) } catch (e: Throwable) { "refused " + e.javaClass.simpleName }
            sb.append("set ").append(v).append(' ').append(r).append('\n')
        }
        try { setNice(tid, before) } catch (_: Throwable) {}
        val dir = File("/proc/self/task").list() ?: emptyArray()
        for (d in dir.sortedBy { it.toIntOrNull() ?: 0 }) {
            val id = d.toIntOrNull() ?: continue
            val name = try { File("/proc/self/task/$d/comm").readText().trim() } catch (_: Throwable) { "?" }
            val nice = try { getNice(id) } catch (_: Throwable) { Int.MIN_VALUE }
            val group = try { File("/proc/self/task/$d/cgroup").readLines().firstOrNull { it.contains("cpuset") || it.contains("schedtune") || it.contains("cpu:") } ?: "" } catch (_: Throwable) { "" }
            sb.append("thread ").append(id).append(' ').append(name).append(" nice=").append(nice).append(' ').append(group.takeLast(40)).append('\n')
        }
        return sb.toString()
    }
}
