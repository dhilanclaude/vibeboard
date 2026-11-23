// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.typing.VbSpaceSwipe.Decision.GO
import dev.vibeboard.typing.VbSpaceSwipe.Decision.STOCK
import dev.vibeboard.typing.VbSpaceSwipe.Decision.WAIT
import kotlin.test.Test
import kotlin.test.assertEquals

class VbSpaceSwipeTest {
    private val key = 108 // letter key width in px (1080 px wide screen)
    private fun decide(dx: Int, dy: Int = 0, immediate: Boolean = true, swiping: Boolean = false) = VbSpaceSwipe.decide(immediate, swiping, dx, dy, key)

    @Test fun `on by default`() {
        assertEquals(true, VbTypingSettings.DEFAULT_SPACE_SWIPE_IMMEDIATE)
    }

    @Test fun `a tap or a short slide stays a tap`() {
        for (dx in listOf(0, 3, -5, 20, 40, -60, 108, -108)) assertEquals(WAIT, decide(dx), "dx $dx")
        assertEquals(WAIT, decide(60, 30))
    }

    @Test fun `more than a key width horizontally starts the swipe, either direction, with no timing input`() {
        for (dx in listOf(109, -109, 150, -400)) assertEquals(GO, decide(dx), "dx $dx")
        assertEquals(GO, decide(120, 100)) // mostly horizontal
    }

    @Test fun `once swiping it goes on`() {
        assertEquals(GO, decide(0, swiping = true))
        assertEquals(GO, decide(5, 60, swiping = true))
    }

    @Test fun `vertical movement keeps the stock rule`() {
        assertEquals(STOCK, decide(10, 80))
        assertEquals(STOCK, decide(-10, -300))
        assertEquals(STOCK, decide(0, 30))
    }

    @Test fun `switch off - always stock`() {
        for ((dx, dy) in listOf(0 to 0, 200 to 0, -300 to 10, 0 to 100)) assertEquals(STOCK, decide(dx, dy, immediate = false), "dx $dx")
        assertEquals(STOCK, decide(500, 0, immediate = false, swiping = true))
    }

    @Test fun `threshold follows the key width and is at least one pixel`() {
        assertEquals(WAIT, VbSpaceSwipe.decide(true, false, 80, 0, 80))
        assertEquals(GO, VbSpaceSwipe.decide(true, false, 81, 0, 80))
        assertEquals(1, VbSpaceSwipe.thresholdFor(0))
    }
}
