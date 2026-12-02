// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one writer's timing ([SavePolicy], [SaveCoordinator]) on a manual clock and a manual timer. */
class SaveHubTest {
    private class ManualTimer(val clock: Clock) : SaveTimer {
        class Task(val at: Long, val job: Runnable) : SaveTimer.Cancellable { var cancelled = false; override fun cancel() { cancelled = true } }
        val tasks = ArrayList<Task>()
        override fun after(delayMs: Long, job: Runnable): SaveTimer.Cancellable = Task(clock.now + delayMs, job).also { tasks += it }
        /** moves the clock to [t], running every task that falls due on the way, in order */
        fun advanceTo(t: Long) {
            while (true) {
                val next = tasks.filter { !it.cancelled && it.at <= t }.minByOrNull { it.at } ?: break
                tasks.remove(next)
                clock.now = maxOf(clock.now, next.at)
                next.job.run()
            }
            clock.now = t
        }
        fun live() = tasks.count { !it.cancelled }
    }
    private class Clock { var now = 1_000_000L }

    private class Rig(gaps: Map<String, Long> = emptyMap(), val maxChanges: Int = SavePolicy.MAX_CHANGES) {
        val clock = Clock()
        val timer = ManualTimer(clock)
        val counts = ArrayList<String>()
        val written = ArrayList<Pair<Long, String>>()
        val hub = SaveCoordinator(SavePolicy(gaps = gaps, maxChanges = maxChanges), { clock.now }, timer) { counts += it }
        /** changes not yet written, per store, and the time of the oldest of them (what a kill now would lose) */
        val unsaved = HashMap<String, Int>()
        val oldest = HashMap<String, Long>()
        fun dirty(name: String) {
            unsaved[name] = (unsaved[name] ?: 0) + 1; oldest.putIfAbsent(name, clock.now)
            hub.dirty(name) { written += clock.now to name; unsaved[name] = 0; oldest.remove(name) }
        }
        fun ageOf(name: String): Long = oldest[name]?.let { clock.now - it } ?: 0L
        fun minutes(m: Double) = (m * 60_000).toLong()
        fun advance(ms: Long) = timer.advanceTo(clock.now + ms)
        fun writes(name: String) = written.count { it.second == name }
    }

    @Test fun aBurstOfChangesIsWrittenEveryFiftyChanges() {
        val r = Rig()
        repeat(500) { r.dirty("collector"); r.dirty("learner"); r.advance(500) }   // 500 changes in 250 s (two per second)
        assertTrue("collector written ${r.writes("collector")} times", r.writes("collector") in 9..10)
        assertEquals(r.writes("collector"), r.writes("learner"))
        assertTrue(r.unsaved["collector"]!! <= SavePolicy.MAX_CHANGES)
    }

    @Test fun slowTypingIsWrittenAfterTwoMinutes() {
        val r = Rig()
        repeat(20) { r.dirty("collector"); r.advance(5_000) }                        // a change every 5 s: 20 changes in 100 s
        assertEquals(0, r.written.size)
        r.advance(r.minutes(0.4))
        assertEquals(1, r.writes("collector"))
        assertEquals(listOf("save.round.typing"), r.counts)
    }

    @Test fun chatTypingWritesOncePerThreeMinutesNotOncePerMessage() {
        val r = Rig()
        // a message of two words every 90 seconds for an hour: each one is a commit (dirty) and a field end (which writes nothing)
        var t = 0L
        while (t < r.minutes(60.0)) { r.dirty("collector"); r.dirty("personal"); r.dirty("learner"); r.advance(90_000); t += 90_000 }
        r.advance(r.minutes(3.0))
        assertTrue("collector written ${r.writes("collector")} times", r.writes("collector") in 18..22)   // two minutes of waiting, then the next message
        assertEquals(r.writes("collector"), r.writes("personal"))
        assertEquals(r.writes("collector"), r.writes("learner"))
    }

    /**
     * The bound a kill is held to (docs/engine-decoder.md, "Saves that survive a kill"): whatever the typing rhythm, hides and returns, a kill at any moment loses at most
     * 50 changes (about 50 words) and at most two minutes of what changed while typing, and at most 20 seconds after the keyboard was hidden and not shown again.
     */
    @Test fun aKillAtAnyMomentLosesAtMostTwoMinutesOrFiftyChanges() {
        for (seed in 1L..40L) {
            val rnd = java.util.Random(seed)
            val r = Rig(SavePolicy.PRODUCTION_GAPS)
            var hiddenSince = -1L
            val hideOld = HashMap<String, Long>()   // stores whose oldest change was 60 s old at the hide: the timestamp of that change
            var worstMs = 0L; var worstN = 0
            repeat(3000) {
                // a word every 0.3 to 12 s; sometimes a pause of minutes; sometimes the keyboard is hidden, sometimes shown again
                val step = if (rnd.nextInt(40) == 0) 60_000L + rnd.nextInt(300_000) else 300L + rnd.nextInt(12_000)
                var left = step
                while (left > 0) {   // advance in slices so that the check sees every moment a kill could come
                    val d = minOf(left, 1_000L); r.advance(d); left -= d
                    for (n in listOf("collector", "learner", "personal", "history.en", "caps")) {
                        val age = r.ageOf(n); val un = r.unsaved[n] ?: 0
                        val gap = SavePolicy.PRODUCTION_GAPS[n] ?: SavePolicy.TYPING_GAP_MS
                        assertTrue("seed $seed $n unsaved for $age ms (gap $gap)", age <= gap + 1_000)
                        // after a hide the early write is for changes at least 60 s old or 10 or more waiting; younger ones keep the typing bound checked above
                        if (hiddenSince >= 0 && un > 0 && (un >= SavePolicy.HIDE_MIN_CHANGES || (hideOld[n] != null && hideOld[n] == r.oldest[n]))) assertTrue("seed $seed $n unsaved ${r.clock.now - hiddenSince} ms after the hide", r.clock.now - hiddenSince <= SavePolicy.HIDE_WAIT_MS + 1_000)
                        assertTrue("seed $seed $n has $un unsaved changes", un <= SavePolicy.MAX_CHANGES)
                        worstMs = maxOf(worstMs, age); worstN = maxOf(worstN, un)
                    }
                }
                when (rnd.nextInt(12)) {
                    0 -> { r.hub.hidden(); hiddenSince = r.clock.now
                        hideOld.clear(); for ((n, t0) in r.oldest) if (r.clock.now - t0 >= SavePolicy.HIDE_MIN_AGE_MS) hideOld[n] = t0 }
                    1 -> { r.hub.shown(); hiddenSince = -1L }
                    else -> { if (hiddenSince >= 0 && rnd.nextInt(3) == 0) { r.hub.shown(); hiddenSince = -1L }
                        r.dirty("collector"); r.dirty("learner"); if (rnd.nextInt(3) == 0) r.dirty("personal"); if (rnd.nextInt(2) == 0) r.dirty("history.en"); if (rnd.nextInt(40) == 0) r.dirty("caps") }
                }
            }
            assertTrue("seed $seed: the oldest unsaved change was $worstMs ms old", worstMs <= SavePolicy.TYPING_GAP_MS + 1_000)
            assertTrue("seed $seed: $worstN unsaved changes", worstN <= SavePolicy.MAX_CHANGES)
        }
    }

    @Test fun hidingWritesAfterTwentySeconds() {
        val r = Rig()
        r.dirty("collector"); r.advance(r.minutes(1.0))
        r.hub.hidden()
        r.advance(19_000)
        assertEquals(0, r.written.size)
        r.advance(2_000)
        assertEquals(1, r.writes("collector"))
        assertEquals(listOf("save.round.hide"), r.counts)
        assertEquals(0, r.timer.live())                    // nothing waits: no timer is left running
    }

    @Test fun showingAgainCancelsTheHideWrite() {
        val r = Rig()
        r.dirty("collector"); r.advance(r.minutes(1.0))
        r.hub.hidden()
        r.advance(10_000); r.hub.shown()                    // back after ten seconds: the hide write is gone, the two minutes of typing count
        r.advance(r.minutes(0.5))
        assertEquals(0, r.written.size)
        r.advance(r.minutes(0.6))                           // 2.1 minutes after the change
        assertEquals(listOf("save.round.typing"), r.counts)
        assertEquals(1, r.writes("collector"))
    }
    @Test fun theFinalWriteIsImmediateAndOnlyOnce() {
        val r = Rig()
        r.dirty("collector"); r.dirty("caps"); r.advance(10_000)
        r.hub.flushAll("trim")
        assertEquals(2, r.written.size)
        assertEquals(0, r.timer.live())
        r.hub.flushAll("destroy")                           // nothing changed since
        assertEquals(2, r.written.size)
        assertEquals(listOf("save.round.trim"), r.counts)
    }

    @Test fun nothingChangedMeansNoTimer() {
        val r = Rig()
        r.hub.hidden(); r.hub.shown(); r.hub.flushAll("trim")
        assertEquals(0, r.timer.live()); assertEquals(0, r.written.size)
    }

    @Test fun storesThatAreTaughtAreWrittenSoonAndTheOthersKeepTheirWait() {
        val r = Rig(mapOf("caps" to 30_000L))
        r.dirty("collector"); r.advance(5_000); r.dirty("caps")
        r.advance(r.minutes(1.0))
        assertEquals(1, r.writes("caps")); assertEquals(1, r.writes("collector"))   // the collector rides along with the quick store's round
        r.advance(r.minutes(4.0))
        assertEquals(1, r.writes("collector"))                                     // and has nothing more to write
        // when the quick store is due, every store that changed goes in the same round (one round, not one per store clock)
        r.dirty("caps"); r.advance(1_000); r.dirty("learner"); r.advance(r.minutes(1.0))
        assertEquals(2, r.writes("caps")); assertEquals(1, r.writes("learner"))
    }

    @Test fun oneRoundTakesEveryDirtyStoreEvenWhenTheirOwnClocksDiffer() {
        val r = Rig()
        r.dirty("collector"); r.advance(40_000); r.dirty("learner"); r.advance(50_000); r.dirty("personal")   // first changes at 0, 40 and 90 s
        r.advance(31_000)                                                                                   // 121 s: the collector's two minutes are up
        assertEquals(listOf("save.round.typing"), r.counts)
        assertEquals(setOf("collector", "learner", "personal"), r.written.map { it.second }.toSet())
        assertEquals(0, r.timer.live())
    }

    @Test fun afterAHideOnlyOldOrNumerousChangesAreWrittenEarly() {
        // a short message: young change, hide, quiet for a minute: nothing is written; the typing bound writes it
        var r = Rig()
        r.dirty("collector"); r.advance(5_000); r.hub.hidden(); r.advance(r.minutes(1.0))
        assertEquals(0, r.written.size)
        r.advance(r.minutes(1.0))
        assertEquals(1, r.writes("collector"))   // the typing bound (the round is still labeled by the keyboard being hidden)
        assertTrue(r.clock.now - 1_000_000L > 120_000L)
        // a change 65 s old at the hide: written 20 s later
        r = Rig()
        r.dirty("collector"); r.advance(65_000); r.hub.hidden(); r.advance(19_000)
        assertEquals(0, r.written.size)
        r.advance(2_000)
        assertEquals(listOf("save.round.hide"), r.counts)
        // 10 changes waiting: the hide wait of 20 s applies however young they are
        r = Rig()
        repeat(10) { r.dirty("collector"); r.advance(500) }
        r.hub.hidden(); r.advance(19_000)
        assertEquals(0, r.written.size)
        r.advance(2_000)
        assertEquals(listOf("save.round.hide"), r.counts)
        // 9 young changes: not enough
        r = Rig()
        repeat(9) { r.dirty("collector"); r.advance(500) }
        r.hub.hidden(); r.advance(r.minutes(1.0))
        assertEquals(0, r.written.size)
    }

    /**
     * A replay of chat typing (a message of 4 to 12 words at 1.2 to 2.5 s a word, the keyboard hides, a pause of 3 to 30 s (four times in five) or 40 to 150 s, it shows again),
     * every word changing the collector and the learner, half of them the personal store and the typing-history dictionary, one word in 100 teaching a capital or a correction.
     * Counts the save rounds per 100 words and prints the figure; before the coalescing change (all stores in one round, the hide rule) the same replay gave more than 12.
     */
    @Test fun chatTypingCostsFewRoundsPer100Words() {
        var rounds = 0; var words = 0
        for (seed in 1L..20L) {
            val rnd = java.util.Random(seed)
            val r = Rig(SavePolicy.PRODUCTION_GAPS)
            repeat(400) {
                r.hub.shown()
                repeat(4 + rnd.nextInt(9)) {
                    r.advance(1_200L + rnd.nextInt(1_300))
                    r.dirty("collector"); r.dirty("learner")
                    if (rnd.nextBoolean()) r.dirty("personal")
                    if (rnd.nextBoolean()) r.dirty("history.en")
                    if (rnd.nextInt(100) == 0) r.dirty(if (rnd.nextBoolean()) "caps" else "corrections")
                    words++
                }
                r.hub.hidden()
                r.advance(if (rnd.nextInt(5) == 0) 40_000L + rnd.nextInt(110_000) else 3_000L + rnd.nextInt(27_000))
            }
            rounds += r.counts.size
        }
        val per100 = rounds * 100.0 / words
        println("SAVE ROUNDS PER 100 WORDS (chat replay, $words words): %.2f".format(per100))
        assertTrue("save rounds per 100 words: $per100", per100 <= 6.0)
    }

    @Test fun aWriteThatFailsToPostDoesNotStopTheOthers() {
        val r = Rig()
        r.hub.dirty("collector") { throw IllegalStateException("x") }
        r.dirty("personal")
        r.advance(r.minutes(6.0))
        assertEquals(1, r.writes("personal"))
    }

    @Test fun aStoreChangedAgainAfterItsWriteWaitsAgainFromThen() {
        val r = Rig()
        r.dirty("collector"); r.advance(r.minutes(2.1)); assertEquals(1, r.writes("collector"))
        r.dirty("collector"); r.advance(r.minutes(1.9)); assertEquals(1, r.writes("collector"))
        r.advance(r.minutes(0.3)); assertEquals(2, r.writes("collector"))
    }

    /** accept step 18 on builds 107 to 109: words typed a few seconds before an export (and a restart) were not on disk; the export now flushes, without a count */
    @Test fun anExportWritesWhatChangedAtOnceAndLeavesNoCount() {
        val r = Rig()
        r.dirty("personal"); r.dirty("collector"); r.advance(10_000)
        assertEquals(0, r.written.size)                     // the delay: nothing on disk yet
        r.hub.flushAll("export")
        assertEquals(setOf("personal", "collector"), r.written.map { it.second }.toSet())
        assertEquals(emptyList<String>(), r.counts)         // an export must not change what it exports
    }

    @Test fun theProductionHubFlushesWhatWasMarkedChanged() {
        var written = 0
        SaveHub.dirty("test_store") { written++ }
        SaveHub.flushAll("export")
        assertEquals(1, written)
        SaveHub.flushAll("export")
        assertEquals(1, written)
    }
}
