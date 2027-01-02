// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect

/**
 * How long a touch waited before the main thread took it (timing stages, numbers only, recorded only in collected fields): the time from the touch event's own time
 * stamp to the start of PointerTracker.processMotionEvent. A blocked or busy main thread shows here: the next key's feedback is late by this much.
 *   feel_input_delay_down, feel_input_delay_up   ms, one record per finger down / finger up (API 34 and up: nanoseconds from MotionEvent.getEventTimeNanos;
 *                                                 older: milliseconds from getEventTime)
 *   counter feel.down_while_busy                 finger downs whose delay was over 16 ms and that arrived while the previous finger-up handler was still running
 * Also keeps the time stamp of the latest finger-up for [SepStats] (the start of feel_sep_total). Measurement only; one clock read and one histogram add per event, no allocation.
 */
object InputDelay {
    const val DOWN = "feel_input_delay_down"
    const val UP = "feel_input_delay_up"
    const val BUSY = "feel.down_while_busy"
    @JvmField val ALL_STAGES: Set<String> = setOf(DOWN, UP)
    const val BUSY_NS = 16_000_000L

    /** tests: where records and counters go instead of [Timing] and [VbCollect], and whether a field is collected from */
    @JvmField @Volatile var sink: ((String, Float, Int) -> Unit)? = null
    @JvmField @Volatile var countSink: ((String) -> Unit)? = null
    @JvmField @Volatile var collectingTest: Boolean? = null

    private fun collecting(): Boolean = collectingTest ?: try { VbCollect.collecting() } catch (_: Throwable) { false }

    // main thread only (PointerTracker)
    private var upStartNs = 0L
    private var upEndNs = 0L          // 0 while the up handler runs
    private var pendingUpEventNs = 0L // the time stamp of the latest finger-up, until the separator handling takes it

    /** PointerTracker.processMotionEvent starts for [me] ([action] is its masked action); other actions than finger down and up are ignored */
    @JvmStatic fun event(me: MotionEvent, action: Int) {
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN && action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_POINTER_UP) return
        if (!collecting()) return
        val nowNs = System.nanoTime()
        val delayNs = if (Build.VERSION.SDK_INT >= 34) Api34.delayNs(me) else (SystemClock.uptimeMillis() - me.eventTime) * 1_000_000L
        record(action, delayNs, nowNs)
    }

    private object Api34 {
        @androidx.annotation.RequiresApi(34)
        fun delayNs(me: MotionEvent): Long = System.nanoTime() - me.eventTimeNanos // both are CLOCK_MONOTONIC (uptimeNanos is not in API 34)
    }

    /** the record for one event whose delay was [delayNs] and that the main thread took at [nowNs] (System.nanoTime) */
    @JvmStatic fun record(action: Int, delayNs: Long, nowNs: Long) {
        val d = if (delayNs < 0L) 0L else delayNs
        val eventNs = nowNs - d
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            emit(DOWN, d / 1e6f)
            if (d > BUSY_NS && upStartNs != 0L && eventNs >= upStartNs && (upEndNs == 0L || eventNs <= upEndNs)) count(BUSY)
        } else {
            emit(UP, d / 1e6f)
            upStartNs = nowNs; upEndNs = 0L
            pendingUpEventNs = eventNs
        }
    }

    /** processMotionEvent ends for an event of [action]: the finger-up handler is no longer running */
    @JvmStatic fun done(action: Int) = done(action, System.nanoTime())

    /** as [done], with the time it ended (System.nanoTime base) */
    @JvmStatic fun done(action: Int, nowNs: Long) {
        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) && upStartNs != 0L && upEndNs == 0L) upEndNs = nowNs
    }

    /** the time stamp (System.nanoTime base) of the finger-up that led to the separator now being handled, once; 0 when there is none */
    @JvmStatic fun takeUpEventNs(): Long {
        val t = pendingUpEventNs
        pendingUpEventNs = 0L
        return if (upEndNs == 0L) t else 0L // only while the finger-up handler that holds it is still running: a separator from another source has no up time stamp
    }

    private fun emit(stage: String, ms: Float) {
        val s = sink
        if (s != null) s(stage, ms, 1) else Timing.recordHist(stage, ms, 1)
    }

    private fun count(name: String) {
        val s = countSink
        if (s != null) s(name) else try { VbCollect.countOnly(name) } catch (_: Throwable) {}
    }

    /** tests */
    @JvmStatic fun resetForTest() { upStartNs = 0L; upEndNs = 0L; pendingUpEventNs = 0L; sink = null; countSink = null; collectingTest = null }
}
