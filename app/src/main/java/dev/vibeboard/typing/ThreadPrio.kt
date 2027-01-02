// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.Context
import android.os.Build
import dev.vibeboard.collect.VbCollect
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
 * system (RLIMIT_NICE): [apply] therefore tries [NICE_INPUT] first, then [NICE_FALLBACK], reads the value back, and counts what was accepted or refused
 * (counters priority.raised|lowered|refused.ROLE.VALUE, numbers only; "n4" is nice -4). The emulator probe (file vb_test_prioprobe.txt, see [probe]) writes
 * what the system accepts, and the real value of every thread, into files/vb_test_prioprobe.out.
 *
 * Table (nice values; "before" is what the code did before this step):
 *   thread (role)                                        creation site                              before            after (step on)
 *   keyboard main thread (main)                          the process                                0 (usually)       -4 (DISPLAY), else -2, else unchanged
 *   InputLogicHandler, the suggest/decision thread       InputLogicHandler (HandlerThread)          0                 -4, else -2
 *   vb-llm: live model worker + its compute threads      LlmEngine.thread, LlmBackend.setWorkerNice 0 (setup NORMAL)  -4 (LlmEngine.niceOverride; only when the model setup is NORMAL,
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
 * [apply] runs at every field start on the main thread and is cheap when nothing changed; the scan of the model threads (/proc) runs on its own short thread.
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
    const val NICE_FEATURE_BG = 5
    const val NICE_LOG_BG = 10       // Process.THREAD_PRIORITY_BACKGROUND
    private const val NICE_DEFAULT = 0
    private const val RESCAN_MS = 30_000L

    // ---- seams for tests (a plain JVM has no Process) ----
    @JvmField var setNice: (Int, Int) -> Unit = { tid, nice -> android.os.Process.setThreadPriority(tid, nice) }
    @JvmField var getNice: (Int) -> Int = { tid -> android.os.Process.getThreadPriority(tid) }
    @JvmField var myTid: () -> Int = { android.os.Process.myTid() }
    @JvmField var mainTid: () -> Int = { android.os.Process.myPid() }
    /** tests: replaces the check for a real Android (SDK_INT > 0) */
    @JvmField var available: () -> Boolean = { Build.VERSION.SDK_INT > 0 }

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
        scannedLive = null; scannedCmp = null; scannedOn = null; scannedAt = 0L
    }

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
    private val scanning = AtomicBoolean()

    /** the suggest/decision handler thread has started (called once per InputLogicHandler, from its constructor); [tid] is the thread id */
    @JvmStatic fun handlerStarted(tid: Int) {
        handlerTidValue = tid
        try { if (available() && LoadPerf.on(LoadPerf.STEP_PRIORITY)) raise(tid, HANDLER) } catch (_: Throwable) {}
    }

    /** the keyboard is being destroyed: the hint session goes, the counters are written */
    @JvmStatic fun destroyed() { PerfHints.close(); flushCounters() }

    /** Called at every field start (main thread): puts the threads of the table at their values (or back, with the step off), starts the hint session (step 5). */
    @JvmStatic fun apply(context: Context?) {
        try {
            if (available()) {
                val on = LoadPerf.on(LoadPerf.STEP_PRIORITY)
                applyTo(mainTid(), MAIN, on)
                val h = handlerTidValue
                if (h != 0) applyTo(h, HANDLER, on)
                models(on)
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
            setNice(tid, nice)
            tally(if (getNice(tid) == nice) "lowered" else "refused", role, nice)
        } catch (_: Throwable) { tally("refused", role, nice) }
    }

    /** a thread body that first lowers its own priority ([lowerCurrent]) */
    @JvmStatic fun lowered(body: Runnable, role: String, nice: Int): Runnable = Runnable { lowerCurrent(role, nice); body.run() }

    // ---- raising ----
    /** tries [NICE_INPUT], then [NICE_FALLBACK] for [tid]; counts each try; the value it has now, or null when none was accepted */
    private fun raise(tid: Int, role: String): Int? {
        if (!applied.containsKey(tid)) original[tid] = try { getNice(tid) } catch (_: Throwable) { NICE_DEFAULT }
        for (v in intArrayOf(NICE_INPUT, NICE_FALLBACK)) {
            try {
                setNice(tid, v)
                if (getNice(tid) == v) { tally("raised", role, v); applied[tid] = v; return v }
            } catch (_: Throwable) {}
            tally("refused", role, v)
        }
        return null
    }

    private fun applyTo(tid: Int, role: String, on: Boolean) {
        val now = applied[tid]
        if (on) { if (now == null) raise(tid, role) }
        else if (now != null) {
            try { setNice(tid, original[tid] ?: NICE_DEFAULT) } catch (_: Throwable) {}
            applied.remove(tid)
        }
    }

    // ---- the model threads ----
    private fun models(on: Boolean) {
        val live = LlmRuntime.liveEngineIfCreated()
        val cmp = LlmRuntime.comparisonEngineIfCreated()
        live?.niceOverride = if (on) NICE_INPUT else ThreadSetup.NO_NICE
        cmp?.niceOverride = if (on) NICE_FEATURE_BG else ThreadSetup.NO_NICE
        val now = System.currentTimeMillis()
        val changed = live !== scannedLive || cmp !== scannedCmp || on != scannedOn
        if (live == null && cmp == null) { scannedLive = null; scannedCmp = null; scannedOn = on; return }
        if (!changed && now - scannedAt < RESCAN_MS) return
        if (!scanning.compareAndSet(false, true)) return
        scannedLive = live; scannedCmp = cmp; scannedOn = on; scannedAt = now
        val liveName = live?.workerName; val cmpName = cmp?.workerName
        val liveNormal = live?.threadSetup()?.priority == ThreadSetup.PRIORITY_NORMAL
        val cmpNormal = cmp?.threadSetup()?.priority == ThreadSetup.PRIORITY_NORMAL
        val t = Thread({
            try {
                if (liveName != null) {
                    val tids = ThreadCpu.tidsOf(liveName)
                    modelTids = tids
                    if (liveNormal) for (tid in tids) modelNice(tid, MODEL, if (on) NICE_INPUT else NICE_DEFAULT)
                    PerfHints.threadsChanged()
                }
                if (cmpName != null && cmpNormal) for (tid in ThreadCpu.tidsOf(cmpName)) modelNice(tid, COMPARE, if (on) NICE_FEATURE_BG else NICE_DEFAULT)
            } catch (_: Throwable) {} finally { scanning.set(false) }
        }, "vb-prio")
        t.isDaemon = true; t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    private fun modelNice(tid: Int, role: String, want: Int) {
        if (applied[tid] == want) return
        try {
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
