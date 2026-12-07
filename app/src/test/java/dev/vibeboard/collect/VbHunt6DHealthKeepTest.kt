// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Health counters (HealthLog) need only the collection switch: "they are counted from the process, the system's exit record and the model's load marker, never from what was typed,
 * so private fields cannot enter". They were refused by the Keep gate inside [StatsStore.count] like a counter made from typing, so a crash, an ANR or a load-guard trip that was
 * announced while a private field was open (a start into a password field, the model loading for it) was dropped, and the file the start had just consumed was gone.
 */
class VbHunt6DHealthKeepTest {
    @AfterTest fun reset() { Keep.resetForTest() }

    private fun collector(stats: StatsStore) = Collector(stats, TuningLog { 20779L }, CollectConfig(), { 0L }, { 20779L })

    @Test fun aHealthCounterIsCountedWhileAPrivateFieldIsOpen() {
        val stats = StatsStore(java.util.Random(1))
        val c = collector(stats)
        Keep.setPrivate(true)
        c.countHealth("crash_native")
        c.countHealth("load_backoff", 2)
        Keep.setPrivate(false)
        assertEquals(1L, stats.counterTotal("health.crash_native"))
        assertEquals(2L, stats.counterTotal("health.load_backoff"))
    }

    @Test fun aCounterMadeFromTypingIsStillRefusedInAPrivateField() {
        val stats = StatsStore(java.util.Random(1))
        Keep.setPrivate(true)
        stats.count(202647, "chars_typed")
        stats.count(202647, "health_like_but_not")   // only the closed list of names counted through countHealth is exempt: its prefix is health.
        Keep.setPrivate(false)
        assertEquals(0L, stats.counterTotal("chars_typed"))
        assertEquals(0L, stats.counterTotal("health_like_but_not"))
    }
}
