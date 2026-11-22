// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.Test
import kotlin.test.assertEquals

class IsoWeekTest {
    private fun week(y: Int, m: Int, d: Int) = IsoWeek.of(IsoWeek.daysFromCivil(y, m, d))

    @Test fun knownDates() {
        assertEquals(197001, IsoWeek.of(0))        // Thursday 1970-01-01
        assertEquals(202647, week(2026, 11, 21))
        assertEquals(202053, week(2021, 1, 3))     // Sunday still in 2020 W53
        assertEquals(202101, week(2021, 1, 4))
        assertEquals(202501, week(2024, 12, 30))   // Monday belongs to 2025 W01
        assertEquals(201553, week(2016, 1, 1))
        assertEquals(199952, week(2000, 1, 1)) // Saturday of 1999 W52
        assertEquals(202452, week(2024, 12, 29))
    }

    @Test fun weekChangesOnMondaysOnly() {
        var prev = IsoWeek.of(18000)
        for (day in 18001L..19500L) {
            val w = IsoWeek.of(day)
            val monday = ((day + 3) % 7) == 0L
            if (w != prev) assertEquals(true, monday, "week changed on day $day")
            prev = w
        }
    }

    @Test fun daysFromCivilRoundTrip() {
        assertEquals(0L, IsoWeek.daysFromCivil(1970, 1, 1))
        assertEquals(19723L, IsoWeek.daysFromCivil(2024, 1, 1))
    }
}
