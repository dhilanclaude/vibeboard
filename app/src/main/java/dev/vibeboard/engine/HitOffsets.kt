// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.KeyCell
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.HitOffsetRow
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TouchCell
import kotlin.math.abs
import kotlin.math.hypot

/** The learned landing offset of one key in px (where the thumb lands relative to the centre of the key's cell) and the taps behind it. */
class KeyOffset(val code: Int, val x: Float, val y: Float, val n: Int)

/** The offsets of every key of one keyboard geometry ([signature]), and which stored profiles contributed. */
class OffsetTable(val signature: String, val offsets: List<KeyOffset>, val profilesUsed: List<Int>) {
    private val byCode = offsets.associateBy { it.code }
    operator fun get(code: Int): KeyOffset? = byCode[code]
    fun rows() = offsets.map { HitOffsetRow(it.code, it.x, it.y, it.n) }
}

/**
 * Builds the offsets of the personal hit regions from the statistics of the collector.
 *
 * Which taps count for a key of the current geometry: those of a stored profile whose key table is known if that table has the
 * same key with its cell centre and size within [CENTRE_TOLERANCE_PX] / [SIZE_TOLERANCE_PX] (so a layout change that moves some keys
 * leaves the data of all other keys in use); those of a stored profile without a key table (data from before the signature
 * existed) only for letters, apostrophe and digits and only if the profile's scalar geometry is the same as the current one (layout,
 * keyboard width and height, pitch and row height within half a pixel, number row, one-handed, split, floating): the other keys
 * (Enter, period, space, ...) are what layout changes move, and nothing says where they were.
 *
 * Per key the mean landing offset (dx, dy in px, over all tiers, contexts and speed bins; taps counted as "far" are not in the sums)
 * is shrunk toward the mean of its group (same row, same half of the keyboard) with weight n/(n+[KEY_PRIOR]); the group mean, taken
 * over all taps of the group, is shrunk toward zero with weight n/(n+[GROUP_PRIOR]); keys without data get their group's value; the
 * length of an offset is clamped to half the smaller side of the key's cell.
 */
object OffsetBuilder {
    const val KEY_PRIOR = 8.0
    const val GROUP_PRIOR = 20.0
    const val CENTRE_TOLERANCE_PX = 2f
    const val SIZE_TOLERANCE_PX = 3f
    const val SCALAR_TOLERANCE_PX = 0.5f

    fun build(stats: StatsStore, g: KeyGeometry): OffsetTable {
        val cur = g.profile
        val table = g.keyTable()
        val currentByCode = table.associateBy { it.code }

        // which keys of each stored profile count
        val matchers = ArrayList<((Int) -> Boolean)?>()
        val used = ArrayList<Int>()
        for ((id, p) in stats.profiles.withIndex()) {
            val stored = stats.keyTables[id]
            val matcher: ((Int) -> Boolean)? = when {
                stored != null && stored.isNotEmpty() -> keyMatcher(stored, currentByCode)
                p.signature.isEmpty() && sameScalarGeometry(p, cur) -> alignableOnly
                else -> null
            }
            matchers.add(matcher)
        }

        val n = HashMap<Int, Double>(); val sx = HashMap<Int, Double>(); val sy = HashMap<Int, Double>()
        val usedProfiles = HashSet<Int>()
        for ((k, c) in stats.cells) {
            val matcher = matchers.getOrNull(k.profile) ?: continue
            if (!matcher(k.target)) continue
            val taps = c.v[TouchCell.N]
            if (taps <= 0.0) continue
            val pitch = stats.profiles[k.profile].pitch.toDouble()
            n.merge(k.target, taps, Double::plus)
            sx.merge(k.target, c.v[TouchCell.SDX] * pitch, Double::plus)
            sy.merge(k.target, c.v[TouchCell.SDY] * pitch, Double::plus)
            usedProfiles.add(k.profile)
        }
        used.addAll(usedProfiles.sorted())

        // groups: same row, same half of the keyboard
        val half = if (cur.widthPx > 0) cur.widthPx / 2f else Float.MAX_VALUE
        fun group(k: KeyCell) = g.rowOf(k.code) * 2 + (if (k.cx < half) 0 else 1)
        val gn = HashMap<Int, Double>(); val gx = HashMap<Int, Double>(); val gy = HashMap<Int, Double>()
        for (k in table) {
            val key = group(k)
            gn.merge(key, n[k.code] ?: 0.0, Double::plus)
            gx.merge(key, sx[k.code] ?: 0.0, Double::plus)
            gy.merge(key, sy[k.code] ?: 0.0, Double::plus)
        }

        val out = ArrayList<KeyOffset>(table.size)
        for (k in table) {
            val key = group(k)
            val groupN = gn[key] ?: 0.0
            val shrink = groupN / (groupN + GROUP_PRIOR)
            val groupX = if (groupN > 0) (gx[key]!! / groupN) * shrink else 0.0
            val groupY = if (groupN > 0) (gy[key]!! / groupN) * shrink else 0.0
            val taps = n[k.code] ?: 0.0
            val w = taps / (taps + KEY_PRIOR)
            var ox = (if (taps > 0) w * (sx[k.code]!! / taps) else 0.0) + (1 - w) * groupX
            var oy = (if (taps > 0) w * (sy[k.code]!! / taps) else 0.0) + (1 - w) * groupY
            val side = if (k.width > 0f && k.height > 0f) minOf(k.width, k.height) else cur.pitch
            val limit = 0.5 * side
            val len = hypot(ox, oy)
            if (len > limit && len > 0) { ox *= limit / len; oy *= limit / len }
            out.add(KeyOffset(k.code, ox.toFloat(), oy.toFloat(), taps.toInt()))
        }
        return OffsetTable(cur.signature, out, used)
    }

    private val alignableOnly: (Int) -> Boolean = { Keys.isAlignable(it) }

    private fun keyMatcher(stored: List<KeyCell>, now: Map<Int, KeyCell>): (Int) -> Boolean {
        val byCode = stored.associateBy { it.code }
        return { code -> sameKey(byCode[code], now[code]) }
    }

    private fun sameKey(stored: KeyCell?, now: KeyCell?): Boolean =
        stored != null && now != null &&
            abs(stored.cx - now.cx) <= CENTRE_TOLERANCE_PX && abs(stored.cy - now.cy) <= CENTRE_TOLERANCE_PX &&
            abs(stored.width - now.width) <= SIZE_TOLERANCE_PX && abs(stored.height - now.height) <= SIZE_TOLERANCE_PX

    fun sameScalarGeometry(a: Profile, b: Profile) =
        a.landscape == b.landscape && a.layout == b.layout && a.widthPx == b.widthPx && a.heightPx == b.heightPx &&
            abs(a.pitch - b.pitch) <= SCALAR_TOLERANCE_PX && abs(a.rowHeight - b.rowHeight) <= SCALAR_TOLERANCE_PX &&
            a.numberRow == b.numberRow && a.oneHanded == b.oneHanded && a.split == b.split && a.floating == b.floating
}
