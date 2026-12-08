// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.startup

import helium314.keyboard.latin.utils.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The application's start-up work, run so that no single piece of it can stop the keyboard from starting.
 *
 * Before, App.onCreate launched its jobs on Dispatchers.Default and waited for them with an unbounded
 * `runBlocking { joinAll() }` on the main thread. A job that threw went to the thread's uncaught-exception handler; when
 * that handler itself threw, the coroutine never reached its final state and the join waited forever (seen in unit tests,
 * where the handler had no previous handler to call). A job that stalled would have blocked the main thread just the same.
 *
 * Here every step runs inside its own try/catch (a failure is logged and recorded, never thrown, so the next steps and the
 * other jobs still run), and the main thread waits for all jobs together at most [WAIT_MS]; a job still running then is
 * recorded as LATE and left to finish in the background.
 */
object StartupJobs {
    private const val TAG = "StartupJobs"

    /** The main thread's wait for the start-up jobs together. They normally take well under a second; Android reports an
     *  app as not responding after 5 s without handling input, and a service start after 10-20 s. */
    const val WAIT_MS = 4000L

    /** A named job: its steps run in order, each isolated (a failed step does not stop the next). */
    class Job(val name: String, val steps: List<Pair<String, Runnable>>) {
        constructor(name: String, step: Runnable) : this(name, listOf(name to step))
    }

    enum class State { DONE, FAILED, LATE }

    class Outcome(val name: String, val state: State, val failedSteps: List<String>) {
        override fun toString() = "$name $state" + if (failedSteps.isEmpty()) "" else " $failedSteps"
    }

    /** The outcomes of the last [runAndWait], for diagnostics and tests. */
    @Volatile @JvmStatic var lastOutcomes: List<Outcome> = emptyList()
        private set

    /** Last resort only: every step already catches its own failure, so nothing should ever reach this handler. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default +
        CoroutineExceptionHandler { _, e -> logError("a start-up coroutine failed", e) })

    /** Runs [block] and reports whether it completed; a failure is logged, never thrown. Callable from Java. */
    @JvmStatic fun isolated(name: String, block: Runnable): Boolean = try {
        block.run(); true
    } catch (t: Throwable) {
        logError("start-up step $name failed", t); false
    }

    /** Starts [jobs] in parallel and waits for them at most [waitMs] on the calling thread. Never throws. */
    @JvmStatic fun runAndWait(jobs: List<Job>, waitMs: Long = WAIT_MS): List<Outcome> {
        val failedSteps = ConcurrentHashMap<String, List<String>>()
        val done = CountDownLatch(jobs.size)
        for (job in jobs) {
            val started = isolated("launch ${job.name}") {
                scope.launch {
                    try { failedSteps[job.name] = job.steps.filterNot { (step, block) -> isolated("${job.name}/$step", block) }.map { it.first } }
                    finally { done.countDown() }
                }
            }
            if (!started) { failedSteps[job.name] = listOf("launch"); done.countDown() }
        }
        try { done.await(waitMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        val outcomes = jobs.map { job ->
            val failed = failedSteps[job.name]
            when {
                failed == null -> Outcome(job.name, State.LATE, emptyList())
                failed.isEmpty() -> Outcome(job.name, State.DONE, emptyList())
                else -> Outcome(job.name, State.FAILED, failed)
            }
        }
        outcomes.filter { it.state != State.DONE }.forEach { logWarning("start-up job $it") }
        lastOutcomes = outcomes
        return outcomes
    }

    /** Starts [job] in the background without waiting; its steps are isolated like those of [runAndWait]. */
    private val backgroundRunning = java.util.concurrent.atomic.AtomicInteger(0)

    /** Waits until no [background] job is running (at most [ms]); true when idle. Tests use it so that the start-up work of an earlier or the current application does not change shared state under them. */
    @JvmStatic fun awaitBackgroundIdle(ms: Long = 10_000L): Boolean {
        val end = System.nanoTime() + ms * 1_000_000L
        while (backgroundRunning.get() > 0 && System.nanoTime() < end) Thread.sleep(20)
        return backgroundRunning.get() == 0
    }

    @JvmStatic fun background(job: Job) {
        backgroundRunning.incrementAndGet()
        val launched = isolated("launch ${job.name}") { scope.launch { try { job.steps.forEach { (step, block) -> isolated("${job.name}/$step", block) } } finally { backgroundRunning.decrementAndGet() } } }
        if (!launched) backgroundRunning.decrementAndGet()
    }

    private fun logError(message: String, t: Throwable) { try { Log.e(TAG, message, t) } catch (_: Throwable) {} }
    private fun logWarning(message: String) { try { Log.w(TAG, message) } catch (_: Throwable) {} }
}
