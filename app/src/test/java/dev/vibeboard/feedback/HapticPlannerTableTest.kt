// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.feedback

import helium314.keyboard.event.HapticEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The haptics decision function's table as text (pure function, nothing is played): its shape, the rules the table must obey, and a checksum that changes only when someone changes the table on purpose. */
class HapticPlannerTableTest {
    private val lines = HapticPlanner.tableLines()

    @Test fun theTableHasOneRowPerDeviceClassProfileAndPhaseAndOnePerEvent() {
        assertEquals(HapticPlanner.TABLE_CAPS.size * HapticPlanner.profiles.size * 2 + HapticEvent.values().size, lines.size)
        assertEquals(lines.size, lines.toSet().size, "no row twice")
    }

    @Test fun strengthZeroPlaysNothingEverywhereAndTheClassicDeviceAlwaysFallsBack() {
        for (l in lines.filter { !it.startsWith("event ") }) {
            val cols = l.split(" ")
            assertEquals("none", cols.first { it.startsWith("0=") }.substringAfter('='), l)
            if (cols[0] == "s24_classic") for (c in cols.drop(3)) if (!c.startsWith("0=")) assertEquals("classic", c.substringAfter('='), l)
        }
    }

    @Test fun theReleaseOfAKeyIsOneQuietPulseAndThePressIsTheProfilesOwn() {
        for (p in HapticPlanner.profiles) {
            val up = lines.single { it.startsWith("s34_prims ${p.id} up ") }
            val down = lines.single { it.startsWith("s34_prims ${p.id} down ") }
            assertTrue(up.split(" ").drop(3).filter { !it.startsWith("0=") }.all { it.substringAfter('=').count { c -> c == '+' } == 0 }, "release is a single pulse: $up")
            assertTrue(down != up)
        }
        val press = HapticPlanner.profiles.map { p -> lines.single { it.startsWith("s34_prims ${p.id} down ") }.substringAfter(" down ") }
        assertEquals(press.size, press.toSet().size, "every profile has its own press")
    }

    @Test fun eventsOnlyTheKeyPressTheLongPressAndTheGestureMovePlayAndNothingForRepeatOrNone() {
        for (e in HapticEvent.values()) {
            val l = lines.single { it.startsWith("event ${e.name} ") }
            val played = e == HapticEvent.KEY_PRESS || e == HapticEvent.KEY_LONG_PRESS || e == HapticEvent.GESTURE_MOVE
            assertEquals(!played, l.endsWith(" none"), l)
        }
    }

    @Test fun theChecksumOfTheTableChangesOnlyOnPurpose() {
        // Update this constant, and EXPECT_SHA in scripts/acceptance/steps/48-haptics-table.sh, only when the table is meant to change.
        assertEquals("f16ee7ce90dd71fb", HapticPlanner.tableSha())
    }
}
