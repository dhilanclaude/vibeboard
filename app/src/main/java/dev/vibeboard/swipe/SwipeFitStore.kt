// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

/**
 * The storage rule of the personal swipe statistics ([dev.vibeboard.engine.swipe.SwipeSums], docs/vibeboard-collect-schema.md, touch.swipe_fit):
 * the sums of a kept swipe reach the statistics store once [BATCH] kept swipes of one keyboard profile and week have come together in memory (Collector).
 * Until schema 41 a batch was ten swipes (schema 42: one), so that no stored difference isolated one swipe; a partial batch was lost with the process, and someone who
 * swipes a few words a day never filled one (the personal fit never started). Each swipe now has its own row of numbers anyway (touch.swipe_log,
 * [SwipeLog]), so a kept swipe's sums are stored at once.
 */
object SwipeFitStore {
    const val BATCH = 1
}
