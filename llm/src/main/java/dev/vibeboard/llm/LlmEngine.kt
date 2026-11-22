// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What became of a request. Callbacks run on the engine's worker thread. */
sealed class LlmOutcome<out T> {
    class Done<T>(val value: T) : LlmOutcome<T>()
    /** a newer request replaced this one (or the model was unloaded while it ran) */
    object Superseded : LlmOutcome<Nothing>()
    /** no model has been set */
    object NoModel : LlmOutcome<Nothing>()
    /** the model or runtime is not usable right now; [reason] never contains user text */
    class Failed(val reason: String) : LlmOutcome<Nothing>()
}

class ScoreRequest(val textBeforeCursor: String, val candidates: List<String>, val eventId: Long = 0)
class ScoreResult(val eventId: Long, val context: ContextInfo, val score: ScoreInfo)
class NextWordsResult(val context: ContextInfo, val words: List<WordScore>, val ms: Double)

/**
 * One worker thread owns the model. Requests are asynchronous with latest-wins cancellation: a new prediction
 * request replaces the one waiting and aborts the one running. The model loads lazily, unloads after
 * [Settings.idleUnloadMs] without use and on [onTrimMemory], and reloads on the next request. Everything that can
 * fail is contained: a failed load or a native error becomes [LlmOutcome.Failed], never an exception on the
 * caller's thread, and native code is never called with a model that is not loaded.
 */
class LlmEngine(
    private val backend: LlmBackend,
    private val libDir: String = "",
    private val settings: Settings = Settings(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    data class Settings(
        val contextTokens: Int = 512,
        @Volatile var threads: Int = 4,
        /** one of [LlmStrategy]: how candidates are decoded */
        @Volatile var strategy: Int = LlmStrategy.DEFAULT,
        /** pool, priority, cpu confinement of the compute threads */
        @Volatile var thread: ThreadSetup = ThreadSetup(),
        val idleUnloadMs: Long = 10 * 60_000L,
        /** after a failed load or repeated errors, wait this long before trying again */
        val retryAfterFailureMs: Long = 5 * 60_000L,
        val maxConsecutiveFailures: Int = 3,
    )

    enum class State { NoModel, Unloaded, Ready, Unavailable }

    /** Model life cycle events, called on the worker thread: "llm_load" (ms to load) and "llm_unload_<reason>". */
    fun interface EngineListener { fun onEngineEvent(kind: String, ms: Float) }
    @Volatile var eventListener: EngineListener? = null

    @Volatile var state: State = State.NoModel
        private set
    /** features of the CPU backend in use, "" until the first load */
    @Volatile var features: String = ""
        private set
    @Volatile var lastError: String = ""
        private set

    private interface Job {
        fun run(): Boolean          // false: the model must be considered broken
        fun drop(outcome: String)   // never ran: "superseded" or "stopped"
    }

    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private val controls = ArrayDeque<Runnable>()
    private var pending: Job? = null
    private var running = false
    private var stopped = false

    // worker-thread state
    private var modelPath: String? = null
    private var loaded = false
    private var backendReady = false
    private var blockedUntil = 0L
    private var failures = 0
    private var lastUse = 0L

    private val thread = Thread({ loop() }, "vb-llm").apply {
        isDaemon = true
        priority = Thread.MIN_PRIORITY
        start()
    }

    // ---- public API ----

    /** Use the model file at [path] (null: none). Replaces and unloads the current one. */
    fun setModel(path: String?) = control {
        if (path != modelPath) {
            unloadModel("model_change")
            modelPath = path
            blockedUntil = 0L
            failures = 0
        }
        state = if (path == null) State.NoModel else if (loaded) State.Ready else State.Unloaded
    }

    /** Loads the model now (otherwise it loads on the first request). [done] gets (success, message). */
    fun preload(done: (Boolean, String) -> Unit = { _, _ -> }) = control {
        val ok = ensureLoaded()
        try { done(ok, if (ok) "" else lastError) } catch (_: Throwable) {}
    }

    /** Unloads and loads again, for timing: [done] gets (milliseconds or null, error). Ignores a failure cool-down. */
    fun reload(done: (Double?, String) -> Unit) = control {
        unloadModel(null)
        blockedUntil = 0L
        val t0 = System.nanoTime()
        val ok = ensureLoaded()
        val ms = (System.nanoTime() - t0) / 1e6
        try { done(if (ok) ms else null, if (ok) "" else lastError) } catch (_: Throwable) {}
    }

    fun setThreads(n: Int) = control {
        settings.threads = n.coerceIn(1, 16)
        if (loaded) guarded { backend.setThreads(settings.threads) }
    }

    fun threads(): Int = settings.threads

    fun setStrategy(strategy: Int) = control {
        settings.strategy = strategy
        if (loaded) guarded { backend.setStrategy(strategy) }
    }

    fun strategy(): Int = settings.strategy

    fun setThreadSetup(setup: ThreadSetup) = control {
        settings.thread = setup
        if (loaded) {
            guarded { backend.setWorkerPriority(setup.priority) }
            guarded { backend.configureThreads(setup, settings.threads) }
        }
    }

    fun threadSetup(): ThreadSetup = settings.thread

    fun unloadNow(reason: String = "trim") = control { unloadModel(reason) }

    /** For ComponentCallbacks2.onTrimMemory / onLowMemory: drop the model, it reloads lazily. */
    fun onTrimMemory() = unloadNow("trim")

    fun score(request: ScoreRequest, callback: (LlmOutcome<ScoreResult>) -> Unit) = submit(object : Job {
        override fun run(): Boolean {
            val ctx = backend.setContext(request.textBeforeCursor)
            if (ctx.status == LlmStatus.CANCELLED) { deliver(callback, LlmOutcome.Superseded); return true }
            if (ctx.status != LlmStatus.OK) { deliver(callback, LlmOutcome.Failed("context evaluation failed")); return false }
            val s = backend.scoreWords(request.candidates)
            if (s.status == LlmStatus.CANCELLED) { deliver(callback, LlmOutcome.Superseded); return true }
            if (s.status != LlmStatus.OK || s.words.size != request.candidates.size) {
                deliver(callback, LlmOutcome.Failed("scoring failed")); return false
            }
            deliver(callback, LlmOutcome.Done(ScoreResult(request.eventId, ctx, s)))
            return true
        }
        override fun drop(outcome: String) =
            deliver(callback, dropped(outcome))
    })

    /** The model's own best whole-word continuations of [textBeforeCursor] for the typed [prefix]. */
    fun nextWords(textBeforeCursor: String, prefix: String, k: Int, callback: (LlmOutcome<NextWordsResult>) -> Unit) =
        submit(object : Job {
            override fun run(): Boolean {
                val ctx = backend.setContext(textBeforeCursor)
                if (ctx.status == LlmStatus.CANCELLED) { deliver(callback, LlmOutcome.Superseded); return true }
                if (ctx.status != LlmStatus.OK) { deliver(callback, LlmOutcome.Failed("context evaluation failed")); return false }
                val t0 = System.nanoTime()
                val words = backend.nextWords(k, prefix)
                deliver(callback, LlmOutcome.Done(NextWordsResult(ctx, words, (System.nanoTime() - t0) / 1e6)))
                return true
            }
            override fun drop(outcome: String) =
                deliver(callback, dropped(outcome))
        })

    /**
     * Runs [task] with exclusive access to a loaded backend on the worker thread (benchmarks). Waits behind and
     * cancels the running prediction. [done] gets null if the model could not be loaded or the task threw.
     */
    fun <T> exclusive(task: (LlmBackend) -> T, done: (T?) -> Unit) = control {
        val result = if (ensureLoaded()) guarded { task(backend) } else null
        lastUse = nowMs()
        try { done(result) } catch (_: Throwable) {}
    }

    fun shutdown(waitMs: Long = 5000) {
        lock.withLock {
            stopped = true
            if (running) backend.cancelSafely()
            wake.signalAll()
        }
        thread.join(waitMs)
    }

    // ---- scheduling ----

    private fun control(task: () -> Unit) {
        lock.withLock {
            controls.add(Runnable(task))
            if (running) backend.cancelSafely()
            wake.signalAll()
        }
    }

    private fun submit(job: Job) {
        var replaced: Job? = null
        var refused = false
        lock.withLock {
            if (stopped) refused = true
            else {
                replaced = pending
                pending = job
                if (running) backend.cancelSafely()
                wake.signalAll()
            }
        }
        if (refused) job.drop("stopped")
        replaced?.drop("superseded")
    }

    private fun dropped(why: String): LlmOutcome<Nothing> = when (why) {
        "superseded" -> LlmOutcome.Superseded
        "no model" -> LlmOutcome.NoModel
        else -> LlmOutcome.Failed(why)
    }

    /** A listener that throws must neither kill the worker nor count as a model failure. */
    private fun <T> deliver(callback: (T) -> Unit, value: T) { try { callback(value) } catch (_: Throwable) {} }

    private fun LlmBackend.cancelSafely() { try { cancel() } catch (_: Throwable) {} }

    private fun loop() {
        while (true) {
            var task: Runnable? = null
            var job: Job? = null
            var idleUnload = false
            lock.withLock {
                while (true) {
                    if (stopped) return@withLock
                    task = controls.poll()
                    if (task != null) { running = true; break }
                    if (pending != null) { job = pending; pending = null; running = true; break }
                    if (loaded) {
                        val remaining = lastUse + settings.idleUnloadMs - nowMs()
                        if (remaining <= 0) { idleUnload = true; running = true; break }
                        wake.awaitNanos(remaining.coerceAtMost(60_000L) * 1_000_000L)
                    } else wake.await()
                }
                if (running) guarded { backend.clearCancel() }   // under the lock: a cancel() for this job cannot be lost
            }
            if (stopped) break
            try {
                when {
                    task != null -> task!!.run()
                    job != null -> runJob(job!!)
                    idleUnload -> unloadModel("idle")
                }
            } catch (_: Throwable) {
                // a callback threw: the engine must survive it
            } finally {
                lock.withLock { running = false }
            }
        }
        unloadModel("shutdown")
        loaded = false
        val left = lock.withLock { pending.also { pending = null } }
        left?.drop("stopped")
    }

    // ---- worker-thread helpers ----

    private fun runJob(job: Job) {
        if (modelPath == null) {
            state = State.NoModel
            job.drop("no model")
            return
        }
        if (!ensureLoaded()) {
            job.drop(lastError.ifEmpty { "model unavailable" })
            return
        }
        val ok = try { job.run() } catch (t: Throwable) { lastError = "native error"; false }
        lastUse = nowMs()
        if (ok) failures = 0
        else if (++failures >= settings.maxConsecutiveFailures) {
            // something is wrong with this model or runtime: stop using it for a while
            unloadModel("failure")
            blockedUntil = nowMs() + settings.retryAfterFailureMs
            failures = 0
            state = State.Unavailable
        }
    }

    private fun ensureLoaded(): Boolean {
        if (loaded) return true
        val path = modelPath ?: return false
        if (nowMs() < blockedUntil) return false
        if (!File(path).isFile) return fail("model file missing")
        if (!backendReady) {
            val f = guarded { backend.init(libDir) } ?: ""
            if (f.isEmpty()) return fail("no usable CPU backend on this device")
            features = f
            backendReady = true
        }
        // the threads the model creates inherit the priority of this one
        guarded { backend.setWorkerPriority(settings.thread.priority) }
        val t0 = System.nanoTime()
        val err = guarded { backend.load(path, settings.contextTokens, settings.threads) } ?: "native error"
        if (err.isNotEmpty()) return fail(err.take(200))
        emit("llm_load", (System.nanoTime() - t0) / 1e6f)
        guarded { backend.setStrategy(settings.strategy) }
        if (settings.thread.affinity || settings.thread.singleThreads > 0 || settings.thread.poll != 50 || !settings.thread.pool)
            guarded { backend.configureThreads(settings.thread, settings.threads) }
        loaded = true
        lastUse = nowMs()
        lastError = ""
        state = State.Ready
        return true
    }

    private fun fail(message: String): Boolean {
        lastError = message
        blockedUntil = nowMs() + settings.retryAfterFailureMs
        state = State.Unavailable
        return false
    }

    /** [reason] (idle, trim, shutdown, failure, model_change) is reported as "llm_unload_<reason>"; null: not reported. */
    private fun unloadModel(reason: String?) {
        if (loaded) {
            val t0 = System.nanoTime()
            guarded { backend.unload() }
            if (reason != null) emit("llm_unload_$reason", (System.nanoTime() - t0) / 1e6f)
        }
        loaded = false
        if (state == State.Ready) state = State.Unloaded
    }

    private fun emit(kind: String, ms: Float) {
        try { eventListener?.onEngineEvent(kind, ms) } catch (_: Throwable) {}
    }

    private inline fun <T> guarded(block: () -> T): T? = try { block() } catch (t: Throwable) { lastError = "native error"; null }
}
