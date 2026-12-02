// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * When the keyboard's stores are written (docs/engine-decoder.md, "One writer for the stores", branch p2-repairs). Every store of learned or counted data
 * (the statistics, the learner's weights, the personal language store, the learned capitals and corrections) is an encrypted file that is rewritten whole,
 * about 0.1 s of CPU and an fsync each time. Before, each store had a timer of its own (20 to 120 s after the first change) and the statistics were
 * written again whenever the keyboard hid or a field ended: for chat typing (a message every few minutes, a field restarted at every message) that was
 * one round of writes per message, 0.6 per typed word on a phone.
 *
 * Now one policy ([SavePolicy]) decides for all of them: a store that changed is written when it has been waiting [SavePolicy.typingGapMs] (2 minutes), when it has changed [SavePolicy.maxChanges] (50) times, or
 * [SavePolicy.hideWaitMs] (20 seconds) after the keyboard was hidden and not shown again, whichever comes first, and all stores that changed go in the
 * same round. A field ending or a message being sent writes nothing. The final write ([SaveCoordinator.flushAll]) is for the moments the process can be
 * stopped: the system asks to trim memory in the background ([helium314.keyboard.latin.LatinIME.onTrimMemory]), the service is destroyed, the phone is
 * shutting down. What cannot be announced (the system killing the process outright, the package being replaced) loses at most what changed in the last
 * two minutes or 50 changes (about 50 words), whichever is less, while typing (half a minute for the capitals and corrections the user taught). When a round fires every store that changed is
 * taken, not only those due (one round, not one per store clock). After a hide the early write (20 seconds) is only for a store whose oldest change was at least 60 seconds old at the hide or that has
 * 10 or more changes waiting; a short message is written with the next ones, inside the same two minutes.
 *
 * The coordinator only keeps time and posts: the write itself runs on the thread of the store ([SaveHub.dirty] takes the store's poster, which hands the
 * job to that thread), never on the main thread. The files are written atomically by [SecureStore] (a temporary file, fsync, rename).
 */
class SavePolicy(val typingGapMs: Long = TYPING_GAP_MS, val hideWaitMs: Long = HIDE_WAIT_MS, private val gaps: Map<String, Long> = emptyMap(),
                 val maxChanges: Int = MAX_CHANGES, val hideMinAgeMs: Long = HIDE_MIN_AGE_MS, val hideMinChanges: Int = HIDE_MIN_CHANGES) {
    private val dirtySince = LinkedHashMap<String, Long>()
    /** how many times a store has changed since it was last taken, and the time the [maxChanges]th change came (it is due then) */
    private val changes = HashMap<String, Int>()
    private val fullAt = HashMap<String, Long>()
    private var hiddenAt = -1L

    /** [name] changed at [now] (ms on the coordinator's clock); the oldest unsaved change counts, and so does the number of changes */
    @Synchronized fun dirty(name: String, now: Long) {
        if (!dirtySince.containsKey(name)) dirtySince[name] = now
        val n = (changes[name] ?: 0) + 1
        changes[name] = n
        if (n >= maxChanges && !fullAt.containsKey(name)) fullAt[name] = now
    }
    @Synchronized fun shown() { hiddenAt = -1L }
    @Synchronized fun hidden(now: Long) { hiddenAt = now }
    @Synchronized fun anyDirty(): Boolean = dirtySince.isNotEmpty()
    @Synchronized fun isHidden(): Boolean = hiddenAt >= 0

    private fun dueOf(name: String, since: Long): Long {
        var due = since + (gaps[name] ?: typingGapMs)
        fullAt[name]?.let { due = minOf(due, it) }
        if (hiddenAt < 0) return due
        // after a hide only changes that are old enough (hideMinAgeMs) or numerous enough (hideMinChanges) are written early: a short chat message rides with the next one
        val eligible = (changes[name] ?: 0) >= hideMinChanges || hiddenAt - since >= hideMinAgeMs
        return if (eligible) minOf(due, hiddenAt + hideWaitMs) else due
    }

    /** when the next round is due (the coordinator's clock), or -1 when nothing waits */
    @Synchronized fun dueAt(): Long = dirtySince.entries.minOfOrNull { dueOf(it.key, it.value) } ?: -1L

    /**
     * The stores to write at [now], and forgets that they changed: when the first store is due, EVERY store that changed goes in the same round (writing a
     * store before its own time never breaks the bound; stores on separate clocks used to cost a round each). Empty before the first is due.
     */
    @Synchronized fun take(now: Long): List<String> {
        val d = dueAt()
        if (d < 0 || now < d) return emptyList()
        return takeAll()
    }

    private fun forget(name: String) { dirtySince.remove(name); changes.remove(name); fullAt.remove(name) }

    /** every store that changed, now (the final write) */
    @Synchronized fun takeAll(): List<String> { val l = ArrayList(dirtySince.keys); dirtySince.clear(); changes.clear(); fullAt.clear(); return l }

    companion object {
        /** the longest a change waits while typing; a kill loses at most this much (or [MAX_CHANGES] changes, whichever is less) */
        const val TYPING_GAP_MS = 120_000L
        /** after the keyboard is hidden and not shown again */
        const val HIDE_WAIT_MS = 20_000L
        /** after a hide, a store is written early only if its oldest change is this old at the hide ... */
        const val HIDE_MIN_AGE_MS = 60_000L
        /** ... or if it has this many changes waiting; otherwise the hide leaves it to the typing bound */
        const val HIDE_MIN_CHANGES = 10
        /** a store that changed this many times (about one change per typed word) is due at once, however recently it was written */
        const val MAX_CHANGES = 50
        /** stores of what the user taught (capitals, corrections) change rarely and are small: written soon, not with the typing's five minutes */
        val PRODUCTION_GAPS = mapOf("caps" to 30_000L, "corrections" to 30_000L)
    }
}

/** A timer that runs one job after a delay and can be canceled (the real one is a single daemon thread; tests use a manual one). */
interface SaveTimer {
    fun after(delayMs: Long, job: Runnable): Cancellable
    interface Cancellable { fun cancel() }
}

class SaveCoordinator(private val policy: SavePolicy, private val clock: () -> Long, private val timer: SaveTimer, private val count: (String) -> Unit) {
    private val posters = HashMap<String, () -> Unit>()
    private var pending: SaveTimer.Cancellable? = null
    private var pendingDue = -1L

    /** [name] changed: written with the next round. [poster] asks the store's own thread to write it (it must return at once). Any thread. */
    fun dirty(name: String, poster: () -> Unit) {
        synchronized(this) {
            posters[name] = poster
            policy.dirty(name, clock())
            val due = policy.dueAt()
            if (pending == null || (due >= 0 && due < pendingDue)) rearm()   // a store with a shorter wait may need an earlier round
        }
    }

    /** tests only ([SaveHub.resetForTest]): forgets every pending change and poster and cancels the timer, so that a round that a previous test left waiting cannot fire in the next one */
    fun discard() = synchronized(this) { pending?.cancel(); pending = null; pendingDue = -1L; policy.takeAll(); posters.clear() }

    /** the keyboard is on screen (a field started) */
    fun shown() = synchronized(this) { policy.shown(); rearm() }

    /** the keyboard was hidden: what changed is written [SavePolicy.hideWaitMs] later unless it is shown again by then */
    fun hidden() = synchronized(this) { policy.hidden(clock()); rearm() }

    /** the process may be stopped (trim memory, destroy, shutdown): every store that changed is written now */
    fun flushAll(reason: String) {
        val jobs = synchronized(this) {
            pending?.cancel(); pending = null
            val names = policy.takeAll()
            names.mapNotNull { posters[it] }
        }
        if (jobs.isEmpty()) return
        if (reason != "export") count("save.round.$reason")   // an export is not counted: it must not change what it exports
        for (j in jobs) try { j() } catch (_: Throwable) {}
    }

    private fun rearm() {
        pending?.cancel(); pending = null
        val due = policy.dueAt()
        if (due < 0) return
        pendingDue = due
        pending = timer.after(maxOf(0L, due - clock()), Runnable { fire() })
    }

    private fun fire() {
        val (jobs, why) = synchronized(this) {
            pending = null
            val names = policy.take(clock())
            if (names.isEmpty()) { rearm(); return }
            val why = if (policy.isHidden()) "hide" else "typing"
            rearm()   // stores that were not due yet keep their timer
            names.mapNotNull { posters[it] } to why
        }
        count("save.round.$why")
        for (j in jobs) try { j() } catch (_: Throwable) {}
    }
}

/** The production hub: one daemon thread that only keeps time. */
object SaveHub {
    /**
     * The unit tests' JVM (the Gradle test task sets the property) runs the hub by hand: the timer never fires, rounds happen only at [flushAll] and [flushForTest].
     * Otherwise a round that a test left waiting (20 seconds after a keyboard hide, 30 seconds for the capitals and corrections) fires in whatever test happens
     * to be running 20 seconds later, writes the stores of the moment and changes the files that test is comparing (VbPrivateFieldsTest): wall-clock
     * dependence between tests. The product never sets the property.
     */
    private val manual = System.getProperty("vb.savehub.manual") == "true"
    private val timer = object : SaveTimer {
        private val ex by lazy { ScheduledThreadPoolExecutor(1) { r -> Thread(r, "vb-save-hub").also { it.isDaemon = true; it.priority = Thread.MIN_PRIORITY } }.also { it.removeOnCancelPolicy = true } }
        override fun after(delayMs: Long, job: Runnable): SaveTimer.Cancellable {
            if (manual) return object : SaveTimer.Cancellable { override fun cancel() {} }
            val f: ScheduledFuture<*> = ex.schedule(job, delayMs, TimeUnit.MILLISECONDS)
            return object : SaveTimer.Cancellable { override fun cancel() { f.cancel(false) } }
        }
    }
    @Volatile private var counter: (String) -> Unit = { n -> try { VbCollect.countOnly(n) } catch (_: Throwable) {} }
    private val coordinator by lazy { SaveCoordinator(SavePolicy(gaps = SavePolicy.PRODUCTION_GAPS), { System.nanoTime() / 1_000_000L }, timer) { counter(it) } }

    /** tests: forgets what is waiting to be written (from earlier tests) and every poster */
    @JvmStatic fun resetForTest() = coordinator.discard()

    /**
     * tests: writes every store that changed NOW and returns when the writes are done, on every store's own thread (the posters only hand the write over,
     * so a test that reads a store file or fingerprints the files must wait for them). Not counted, like an export.
     */
    @JvmStatic fun flushForTest() {
        coordinator.flushAll("export")
        VbCollect.drainForTest()
        dev.vibeboard.typing.CorrStore.drainForTest()
        dev.vibeboard.typing.CapsStore.drainForTest()
        VbLearner.drainForTest()
        dev.vibeboard.personal.VbPersonal.drainForTest()
    }

    /** a store changed ([name]: collector, learner, personal, caps, corrections); [poster] hands its write to its own thread */
    @JvmStatic fun dirty(name: String, poster: () -> Unit) = coordinator.dirty(name, poster)
    @JvmStatic fun shown() = coordinator.shown()
    @JvmStatic fun hidden() = coordinator.hidden()
    /** the process may be stopped: [reason] trim, low_memory, destroy or shutdown */
    @JvmStatic fun flushAll(reason: String) = coordinator.flushAll(reason)
}
