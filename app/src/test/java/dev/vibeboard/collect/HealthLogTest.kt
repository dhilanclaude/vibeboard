// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One test per health counter (HealthLog: numbers only), plus the rules around them: the allowlist, the switch, the first run. */
class HealthLogTest {
    private fun dir(): File = java.nio.file.Files.createTempDirectory("vb-health").toFile().also { it.deleteOnExit() }
    private fun fold(d: File, on: Boolean = true, records: List<Pair<Int, Long>> = emptyList(), now: Long = 1_000L): Map<String, Long> {
        val counted = LinkedHashMap<String, Long>()
        val got = HealthLog.foldIn(d, on, { HealthLog.exitCounts(it, now) { records } }) { n, by -> counted[n] = (counted[n] ?: 0L) + by }
        assertEquals(got, counted, "what fold returns is what it handed to the counter")
        return counted
    }

    @Test fun everyCounterNameIsOnTheShareAllowlistAndNothingElseIs() {
        for (n in HealthLog.NAMES) assertTrue(ShareAllowlist.counterAllowed("health.$n"), n)
        assertFalse(ShareAllowlist.counterAllowed("health.stack"))
        assertFalse(ShareAllowlist.counterAllowed("health.crash_java.x"))
        assertEquals(10, HealthLog.NAMES.size)
    }

    @Test fun coldStartIsCountedOncePerFold() {
        val d = dir()
        assertEquals(mapOf("cold_start" to 1L), fold(d))
        assertEquals(mapOf("cold_start" to 1L), fold(d))
    }

    @Test fun crashJavaIsLeftByTheHandlerAndCountedAtTheNextStartOnly() {
        val d = dir()
        HealthLog.noteCrashIn(d, IllegalStateException("SECRET-TEXT"))
        assertFalse(File(d, HealthLog.PENDING).readText().contains("SECRET"), "the file holds a name, never the message")
        assertEquals(mapOf("crash_java" to 1L, "cold_start" to 1L), fold(d))
        assertEquals(mapOf("cold_start" to 1L), fold(d), "counted once: the file is gone")
    }

    @Test fun oomIsAnUncaughtOutOfMemoryErrorAlsoNestedAndAlsoACrash() {
        val d = dir()
        HealthLog.noteCrashIn(d, RuntimeException("wrapped", OutOfMemoryError()))
        assertEquals(mapOf("crash_java" to 1L, "oom" to 1L, "cold_start" to 1L), fold(d))
    }

    @Test fun crashNativeAnrAndLowMemoryComeFromTheSystemsExitRecordNewerThanTheMark() {
        val d = dir()
        assertEquals(mapOf("cold_start" to 1L), fold(d, records = listOf(5 to 10L, 6 to 11L)), "first run: the history from before is not counted")
        val r = listOf(5 to 2_000L, 6 to 2_100L, 6 to 2_200L, 3 to 2_300L, 4 to 2_400L, 2 to 2_500L, 1 to 2_600L, 6 to 500L)   // crash (4), signaled (2), self (1) and an old one: not counted
        assertEquals(mapOf("crash_native" to 1L, "anr" to 2L, "oom" to 1L, "cold_start" to 1L), fold(d, records = r))
        assertEquals(mapOf("cold_start" to 1L), fold(d, records = r), "the mark moved on: the same records are not counted again")
    }

    @Test fun loadCountersAreKeptInTheFileWhenTheCollectorIsNotUpAndCountedAtTheNextStart() {
        val d = dir()
        File(d, HealthLog.PENDING).writeText("load_unfinished\nload_backoff\nload_no_memory\nload_refused\nload_refused\nNOT-A-NAME\n")
        assertEquals(mapOf("load_unfinished" to 1L, "load_backoff" to 1L, "load_no_memory" to 1L, "load_refused" to 2L, "cold_start" to 1L), fold(d))
    }

    @Test fun nothingIsCountedAndNothingWaitsWhenCollectionIsOff() {
        val d = dir()
        HealthLog.noteCrashIn(d, IllegalStateException())
        assertEquals(emptyMap(), fold(d, on = false))
        assertFalse(File(d, HealthLog.PENDING).exists())
        assertEquals(mapOf("cold_start" to 1L), fold(d), "switching on later does not bring the past back")
    }
}
