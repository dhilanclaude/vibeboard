// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import android.content.Context
import android.content.SharedPreferences
import dev.vibeboard.collect.DualLog
import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.Quiet
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.LlmPrefs
import dev.vibeboard.llm.LlmRuntime
import dev.vibeboard.llm.ModelProfiles
import dev.vibeboard.llm.ScoreRequest
import dev.vibeboard.llm.ShadowScorer

/**
 * Two models at once (docs/engine-decoder.md, "Two models at once"): the comparison model scores the same candidates after the same text as the live model, in shadow.
 * Nothing the user sees depends on it and it never delays a decision:
 *  - it is asked only after the live model has answered ([CascadeLive.finish]), at the engine's lowest priority ([LlmEngine.scoreLow]) on its own worker;
 *  - it starts only if the live model has nothing queued ([gate]; a few ms of grace for the live model to finish what it has just answered), otherwise the word is counted as skipped;
 *  - any request of the live model aborts it while it runs ([LlmEngine.peer]); the word is then counted as not answered;
 *  - nothing is asked in a private field or in quiet mode, and nothing is kept from them (the same gate as every other store: [Keep]).
 * What it answers is read when the word's event is completed ([dev.vibeboard.collect.DualLook]); here only the request and the counters (`dual.*`, numbers only).
 */
object DualModel {
    @Volatile private var app: Context? = null
    @Volatile private var prefs: SharedPreferences? = null
    /** tests: replace the switch and the two engines */
    @Volatile @JvmField var onForTest: Boolean? = null
    @Volatile @JvmField var comparisonEngineForTest: LlmEngine? = null
    @Volatile @JvmField var liveEngineForTest: LlmEngine? = null

    /** how long a comparison request waits for the live model to finish what it has just answered (ms) before it counts as skipped */
    const val GATE_MS = 25L
    private const val MEMORY_EVERY_MS = 300_000L
    /**
     * The comparison model also skips its turn while the phone looks loaded (2026-11-30): for [LOAD_BACKOFF_MS] after a live decision that was late (the cascade timed out at the commit) or whose model call took
     * longer than [SLOW_LIVE_CALL_MS] wall time, so that it never adds its CPU to a moment in which the live model is already slow. Counted as skipped ("dual.skipped_load"), status 2 in the record.
     */
    const val LOAD_BACKOFF_MS = 3_000L
    const val SLOW_LIVE_CALL_MS = 80L
    @Volatile private var loadedUntilMs = 0L
    private fun nowMs() = System.nanoTime() / 1_000_000L
    /** the live model was late or slow just now (any thread) */
    @JvmStatic fun noteLiveLate() { loadedUntilMs = nowMs() + LOAD_BACKOFF_MS }
    /** the comparison model is held back because of [noteLiveLate] */
    @JvmStatic fun underLoad(): Boolean = nowMs() < loadedUntilMs
    /** tests */
    @JvmStatic fun resetLoadForTest() { loadedUntilMs = 0L; slowLiveCallMs = SLOW_LIVE_CALL_MS; gateMs = GATE_MS }
    /** how long the comparison's start gate waits for the live model to finish; tests that are not about the 25 ms itself widen it, [resetLoadForTest] restores it */
    @Volatile @JvmField var gateMs = GATE_MS
    /** the wall time above which a live call starts the back-off; tests that are not about the back-off raise it (a live call that a loaded machine delayed would otherwise skip their comparison), [resetLoadForTest] restores it */
    @Volatile @JvmField var slowLiveCallMs = SLOW_LIVE_CALL_MS

    @JvmStatic fun init(context: Context, p: SharedPreferences?) {
        app = context.applicationContext; prefs = p
        LlmRuntime.comparisonCallListener = { _, wall, cpu, _, _ -> cmpCall(wall, cpu) }
        LlmRuntime.comparisonListener = LlmEngine.ModelListener { _ -> Timing.record("dual_model_changed", 0f, 1) }
        LlmRuntime.comparisonEvents = LlmEngine.EngineListener { kind, ms -> Timing.record("dual_" + kind, ms, 1) }
    }

    /** the switch is on and both models are installed (two stat calls, cached) */
    @JvmStatic fun on(): Boolean = onForTest ?: try {
        val a = app; val p = prefs
        a != null && p != null && LlmPrefs.compareEnabled(p) && LlmRuntime.comparisonInstalled(a) && LlmRuntime.modelInstalled(a)
    } catch (_: Throwable) { false }

    private var gateSet: LlmEngine? = null

    /** the comparison engine (created on the first call while the switch is on), null when off */
    @JvmStatic fun engine(): LlmEngine? {
        if (!on()) return null
        val e = comparisonEngineForTest ?: app?.let { LlmRuntime.comparisonEngine(it, prefs) } ?: return null
        if (gateSet !== e) synchronized(this) { if (gateSet !== e) { e.startGate = { liveIdleSoon() }; gateSet = e } }
        return e
    }

    private fun liveEngine(): LlmEngine? = liveEngineForTest ?: app?.let { try { LlmRuntime.get(it, prefs).engine } catch (_: Throwable) { null } }

    /** the live model has nothing queued or running, waiting at most [GATE_MS] for it */
    private fun liveIdleSoon(): Boolean {
        val l = liveEngine() ?: return true
        val t0 = System.nanoTime()
        while (!l.idleNow()) {
            if ((System.nanoTime() - t0) / 1_000_000L >= gateMs) return false
            try { Thread.sleep(1) } catch (_: InterruptedException) { return false }
        }
        return true
    }

    /**
     * The live model has answered the request of [t] (its scores are in): asks the comparison model the same question, if it may. Any thread (the live worker). Sets [CascadeLive.Ticket.cmpStatus]
     * (0 stays when nothing is asked or recorded). Never blocks.
     */
    fun afterLive(t: CascadeLive.Ticket, context: String) {
        if (!on() || Quiet.on || !Keep.allowed(t.keepTicket)) return
        val e = engine() ?: return
        t.liveProfile = ModelProfiles.active; t.cmpProfile = LlmRuntime.comparisonProfile
        if (underLoad()) { t.cmpStatus = DualLog.SKIPPED_BUSY; VbCollect.countOnly("dual.skipped_load"); return }
        if (e.state != LlmEngine.State.Ready) { t.cmpStatus = DualLog.SKIPPED_NOT_READY; wake(); return }
        t.cmpStatus = DualLog.NO_ANSWER
        VbCollect.countOnly("dual.asked")
        e.scoreLow(ScoreRequest(context.takeLast(ShadowScorer.MAX_CONTEXT_CHARS), t.strings, 0L)) { o ->
            when (o) {
                is LlmOutcome.Done -> {
                    val r = o.value
                    t.cmpScores = DoubleArray(t.strings.size) { i -> r.score.words.getOrNull(i)?.logProb?.toDouble()?.takeIf { it.isFinite() } ?: Double.NEGATIVE_INFINITY }
                    t.cmpModelMs = r.context.ms + r.score.ms
                    t.cmpStatus = DualLog.COMPARED
                    VbCollect.countOnly("dual.answered")
                    sampleMemory(e)
                }
                is LlmOutcome.NoModel -> { t.cmpStatus = DualLog.SKIPPED_NOT_READY; VbCollect.countOnly("dual.not_ready") }
                is LlmOutcome.Failed -> if (o.reason == "busy") { t.cmpStatus = DualLog.SKIPPED_BUSY; VbCollect.countOnly("dual.busy") } else VbCollect.countOnly("dual.failed")
                else -> VbCollect.countOnly("dual.preempted")   // aborted by live work (or replaced by a newer comparison request): the word has no comparison answer
            }
        }
    }

    @Volatile private var lastWake = 0L
    /** a field started or a request found the comparison model unloaded (idle unload, memory pressure): load it in the background, at most once in 30 s; never when the setting keeps it away */
    @JvmStatic fun wake() {
        if (!on()) return
        val now = (System.nanoTime() / 1_000_000L)
        if (now - lastWake < 30_000L) return
        val e = engine() ?: return
        if (e.state == LlmEngine.State.Unloaded) { lastWake = now; e.preload() }
    }

    @Volatile private var lastMemory = 0L
    /** the process's memory with both models loaded (and, for the comparison, with one), a few times an hour (Timing, MB) */
    private fun sampleMemory(e: LlmEngine) {
        val now = (System.nanoTime() / 1_000_000L)
        if (now - lastMemory < MEMORY_EVERY_MS) return
        lastMemory = now
        try {
            val mi = android.os.Debug.MemoryInfo(); android.os.Debug.getMemoryInfo(mi)
            val both = e.state == LlmEngine.State.Ready && liveEngine()?.state == LlmEngine.State.Ready
            Timing.record(if (both) "dual_pss_both_mb" else "dual_pss_one_mb", mi.totalPss / 1024f, 1)
            Timing.record(if (both) "dual_rss_both_mb" else "dual_rss_one_mb", rssKb() / 1024f, 1)
        } catch (_: Throwable) {}
    }

    private fun rssKb(): Long = try { java.io.File("/proc/self/status").readLines().firstOrNull { it.startsWith("VmRSS:") }?.filter { it.isDigit() }?.toLongOrNull() ?: 0L } catch (_: Throwable) { 0L }

    /** each model's calls while the comparison is on (wall and CPU of the model's threads, microseconds): the cost of the shadow, and of each model per call */
    @JvmStatic fun liveCall(wallNs: Long, cpuNs: Long) { if (on()) { calls("dual.live.", wallNs, cpuNs); if (wallNs / 1_000_000L > slowLiveCallMs) noteLiveLate() } }
    private fun cmpCall(wallNs: Long, cpuNs: Long) { if (Quiet.on || !Keep.allowed()) return; calls("dual.cmp.", wallNs, cpuNs) }
    private fun calls(p: String, wallNs: Long, cpuNs: Long) {
        VbCollect.countOnly(p + "calls"); VbCollect.countOnly(p + "wall_us", wallNs / 1000); VbCollect.countOnly(p + "cpu_us", cpuNs.coerceAtLeast(0L) / 1000)
    }
}
