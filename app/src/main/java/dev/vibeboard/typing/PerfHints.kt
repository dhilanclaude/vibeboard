// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.Context
import android.os.Build
import java.util.concurrent.atomic.AtomicLong

/**
 * Android performance hints (ADPF, LoadPerf step 5, switch [LoadPerf.STEP_HINTS], on by default): a hint session for the threads a key waits for (the main
 * thread, the suggest/decision handler thread, the live model's worker and compute threads) tells the system how long the keyboard's work on a key takes,
 * so that it can raise the CPU frequency or move the threads to a faster core before the phone is busy with something else (a video, snow and GIFs in a chat).
 * API 31 and up (PerformanceHintManager); on older Android, or when the system gives no session (as the emulator), nothing happens and adpf.unavailable counts it.
 *
 * Target work duration 12 ms per touch-up event; the duration reported is the main-thread time of the whole touch-up handling (the value that timing
 * touch_main_up measures: it contains the wait for the model and everything the commit does), one report per key. [reportUp] costs a volatile read when there is no
 * session and one oneway call into the system when there is; reports are counted in memory and written with the counters at a field start or when the keyboard hides.
 *
 * The session is closed when the keyboard hides or is destroyed ([close]) and made again at the next field start; it is made again when the set of threads changes
 * ([threadsChanged]: the model threads are found by a scan that runs on its own thread).
 * Counters (numbers only): adpf.session_created, adpf.unavailable (no manager or no session), adpf.reports, adpf.errors.
 */
object PerfHints {
    const val TARGET_NS = 12_000_000L

    /** the calls into the system, so that a unit test can stand in for them; the real one is in [Api31] */
    interface Sessions {
        /** a session for [tids] with the target work duration [targetNs]; null when the system gives none */
        fun create(context: Context, tids: IntArray, targetNs: Long): Any?
        fun report(session: Any, ns: Long)
        fun close(session: Any)
    }

    @JvmField @Volatile var sessions: Sessions = Api31
    /** tests: replaces the check for API 31 */
    @JvmField @Volatile var sdkOk: () -> Boolean = { Build.VERSION.SDK_INT >= 31 }

    @Volatile private var session: Any? = null
    @Volatile private var sessionTids = IntArray(0)
    @Volatile private var appContext: Context? = null
    @Volatile private var unavailableCounted = false
    private val reports = AtomicLong()
    private val errors = AtomicLong()
    private val lock = Any()

    /** the thread ids the session should cover now: the main thread, the handler thread, the live model's threads */
    private fun wantedTids(): IntArray {
        val out = ArrayList<Int>(8)
        out.add(ThreadPrio.mainTid())
        val h = ThreadPrio.handlerTid()
        if (h != 0) out.add(h)
        for (t in ThreadPrio.modelTids) if (t != 0 && !out.contains(t)) out.add(t)
        return out.toIntArray()
    }

    /** a field starts (main thread): with the step on makes the session when there is none; with it off closes it */
    @JvmStatic fun apply(context: Context?) {
        if (context != null) appContext = context.applicationContext
        if (!LoadPerf.on(LoadPerf.STEP_HINTS)) { close(); return }
        if (!sdkOk()) { if (!unavailableCounted) { unavailableCounted = true; ThreadPrio.count("adpf.unavailable") }; return }
        if (session == null && !unavailableCounted) create() // a system that gave no session once does not get asked again in this process
        flush()
    }

    /** the set of model threads changed (called from the scan thread): makes the session again when the set differs */
    @JvmStatic fun threadsChanged() {
        if (session == null || !LoadPerf.on(LoadPerf.STEP_HINTS)) return
        val want = wantedTids()
        if (want.sorted() == sessionTids.sorted()) return
        synchronized(lock) { closeLocked() }
        create()
    }

    private fun create() {
        val ctx = appContext ?: return
        synchronized(lock) {
            if (session != null) return
            val tids = wantedTids()
            try {
                val s = sessions.create(ctx, tids, TARGET_NS)
                if (s == null) { if (!unavailableCounted) ThreadPrio.count("adpf.unavailable"); unavailableCounted = true; return }
                session = s; sessionTids = tids
                ThreadPrio.count("adpf.session_created")
            } catch (_: Throwable) { errors.incrementAndGet() }
        }
    }

    /** the main-thread time of a touch-up event, in ns: the work duration of this key */
    @JvmStatic fun reportUp(ns: Long) {
        val s = session ?: return
        try { sessions.report(s, ns); reports.incrementAndGet() } catch (_: Throwable) { errors.incrementAndGet() }
    }

    /** the keyboard hides or is destroyed */
    @JvmStatic fun close() {
        synchronized(lock) { closeLocked() }
        flush()
    }

    private fun closeLocked() {
        val s = session ?: return
        session = null
        try { sessions.close(s) } catch (_: Throwable) { errors.incrementAndGet() }
    }

    private fun flush() {
        val r = reports.getAndSet(0); if (r > 0) ThreadPrio.count("adpf.reports", r)
        val e = errors.getAndSet(0); if (e > 0) ThreadPrio.count("adpf.errors", e)
        ThreadPrio.flushCounters()
    }

    @JvmStatic fun hasSession(): Boolean = session != null

    /** tests */
    @JvmStatic fun resetForTest() {
        synchronized(lock) { session = null; sessionTids = IntArray(0) }
        appContext = null; unavailableCounted = false; reports.set(0); errors.set(0); sessions = Api31; sdkOk = { Build.VERSION.SDK_INT >= 31 }
    }

    /** the real thing; only touched on API 31 and up (the class is not loaded on older Android) */
    private object Api31 : Sessions {
        override fun create(context: Context, tids: IntArray, targetNs: Long): Any? {
            if (Build.VERSION.SDK_INT < 31) return null
            return Impl.create(context, tids, targetNs)
        }
        override fun report(session: Any, ns: Long) { if (Build.VERSION.SDK_INT >= 31) Impl.report(session, ns) }
        override fun close(session: Any) { if (Build.VERSION.SDK_INT >= 31) Impl.close(session) }
    }

    @androidx.annotation.RequiresApi(31)
    private object Impl {
        fun create(context: Context, tids: IntArray, targetNs: Long): Any? {
            val m = context.getSystemService(android.os.PerformanceHintManager::class.java) ?: return null
            return m.createHintSession(tids, targetNs)
        }
        fun report(session: Any, ns: Long) { (session as android.os.PerformanceHintManager.Session).reportActualWorkDuration(ns) }
        fun close(session: Any) { (session as android.os.PerformanceHintManager.Session).close() }
    }
}
