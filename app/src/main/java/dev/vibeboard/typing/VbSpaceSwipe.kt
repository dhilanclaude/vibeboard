// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.math.abs

/**
 * When a touch that went down on the space bar becomes a swipe (see PointerTracker.onKeySwipe).
 *
 * HeliBoard ignores a space swipe for two thirds of the long-press time after the touch went down when a letter was typed just before
 * (its "fast typing" guard), so a quick slide right after typing does nothing and the release types a space. With vb_space_swipe_immediate
 * (the default) there is no waiting: a mostly horizontal swipe starts as soon as the finger is more than [thresholdFor] away from the
 * down point, and until then the touch stays a tap (release types one space, no cursor move). The distance is one letter-key width:
 * a space tap of a fast two-thumb typist drifts sideways by a fraction of a key (the touch slop is about a fifth of a key), so a sloppy
 * tap never reaches it, while a deliberate slide reaches it within the first tens of milliseconds. After the start the step distance is
 * the stock one, so the cursor ends where it would have with the stock behaviour.
 */
object VbSpaceSwipe {
    enum class Decision {
        /** immediate mode: a horizontal move that has not travelled far enough: still a tap, do nothing */
        WAIT,
        /** immediate mode: the swipe may run now, whatever the timing */
        GO,
        /** stock behaviour (switch off, or a vertical movement): the timed guard of HeliBoard applies */
        STOCK,
    }

    /** one letter-key width, never less than 1 px */
    fun thresholdFor(keyWidth: Int) = maxOf(1, keyWidth)

    fun decide(immediate: Boolean, alreadySwiping: Boolean, dx: Int, dy: Int, keyWidth: Int): Decision = when {
        !immediate -> Decision.STOCK
        alreadySwiping -> Decision.GO
        abs(dy) > abs(dx) -> Decision.STOCK // vertical swipe: unchanged
        abs(dx) > thresholdFor(keyWidth) -> Decision.GO
        else -> Decision.WAIT
    }
}
