// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.Context
import dev.vibeboard.llm.ThreadSetup
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Thread priorities (LoadPerf step 4) and performance hints (step 5) with a stand-in for the system. */
class ThreadPrioTest {
    private val nice = HashMap<Int, Int>()
    private var refuseBelow = -20   // the lowest nice value the stand-in accepts
    private val sets = ArrayList<Pair<Int, Int>>()
    private var tid = 7

    private val oldSet = ThreadPrio.setNice; private val oldGet = ThreadPrio.getNice; private val oldAvail = ThreadPrio.available
    private val oldMy = ThreadPrio.myTid; private val oldMain = ThreadPrio.mainTid

    @BeforeTest fun setUp() {
        LoadPerf.setOffForTest()
        nice.clear(); sets.clear(); refuseBelow = -20
        ThreadPrio.setNice = { t, v -> sets.add(t to v); if (v < refuseBelow) throw SecurityException("no") else nice[t] = v }
        ThreadPrio.getNice = { t -> nice[t] ?: 0 }
        ThreadPrio.available = { true }
        ThreadPrio.myTid = { tid }
        ThreadPrio.mainTid = { 100 }
        ThreadPrio.resetForTest()
        PerfHints.resetForTest()
    }
    @AfterTest fun tearDown() {
        LoadPerf.setOffForTest()
        ThreadPrio.setNice = oldSet; ThreadPrio.getNice = oldGet; ThreadPrio.available = oldAvail; ThreadPrio.myTid = oldMy; ThreadPrio.mainTid = oldMain
        PerfHints.resetForTest()
    }

    @Test fun aMainThreadThatIsAlreadyBoostedIsNeverTouchedAndItsNiceIsCounted() {
        nice[100] = -10
        ThreadPrio.apply(null)
        ThreadPrio.apply(null)
        assertEquals(-10, nice[100])
        assertTrue(sets.none { it.first == 100 }, "no call on the main thread")
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.seen.main.n10"]) // counted once
        nice[100] = 0 // normal nice: left alone as well
        ThreadPrio.apply(null)
        assertTrue(sets.none { it.first == 100 })
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.seen.main.0"])
    }

    @Test fun aMainThreadWorseThanNormalIsRaisedOnceAndRestoredWithTheStepOff() {
        nice[100] = 5
        ThreadPrio.apply(null)
        assertEquals(-4, nice[100])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.raised.main.n4"])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.seen.main.5"])
        val n = sets.size
        ThreadPrio.apply(null) // nothing changes at the next field
        assertEquals(n, sets.size)
        LoadPerf.setOffForTest(LoadPerf.STEP_PRIORITY)
        ThreadPrio.apply(null)
        assertEquals(5, nice[100])
    }

    @Test fun aRefusedMainValueFallsBackAndBothAreCounted() {
        refuseBelow = -2
        nice[100] = 10
        ThreadPrio.apply(null)
        assertEquals(-2, nice[100])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.refused.main.n4"])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.raised.main.n2"])
    }

    @Test fun whenNothingIsAcceptedTheThreadKeepsItsValue() {
        refuseBelow = 5
        nice[100] = 10
        ThreadPrio.apply(null)
        assertEquals(10, nice[100])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.refused.main.n4"])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.refused.main.n2"])
        assertFalse(ThreadPrio.pendingForTest().keys.any { it.startsWith("priority.raised") })
    }

    @Test fun theHandlerThreadTakesTheBestAcceptedValueBelowTheMainThread() {
        nice[100] = -10
        ThreadPrio.handlerStarted(55)
        assertEquals(-8, nice[55])
        assertEquals(55, ThreadPrio.handlerTid())
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.raised.handler.n8"])
        assertTrue(sets.none { it.first == 100 })
        LoadPerf.setOffForTest(LoadPerf.STEP_PRIORITY)
        ThreadPrio.apply(null) // the step goes off at the next field: the handler goes back
        assertEquals(0, nice[55])
        ThreadPrio.handlerStarted(56)
        assertEquals(null, nice[56]) // step off: untouched
    }

    @Test fun theHandlerLadderFallsThroughWhatTheSystemRefuses() {
        nice[100] = -10
        refuseBelow = -4
        ThreadPrio.handlerStarted(55)
        assertEquals(-4, nice[55])
        val c = ThreadPrio.pendingForTest()
        assertEquals(1L, c["priority.refused.handler.n8"]); assertEquals(1L, c["priority.refused.handler.n6"]); assertEquals(1L, c["priority.raised.handler.n4"])
        nice.clear(); nice[100] = -10; ThreadPrio.resetForTest(); refuseBelow = 0
        ThreadPrio.handlerStarted(56)
        assertEquals(0, nice[56] ?: 0) // nothing accepted: stays where it was
    }

    @Test fun aLoweringNeverRaisesAThreadThatIsAlreadyLow() {
        tid = 9
        nice[9] = 19
        ThreadPrio.lowered({ }, ThreadPrio.LOG_BG, ThreadPrio.NICE_LOG_BG).run()
        assertEquals(19, nice[9])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.kept.log_bg.10"])
    }

    @Test fun theHandlerIsAlwaysStrictlyWorseThanTheMainThread() {
        nice[100] = -4
        ThreadPrio.handlerStarted(55)
        assertEquals(-2, nice[55]) // -8, -6, -4 are not worse than -4
        nice[100] = 0 // a main thread without a boost: nothing is better than it and still worse: the handler stays
        ThreadPrio.resetForTest()
        ThreadPrio.handlerStarted(56)
        assertEquals(null, nice[56])
        assertTrue(sets.none { it.first == 56 })
    }

    @Test fun aHandlerThatTheMainThreadHasOvertakenIsPutOneAboveIt() {
        nice[100] = -10
        ThreadPrio.handlerStarted(55)
        assertEquals(-8, nice[55])
        nice[100] = -4 // the system changed the main thread's boost
        ThreadPrio.apply(null)
        assertEquals(-3, nice[55])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.lowered.handler.n3"])
        nice[100] = -20
        ThreadPrio.apply(null)
        assertEquals(-3, nice[55]) // never raised again behind the main thread's back
    }

    @Test fun aThreadThatIsAlreadyBetterIsKept() {
        nice[100] = -10
        nice[55] = -9
        ThreadPrio.handlerStarted(55)
        assertEquals(-9, nice[55])
        assertTrue(sets.isEmpty())
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.kept.handler.n9"])
    }

    @Test fun theModelValueIsBelowTheMainThreadAndRemembersWhatWasAccepted() {
        assertEquals(-4, ThreadPrio.modelWant(-10))
        assertEquals(-2, ThreadPrio.modelWant(-4))
        assertEquals(ThreadSetup.NO_NICE, ThreadPrio.modelWant(-2))
        assertEquals(ThreadSetup.NO_NICE, ThreadPrio.modelWant(0))
    }

    @Test fun aLoweredWorkerTakesItsValueOnlyWithTheStepOn() {
        tid = 9
        ThreadPrio.lowered({ }, ThreadPrio.LOG_BG, ThreadPrio.NICE_LOG_BG).run()
        assertEquals(10, nice[9])
        assertEquals(1L, ThreadPrio.pendingForTest()["priority.lowered.log_bg.10"])
        LoadPerf.setOffForTest(LoadPerf.STEP_PRIORITY)
        tid = 10
        ThreadPrio.lowered({ }, ThreadPrio.LOG_BG, ThreadPrio.NICE_LOG_BG).run()
        assertEquals(null, nice[10])
    }

    @Test fun theProbeListsWhatTheSystemDid() {
        refuseBelow = -8
        val text = ThreadPrio.probe()
        assertTrue(text.contains("set -4 read=-4"), text)
        assertTrue(text.contains("set -10 refused SecurityException"), text)
    }

    // ---- performance hints ----
    private class Fake : PerfHints.Sessions {
        var made = ArrayList<IntArray>(); var reported = ArrayList<Long>(); var closed = 0; var give = true; var failReport = false
        override fun create(context: Context, tids: IntArray, targetNs: Long): Any? { made.add(tids); assertEquals(12_000_000L, targetNs); return if (give) Any() else null }
        override fun report(session: Any, ns: Long) { if (failReport) throw IllegalStateException("x"); reported.add(ns) }
        override fun close(session: Any) { closed++ }
    }

    private fun ctx(): Context = org.mockito.Mockito.mock(Context::class.java).also { org.mockito.Mockito.`when`(it.applicationContext).thenReturn(it) }

    @Test fun aSessionIsMadeReportsAndCloses() {
        val f = Fake(); PerfHints.sessions = f; PerfHints.sdkOk = { true }
        ThreadPrio.handlerStarted(55)
        PerfHints.apply(ctx())
        assertTrue(PerfHints.hasSession())
        assertEquals(listOf(100, 55), f.made.single().toList())
        PerfHints.reportUp(9_000_000L); PerfHints.reportUp(15_000_000L)
        assertEquals(listOf(9_000_000L, 15_000_000L), f.reported)
        PerfHints.apply(ctx()) // the next field: the same session
        assertEquals(1, f.made.size)
        PerfHints.close()
        assertFalse(PerfHints.hasSession()); assertEquals(1, f.closed)
        PerfHints.reportUp(1L) // no session: nothing
        assertEquals(2, f.reported.size)
        val c = ThreadPrio.pendingForTest()
        assertEquals(1L, c["adpf.session_created"]); assertEquals(2L, c["adpf.reports"])
    }

    @Test fun noSessionFromTheSystemCountsUnavailableOnce() {
        val f = Fake().also { it.give = false }; PerfHints.sessions = f; PerfHints.sdkOk = { true }
        PerfHints.apply(ctx()); PerfHints.apply(ctx())
        assertFalse(PerfHints.hasSession())
        assertEquals(1, f.made.size)
        assertEquals(1L, ThreadPrio.pendingForTest()["adpf.unavailable"])
        PerfHints.reportUp(5L)
        assertTrue(f.reported.isEmpty())
    }

    @Test fun anOldAndroidCountsUnavailableAndTheSwitchOffClosesTheSession() {
        val f = Fake(); PerfHints.sessions = f
        PerfHints.sdkOk = { false }
        PerfHints.apply(ctx())
        assertEquals(1L, ThreadPrio.pendingForTest()["adpf.unavailable"]); assertTrue(f.made.isEmpty())
        PerfHints.sdkOk = { true }; PerfHints.resetForTest(); PerfHints.sessions = f; PerfHints.sdkOk = { true }
        PerfHints.apply(ctx())
        assertTrue(PerfHints.hasSession())
        LoadPerf.setOffForTest(LoadPerf.STEP_HINTS)
        PerfHints.apply(ctx())
        assertFalse(PerfHints.hasSession()); assertEquals(1, f.closed)
    }

    @Test fun aFailingSystemIsCountedAndNeverThrows() {
        val f = Fake().also { it.failReport = true }; PerfHints.sessions = f; PerfHints.sdkOk = { true }
        PerfHints.apply(ctx())
        PerfHints.reportUp(3L)
        PerfHints.close()
        assertEquals(1L, ThreadPrio.pendingForTest()["adpf.errors"])
    }

    @Test fun aChangedSetOfThreadsMakesANewSession() {
        val f = Fake(); PerfHints.sessions = f; PerfHints.sdkOk = { true }
        PerfHints.apply(ctx())
        ThreadPrio.modelTids = intArrayOf(31, 32)
        try {
            PerfHints.threadsChanged()
            assertEquals(2, f.made.size); assertEquals(1, f.closed)
            assertEquals(setOf(100, 31, 32), f.made.last().toSet())
            PerfHints.threadsChanged() // same set again: nothing
            assertEquals(2, f.made.size)
        } finally { ThreadPrio.modelTids = IntArray(0) }
    }
}
