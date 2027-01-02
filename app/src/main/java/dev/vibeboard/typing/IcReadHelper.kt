// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import java.util.concurrent.Callable
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One helper thread for the second of two independent editor reads (load-performance step 2, part b): the keyboard asks a busy app for the text before the cursor
 * and for the text after it, and each question waits for that app's UI thread. Asked one after the other they cost two waits; asked at the same time the app answers
 * both in one pass. [dev.vibeboard.typing.LoadPerf.STEP_READS] off = the old sequential code (see RichInputConnection.getTextAtCursor).
 *
 * The executor is created on first use (one daemon thread named vb-ic-read that lives on, no thread per call) and a call costs one task and one future.
 * [submit] returns null when the helper is not available; the caller then reads on its own thread, as before.
 */
object IcReadHelper {
    private val lock = Any()
    @Volatile private var exec: ThreadPoolExecutor? = null

    /** tests: the helper refuses every task (the fallback path) */
    @JvmField @Volatile var failForTest = false
    /** tests: part b off while step 2 stays on (to compare the reads of the same step 2 with and without overlapping) */
    @JvmField @Volatile var offForTest = false
    private val ran = AtomicInteger()

    /** whether the overlapped read may be used at all (the caller also checks the connection: see RichInputConnection.vbOverlapOk) */
    @JvmStatic fun enabled(): Boolean = !offForTest && LoadPerf.on(LoadPerf.STEP_READS)

    /** the read runs on the helper thread: counted for tests only */
    @JvmStatic fun noteRan() { ran.incrementAndGet() }

    private fun create(): ThreadPoolExecutor {
        val e = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>()) { r ->
            val t = Thread({
                // the thread inherits the priority of the thread that made it; never lower than normal (try: a unit test has no process priorities)
                try { if (android.os.Process.getThreadPriority(0) > 0) android.os.Process.setThreadPriority(0) } catch (_: Throwable) {}
                r.run()
            }, "vb-ic-read")
            t.isDaemon = true
            t
        }
        return e
    }

    /** starts [task] on the helper thread; null when that is not possible (the caller then does the read itself) */
    @JvmStatic fun submit(task: Callable<CharSequence?>): Future<CharSequence?>? {
        if (failForTest) return null
        return try {
            val e = exec ?: synchronized(lock) { exec ?: create().also { exec = it } }
            e.submit(task)
        } catch (_: Throwable) { null }
    }

    /** tests */
    @JvmStatic fun resetForTest() { failForTest = false; offForTest = false; ran.set(0) }
    @JvmStatic fun ranForTest(): Int = ran.get()
}
