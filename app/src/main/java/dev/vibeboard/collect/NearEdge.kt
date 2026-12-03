// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/**
 * The near-edge log: counts of the taps that land close to the space bar's printed top edge, so that what the movable edge does can be
 * measured directly (how many taps near the edge become Space, and whether those were corrected at once) without any label.
 *
 * A tap qualifies if it lies within [BAND_P] key pitches of the edge, above it (a bottom-row letter's cell) or below it (the bar), and
 * its x is within the bar's printed width, and the key it produced is Space or a letter. Each qualifying tap becomes one count in a cell
 * of [EdgeKey]: which side of the edge, which quarter of the bar's width, the distance to the edge in steps of [DIST_STEP_P], the key it
 * produced and the edge setting that was active. Whether the tap's character was deleted is decided by the next [DELETE_WINDOW] key
 * presses (a Backspace press among them counts as a deletion: a cheap sign that the key was wrong, not a proof); that is the second
 * number of the cell. Numbers only, no per-tap rows, no order, no time, no text. Only taps the collector accepts are observed
 * (so nothing in password, incognito or no-learning fields, and nothing with the touch statistics off).
 */
class NearEdge(private val store: StatsStore, private val mode: () -> Int) {
    private class Open(val key: EdgeKey, var left: Int)

    private val open = ArrayList<Open>(4)
    private var cachedGeometry: KeyGeometry? = null
    private var bar: KeyCell? = null

    /** A key press has arrived (any key of the alphabet layout, Backspace included); [week] is the current ISO week. */
    fun onTap(tap: Tap, week: Int) {
        // first the presses that follow earlier observations
        var i = 0
        while (i < open.size) {
            val o = open[i]
            if (tap.code == Keys.BACKSPACE) { finish(o, true); open.removeAt(i); continue }
            o.left--
            if (o.left <= 0) { finish(o, false); open.removeAt(i); continue }
            i++
        }
        val k = classify(tap, week) ?: return
        open.add(Open(k, DELETE_WINDOW))
    }

    /** What is still waiting (the field ended, the keyboard was hidden) counts as not deleted. */
    fun flush() { for (o in open) finish(o, false); open.clear() }

    /** Drops what is waiting without counting it (the data was erased, incognito was switched on). */
    fun clear() { open.clear() }

    private fun finish(o: Open, deleted: Boolean) = store.addNearEdge(o.key, deleted)

    private fun barOf(g: KeyGeometry): KeyCell? {
        if (g !== cachedGeometry) { cachedGeometry = g; bar = g.keyTable().firstOrNull { it.code == Keys.SPACE && it.width > 0f && it.height > 0f } }
        return bar
    }

    private fun classify(tap: Tap, week: Int): EdgeKey? {
        val code = tap.code
        if (code != Keys.SPACE && !(code > 0 && Character.isLetter(code))) return null
        val g = tap.geometry
        val b = barOf(g) ?: return null
        val left = b.cx - b.width / 2f
        if (tap.x < left || tap.x >= left + b.width) return null
        val dist = (tap.y - (b.cy - b.height / 2f)) / g.profile.pitch   // negative: above the edge, in the letter row
        if (Math.abs(dist) >= BAND_P) return null
        val side = if (dist < 0f) SIDE_LETTER else SIDE_BAR
        val xb = ((tap.x - left) / (b.width / X_BUCKETS)).toInt().coerceIn(0, X_BUCKETS - 1)
        val db = (Math.abs(dist) / DIST_STEP_P).toInt().coerceIn(0, DIST_BUCKETS - 1)
        return EdgeKey(store.profileId(g), week, mode() + (if (tap.priorState >= 2) PRIOR_MODE_OFFSET else 0), side, xb, db, dev.vibeboard.layout.CellMap.toCell(g.profile.layout, code)) // by cell, like every stored key
    }

    companion object {
        /** added to the mode of a press decided with a key prior in hand (vb_key_priors): modes 3, 4, 5 */
        const val PRIOR_MODE_OFFSET = 3
        const val BAND_P = 0.3f
        const val DIST_STEP_P = 0.05f
        const val DIST_BUCKETS = 6
        const val X_BUCKETS = 4
        const val DELETE_WINDOW = 2
        const val SIDE_LETTER = 0
        const val SIDE_BAR = 1
        /** the columns of a row of `touch.near_edge` */
        val FIELDS = listOf("profile", "week", "mode", "side", "x_bucket", "dist_bucket", "key", "n", "deleted")
    }
}
