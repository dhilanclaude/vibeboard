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

    private class Rig(gaps: Map<String, Long> = emptyMap()) {
        val clock = Clock()
        val timer = ManualTimer(clock)
        val counts = ArrayList<String>()
        val written = ArrayList<Pair<Long, String>>()
        val hub = SaveCoordinator(SavePolicy(gaps = gaps), { clock.now }, timer) { counts += it }
        fun dirty(name: String) = hub.dirty(name) { written += clock.now to name }
        fun minutes(m: Double) = (m * 60_000).toLong()
        fun advance(ms: Long) = timer.advanceTo(clock.now + ms)
        fun writes(name: String) = written.count { it.second == name }
    }

    @Test fun aBurstOfChangesIsOneWriteAfterFiveMinutes() {
        val r = Rig()
        repeat(500) { r.dirty("collector"); r.dirty("learner"); r.advance(500) }   // 500 changes in 250 s
        assertEquals(0, r.written.size)
        r.advance(r.minutes(1.5))
        assertEquals(1, r.writes("collector")); assertEquals(1, r.writes("learner"))
        assertEquals(listOf("save.round.typing"), r.counts)
    }

    @Test fun chatTypingWritesOncePerFiveMinutesNotOncePerMessage() {
        val r = Rig()
        // a message of two words every 90 seconds for an hour: each one is a commit (dirty) and a field end (which writes nothing)
        var t = 0L
        while (t < r.minutes(60.0)) { r.dirty("collector"); r.dirty("personal"); r.dirty("learner"); r.advance(90_000); t += 90_000 }
        r.advance(r.minutes(6.0))
        assertTrue("collector written ${r.writes("collector")} times", r.writes("collector") in 9..12)   // one round per 6 minutes: 5 minutes of waiting, then the next message
        assertEquals(r.writes("collector"), r.writes("personal"))
        assertEquals(r.writes("collector"), r.writes("learner"))
    }

    @Test fun hidingWritesAfterTwoMinutes() {
        val r = Rig()
        r.dirty("collector"); r.advance(r.minutes(1.0))
        r.hub.hidden()
        r.advance(r.minutes(1.9))
        assertEquals(0, r.written.size)
        r.advance(r.minutes(0.2))
        assertEquals(1, r.writes("collector"))
        assertEquals(listOf("save.round.hide"), r.counts)
        assertEquals(0, r.timer.live())                    // nothing waits: no timer is left running
    }

    @Test fun showingAgainCancelsTheHideWrite() {
        val r = Rig()
        r.dirty("collector"); r.advance(r.minutes(1.0))
        r.hub.hidden()
        r.advance(r.minutes(1.0)); r.hub.shown()           // back after one minute: the hide write is gone, the five minutes of typing count
        r.advance(r.minutes(1.5))
        assertEquals(0, r.written.size)
        r.advance(r.minutes(2.6))                           // 5.1 minutes after the change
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
        assertEquals(1, r.writes("caps")); assertEquals(0, r.writes("collector"))
        r.advance(r.minutes(4.0))
        assertEquals(1, r.writes("collector"))
        // a change of the slow store right after a quick one rides along (within the half minute that is taken together)
        r.dirty("caps"); r.advance(1_000); r.dirty("learner"); r.advance(r.minutes(1.0))
        assertEquals(2, r.writes("caps")); assertEquals(0, r.writes("learner"))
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
        r.dirty("collector"); r.advance(r.minutes(5.1)); assertEquals(1, r.writes("collector"))
        r.dirty("collector"); r.advance(r.minutes(4.0)); assertEquals(1, r.writes("collector"))
        r.advance(r.minutes(1.1)); assertEquals(2, r.writes("collector"))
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
