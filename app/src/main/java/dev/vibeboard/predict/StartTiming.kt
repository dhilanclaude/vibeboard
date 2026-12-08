// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.Timing

/**
 * How long after the keyboard's process started the first starter words were drawn in an empty field (timing stage `starters_first`, ms since the process started, n = 1 for the
 * shipped list, 2 for the n-gram tables' ranking), once per process. Numbers only. With the test hook on, the same line goes to the log (tag VbTestHook) so that an emulator run can read it.
 */
object StartTiming {
    @Volatile private var done = false

    /** [source]: 1 the shipped list ([ShippedStarters]), 2 the ranking over the n-gram tables */
    @JvmStatic fun shown(source: Int) {
        if (done) return
        done = true
        try {
            val sinceStart = if (android.os.Build.VERSION.SDK_INT >= 24) android.os.SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime() else -1L
            Timing.record("starters_first", sinceStart.toFloat(), source)
            if (dev.vibeboard.engine.TestHook.on) dev.vibeboard.engine.DiagLog.d(dev.vibeboard.engine.TestHook.TAG, "starters first=${sinceStart}ms source=$source")
        } catch (_: Throwable) {}
    }

    /** tests */
    @JvmStatic fun resetForTest() { done = false }
}
