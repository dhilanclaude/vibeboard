// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Exit counters by build (ExitLog): which versionCode, reason, signal, day and foreground; nothing twice across restarts; numbers only; never on the share allowlist. */
class ExitLogTest {
    private val DAY = 86_400_000L
    private fun dir(): File = java.nio.file.Files.createTempDirectory("vb-exit").toFile().also { it.deleteOnExit() }
    private fun e(reason: Int, time: Long, status: Int = 0, importance: Int = 400) = ExitLog.Exit(reason, status, importance, time)

    /** one start: the counters made, as (week, key) */
    private fun start(d: File, vc: Int, records: List<ExitLog.Exit>, on: Boolean = true, install: Long = 0L, now: Long = 10 * DAY): List<Pair<Int, String>> {
        val got = ArrayList<Pair<Int, String>>()
        val keys = ExitLog.foldIn(d, on, vc, install, now, { it / DAY }, { records }) { w, k -> got.add(w to k) }
        assertEquals(got.map { it.second }, keys)
        return got
    }
    private fun keys(l: List<Pair<Int, String>>) = l.map { it.second }

    @Test fun reasonsAreFiveNamesAndEveryOtherReasonIsOther() {
        assertEquals("crash_native", ExitLog.reasonName(5))
        assertEquals("crash_java", ExitLog.reasonName(4))
        assertEquals("anr", ExitLog.reasonName(6))
        assertEquals("low_memory", ExitLog.reasonName(3))
        for (r in listOf(0, 1, 2, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 99)) assertEquals("other", ExitLog.reasonName(r), "reason $r")
    }

    @Test fun nativeCrashKeyHasVersionSignalForegroundAndDay() {
        val d = dir()
        val got = start(d, 467, listOf(e(5, 3 * DAY + 5, status = 11, importance = 100)), install = 1L)
        assertEquals(listOf("exit.crash_native.v467.sig11.fg.d3"), keys(got))
    }

    @Test fun otherReasonsHaveNoSignalAndOnlyTheBadOnesHaveADay() {
        val d = dir()
        val r = listOf(e(4, 2 * DAY, importance = 230), e(6, 2 * DAY + 1, importance = 200), e(3, 2 * DAY + 2, status = 9), e(10, 2 * DAY + 3, status = 0, importance = 125), e(2, 2 * DAY + 4, status = 9))
        assertEquals(listOf("exit.crash_java.v5.bg.d2", "exit.anr.v5.fg.d2", "exit.low_memory.v5.bg", "exit.other.v5.fg", "exit.other.v5.bg"), keys(start(d, 5, r, install = 1L)))
    }

    @Test fun signalOutOfRangeIsZeroAndAllKeysHaveTheClosedShape() {
        val d = dir()
        val r = listOf(e(5, DAY, status = 0), e(5, DAY + 1, status = 70), e(5, DAY + 2, status = 6), e(5, DAY + 3, status = -4))
        val k = keys(start(d, 12, r, install = 1L))
        assertEquals(listOf("exit.crash_native.v12.sig0.bg.d1", "exit.crash_native.v12.sig0.bg.d1", "exit.crash_native.v12.sig6.bg.d1", "exit.crash_native.v12.sig0.bg.d1"), k)
        for (x in k) assertTrue(ExitLog.isKey(x), x)
        assertFalse(ExitLog.isKey("exit.crash_native.v12.sig6.bg.d1.extra"))
        assertFalse(ExitLog.isKey("exit.stack.v12.bg"))
        assertFalse(ExitLog.isKey("exit.anr.v12"))
        assertFalse(ExitLog.isKey("health.anr"))
    }

    @Test fun theCounterIsKeptInTheWeekOfTheExit() {
        val d = dir()
        val day = 20804L
        val got = start(d, 467, listOf(e(5, day * DAY + 1, status = 11)), install = 1L)
        assertEquals(IsoWeek.of(day), got.single().first)
    }

    @Test fun nothingIsRecordedTwiceAcrossRestarts() {
        val d = dir()
        val r = listOf(e(5, 4 * DAY, status = 11), e(6, 5 * DAY))
        assertEquals(2, start(d, 467, r, install = 1L).size)
        for (i in 1..5) assertEquals(emptyList(), keys(start(d, 467, r)), "restart $i sees the same records: nothing new")
        val r2 = r + e(3, 6 * DAY)
        assertEquals(listOf("exit.low_memory.v467.bg"), keys(start(d, 467, r2)), "a new record is counted once")
        assertEquals(emptyList(), keys(start(d, 467, r2)))
        assertEquals(emptyList(), keys(start(d, 467, r2.reversed())), "the order the system lists them in does not matter")
    }

    @Test fun anExitIsAttributedToTheCodeThatRanItAcrossAnUpdate() {
        val d = dir()
        assertEquals(listOf("exit.anr.v463.bg.d2"), keys(start(d, 463, listOf(e(6, 2 * DAY)), install = DAY)))
        // the update to 467 at 5 days: the old code's last process ends at 4.9 days (killed by the update: other), the new code's processes after that
        val r = listOf(e(6, 2 * DAY), e(1, 4 * DAY + DAY * 9 / 10), e(5, 6 * DAY, status = 11, importance = 100), e(4, 7 * DAY))
        val k = keys(start(d, 467, r, install = 5 * DAY))
        assertEquals(listOf("exit.other.v463.bg", "exit.crash_native.v467.sig11.fg.d6", "exit.crash_java.v467.bg.d7"), k)
    }

    @Test fun recordsOlderThanTheFirstKnownCodeBelongToCodeZero() {
        val d = dir()
        val k = keys(start(d, 467, listOf(e(5, 2 * DAY, status = 11), e(5, 8 * DAY, status = 11)), install = 5 * DAY))
        assertEquals(listOf("exit.crash_native.v0.sig11.bg.d2", "exit.crash_native.v467.sig11.bg.d8"), k)
    }

    @Test fun switchedOffCountsNothingButTheMarkMovesOn() {
        val d = dir()
        val r = listOf(e(5, 3 * DAY, status = 11))
        assertEquals(emptyList(), keys(start(d, 467, r, on = false, install = 1L)))
        assertEquals(emptyList(), keys(start(d, 467, r)), "switching on later does not count the past")
        assertEquals(1, start(d, 467, r + e(5, 9 * DAY, status = 6)).size)
    }

    @Test fun atMostTheNewestSixteenRecordsAreRead() {
        val d = dir()
        val r = (1..40).map { e(6, it * DAY) }
        assertEquals(16, start(d, 467, r, install = 1L).size)
        assertEquals(emptyList(), keys(start(d, 467, r)))
    }

    @Test fun noRecordsAndNoFolderAreFine() {
        val d = dir()
        assertEquals(emptyList(), keys(start(d, 467, emptyList())))
        assertEquals(emptyList(), ExitLog.foldIn(null, true, 467, 0L, 1L, { it / DAY }, { listOf(e(5, 1L)) }) { _, _ -> })
    }

    @Test fun theFileHoldsOnlyNumbersAndAtMostSixteenCodes() {
        val d = dir()
        for (vc in 400..430) start(d, vc, listOf(e(5, vc * 1000L, status = 11)), install = vc * 1000L)
        val lines = File(d, ExitLog.FILE).readLines()
        assertTrue(lines.size <= 17, lines.size.toString())
        for (l in lines) assertTrue(Regex("\\d+(,\\d+)?").matches(l), l)
        assertEquals(430, lines.last().substringBefore(',').toInt())
    }

    @Test fun aDamagedFileIsReadAsEmptyAndNeverThrows() {
        val d = dir()
        File(d, ExitLog.FILE).writeText("garbage\n1,x\n,\n\u0000\n")
        assertEquals(1, start(d, 467, listOf(e(5, 3 * DAY, status = 11)), install = 1L).size)
    }

    @Test fun exitCountersAreNotOnTheShareAllowlist() {
        for (k in listOf("exit.crash_native.v467.sig11.fg.d20804", "exit.other.v467.bg", "exit.anr.v467.bg.d3")) assertFalse(ShareAllowlist.counterAllowed(k), k)
        assertTrue(ShareAllowlist.counterAllowed("health.crash_native"))
    }
}
