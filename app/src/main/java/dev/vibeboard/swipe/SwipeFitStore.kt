// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

/**
 * The storage rule of the personal swipe statistics ([dev.vibeboard.engine.swipe.SwipeSums], docs/vibeboard-collect-schema.md, touch.swipe_fit):
 * the sums of kept swipes are added up in memory (Collector) and reach the statistics store only as a whole batch of at least [BATCH] swipes,
 * so no stored or exported difference ever isolates one swipe; a partial batch is lost with the process and never written.
 */
object SwipeFitStore {
    const val BATCH = 10
}
