// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.KeyCell
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.HitOffsetRow
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.TouchCell
import dev.vibeboard.collect.Tier
import kotlin.math.abs
import kotlin.math.hypot

/** The learned landing offset of one key in px (where the thumb lands relative to the center of the key's cell) and the taps behind it. */
class KeyOffset(val code: Int, val x: Float, val y: Float, val n: Int, /** for a letter above the space bar: how far the bar's top edge moves up into this letter's column, px (see [SpaceEdge]) */ val spaceEdge: Float = 0f,
    /** the same move without the base rate ([SpaceParams.baseRate] false): the one the decision function uses when a context prior is in play */
    val spaceEdgeContext: Float = spaceEdge)

/** The offsets of every key of one keyboard geometry ([signature]), and which stored profiles contributed. */
class OffsetTable(val signature: String, val offsets: List<KeyOffset>, val profilesUsed: List<Int>) {
    private val byCode = offsets.associateBy { it.code }
    operator fun get(code: Int): KeyOffset? = byCode[code]
    fun rows() = offsets.map { HitOffsetRow(it.code, it.x, it.y, it.n, it.spaceEdge) }
}

/**
 * Builds the offsets of the personal hit regions from the statistics of the collector.
 *
 * Which taps count for a key of the current geometry: those of a stored profile whose key table is known if that table has the
 * same key with its cell center and size within [CENTRE_TOLERANCE_PX] / [SIZE_TOLERANCE_PX] (so a layout change that moves some keys
 * leaves the data of all other keys in use); those of a stored profile without a key table (data from before the signature
 * existed) only for letters, apostrophe and digits and only if the profile's scalar geometry is the same as the current one (layout,
 * keyboard width and height, pitch and row height within half a pixel, number row, one-handed, split, floating): the other keys
 * (Enter, period, space, ...) are what layout changes move, and nothing says where they were.
 *
 * Letters and digits get an offset; comma and period get the vertical part of one ([MARK_Y], [markOffset]); the other function and punctuation keys (123, space,
 * Enter, Shift, backspace, ...) keep their stock cells, so their rows in the table are zero (with the number of taps seen). Per key the mean landing offset (dx, dy in px, over all tiers, contexts and speed bins, older weeks weighed down by [HALF_LIFE_WEEKS]; taps counted as "far" are not in the sums)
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
    /**
     * The landing offsets of older weeks count less: a week's taps weigh 0.5^(age / [HALF_LIFE_WEEKS]), age = how many weeks with data are newer.
     * A person's mean landing point drifts (grip, posture, a new phone case); with every stored week weighing the same the centers lag behind
     * it. With the half-life they follow. Counts ([KeyMean.n], the shrinkage) stay the plain tap counts.
     * One week is a round value, not a fitted one: no public data follows one person's taps over weeks. Where the centers go is learned from the device's
     * own taps; the half-life only sets how fast older weeks fade.
     */
    const val HALF_LIFE_WEEKS = 1.0

    /**
     * Comma and period learn the vertical part of their landing point ([MARK_Y]): thumbs land on these two keys, in the bottom row, a quarter of a key above
     * the center (measured on public typists' bottom-row taps and on one person's own), and the decision of the keys beside them (letters above, the space bar)
     * then meets them where they land instead of where they are printed. Only the vertical part: the horizontal one (the same measurement) moved the space bar's
     * border with the marks and cost it taps (docs/engine-decoder.md, "Learned vertical positions for comma and period").
     */
    const val MARK_Y = true

    /** What the shrinkage does; the defaults are what the keyboard uses. [perKey] false gives every key its group's value (no key level). */
    class Params(val keyPrior: Double = KEY_PRIOR, val groupPrior: Double = GROUP_PRIOR, val perKey: Boolean = true, val space: SpaceParams = SpaceParams(),
                 /** [HALF_LIFE_WEEKS]; infinity: every week weighs the same (before) */ val halfLifeWeeks: Double = HALF_LIFE_WEEKS,
                 /** [MARK_Y]; false: comma and period keep their printed center (the table before) */ val markY: Boolean = MARK_Y)

    /** The mean landing point of the taps of a key, in px from the center of its cell, and how many taps there are. */
    class KeyMean(val n: Double, val mx: Double, val my: Double)

    /**
     * The offsets of the keys of [g] as they are typed. What is stored is kept by CELL ([dev.vibeboard.layout.CellMap]): when a letter of the layout was changed, the table is
     * built in cell space (the geometry named by cells, so the statistics and the stored key tables match) and the rows are given back to the keys that type those cells'
     * letters now. With no change this is [buildByCell] itself.
     */
    fun build(stats: StatsStore, g: KeyGeometry, params: Params = Params(), columnsOut: MutableMap<Int, SpaceColumn>? = null): OffsetTable {
        val layout = g.profile.layout
        if (!dev.vibeboard.layout.CellMap.active(layout)) return buildByCell(stats, g, params, columnsOut)
        val toCell = { c: Int -> dev.vibeboard.layout.CellMap.toCell(layout, c) }
        val fromCell = { c: Int -> dev.vibeboard.layout.CellMap.fromCell(layout, c) }
        val cols = if (columnsOut != null) HashMap<Int, SpaceColumn>() else null
        val t = buildByCell(stats, g.rekeyed(toCell), params, cols)
        cols?.forEach { (c, v) ->
            val code = fromCell(c)
            columnsOut!![code] = SpaceColumn(code, v.shiftPx, v.rawShiftPx, v.spaceMeanPx, v.spaceSigmaPx, v.letterMeanPx, v.letterSigmaPx, v.spaceTapsInColumn, v.letterTaps)
        }
        return OffsetTable(t.signature, t.offsets.map { KeyOffset(fromCell(it.code), it.x, it.y, it.n, it.spaceEdge, it.spaceEdgeContext) }, t.profilesUsed)
    }

    private fun buildByCell(stats: StatsStore, g: KeyGeometry, params: Params, columnsOut: MutableMap<Int, SpaceColumn>?): OffsetTable {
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

        // how old each week's data is: the number of newer weeks with data (weeks are yyyyww numbers: their order is time order)
        val weeks = stats.cells.keys.map { it.week }.distinct().sortedDescending()
        val weekWeight = HashMap<Int, Double>()
        for ((age, wk) in weeks.withIndex()) weekWeight[wk] = Math.pow(0.5, age / params.halfLifeWeeks)
        val n = HashMap<Int, Double>(); val wn = HashMap<Int, Double>(); val sx = HashMap<Int, Double>(); val sy = HashMap<Int, Double>()
        val vsy = HashMap<Int, Double>(); val vsyy = HashMap<Int, Double>()   // vertical sums of the letters, for the space boundary
        var spN = 0.0; var spX = 0.0; var spXX = 0.0; var spY = 0.0; var spYY = 0.0 // taps that registered as Space
        val usedProfiles = HashSet<Int>()
        for ((k, c) in stats.cells) {
            val matcher = matchers.getOrNull(k.profile) ?: continue
            if (!matcher(k.target)) continue
            val taps = c.v[TouchCell.N]
            if (taps <= 0.0) continue
            val pitch = stats.profiles[k.profile].pitch.toDouble()
            val ww = weekWeight[k.week] ?: 1.0
            if (Keys.isAlignable(k.target)) {
                vsy.merge(k.target, c.v[TouchCell.SDY] * pitch, Double::plus)
                vsyy.merge(k.target, c.v[TouchCell.SDYY] * pitch * pitch, Double::plus)
            } else if (k.target == Keys.SPACE && k.tier == Tier.PLAIN) {
                // only the taps the stock detection registered as Space: they are the ones cut off at the bar's stock top edge
                spN += taps; spX += c.v[TouchCell.SDX] * pitch; spXX += c.v[TouchCell.SDXX] * pitch * pitch
                spY += c.v[TouchCell.SDY] * pitch; spYY += c.v[TouchCell.SDYY] * pitch * pitch
            }
            n.merge(k.target, taps, Double::plus)
            wn.merge(k.target, ww * taps, Double::plus)
            sx.merge(k.target, ww * c.v[TouchCell.SDX] * pitch, Double::plus)
            sy.merge(k.target, ww * c.v[TouchCell.SDY] * pitch, Double::plus)
            usedProfiles.add(k.profile)
        }
        used.addAll(usedProfiles.sorted())
        val means = HashMap<Int, KeyMean>()
        for ((code, taps) in n) { val w = wn[code]!!; means[code] = KeyMean(taps, sx[code]!! / w, sy[code]!! / w) }
        val letters = HashMap<Int, KeyVar>()
        for ((code, taps) in n) if (Keys.isAlignable(code)) letters[code] = KeyVar(taps, vsy[code] ?: 0.0, vsyy[code] ?: 0.0)
        return fromMeans(means, g, params, used, SpaceInput(letters, if (spN > 0) SpaceSums(spN, spX, spXX, spY, spYY) else null), columnsOut)
    }

    /** The shrinkage, grouping and clamping of [build], from per-key means that may come from anywhere (also used to compare estimators). */
    fun fromMeans(means: Map<Int, KeyMean>, g: KeyGeometry, params: Params = Params(), used: List<Int> = emptyList(), space: SpaceInput? = null, columnsOut: MutableMap<Int, SpaceColumn>? = null): OffsetTable {
        val cur = g.profile
        val table = g.keyTable()
        val n = HashMap<Int, Double>(); val sx = HashMap<Int, Double>(); val sy = HashMap<Int, Double>()
        for ((code, m) in means) { n[code] = m.n; sx[code] = m.n * m.mx; sy[code] = m.n * m.my }

        // groups: same row, same half of the keyboard
        val half = if (cur.widthPx > 0) cur.widthPx / 2f else Float.MAX_VALUE
        fun group(k: KeyCell) = g.rowOf(k.code) * 2 + (if (k.cx < half) 0 else 1)
        val gn = HashMap<Int, Double>(); val gx = HashMap<Int, Double>(); val gy = HashMap<Int, Double>()
        for (k in table) {
            if (!Keys.isAlignable(k.code)) continue // function and punctuation keys never move and do not shape the group of the letters beside them
            val key = group(k)
            gn.merge(key, n[k.code] ?: 0.0, Double::plus)
            gx.merge(key, sx[k.code] ?: 0.0, Double::plus)
            gy.merge(key, sy[k.code] ?: 0.0, Double::plus)
        }

        val out = ArrayList<KeyOffset>(table.size)
        for (k in table) {
            if (params.markY && (k.code == Keys.COMMA || k.code == Keys.PERIOD)) { out.add(markOffset(k, n[k.code] ?: 0.0, sy[k.code] ?: 0.0, params, cur.pitch)); continue }
            if (!Keys.isAlignable(k.code)) { out.add(KeyOffset(k.code, 0f, 0f, (n[k.code] ?: 0.0).toInt())); continue }
            val key = group(k)
            val groupN = gn[key] ?: 0.0
            val shrink = groupN / (groupN + params.groupPrior)
            val groupX = if (groupN > 0) (gx[key]!! / groupN) * shrink else 0.0
            val groupY = if (groupN > 0) (gy[key]!! / groupN) * shrink else 0.0
            val taps = n[k.code] ?: 0.0
            val w = if (params.perKey) taps / (taps + params.keyPrior) else 0.0
            var ox = (if (taps > 0 && w > 0) w * (sx[k.code]!! / taps) else 0.0) + (1 - w) * groupX
            var oy = (if (taps > 0 && w > 0) w * (sy[k.code]!! / taps) else 0.0) + (1 - w) * groupY
            val side = if (k.width > 0f && k.height > 0f) minOf(k.width, k.height) else cur.pitch
            val limit = 0.5 * side
            val len = hypot(ox, oy)
            if (len > limit && len > 0) { ox *= limit / len; oy *= limit / len }
            out.add(KeyOffset(k.code, ox.toFloat(), oy.toFloat(), taps.toInt()))
        }
        if (space != null) {
            val byCode = out.associateBy { it.code }
            val columns = SpaceEdge.compute(table, cur.pitch, byCode, space, params.space)
            // the edge for the decision with a context prior: the same statistics without the base rate (the prior carries it)
            val context = SpaceEdge.compute(table, cur.pitch, byCode, space, params.space.withoutBaseRate())
            columnsOut?.putAll(columns)
            for (i in out.indices) {
                val c = columns[out[i].code]; val cc = context[out[i].code]
                if (c == null && cc == null) continue
                val o = out[i]; out[i] = KeyOffset(o.code, o.x, o.y, o.n, c?.shiftPx ?: 0f, cc?.shiftPx ?: 0f)
            }
        }
        return OffsetTable(cur.signature, out, used)
    }

    /**
     * The offset of comma or period ([MARK_Y]): no horizontal part; the vertical part is the mean landing of its taps ([sumY] px over [taps], weeks weighed like the
     * letters') shrunk toward the printed center with weight taps / (taps + [Params.keyPrior]) (there is no group to shrink to: the other keys of the row are
     * letters and the space bar), at most half the smaller side of the cell.
     */
    private fun markOffset(k: KeyCell, taps: Double, sumY: Double, params: Params, pitch: Float): KeyOffset {
        if (taps <= 0.0) return KeyOffset(k.code, 0f, 0f, 0)
        val w = taps / (taps + params.keyPrior)
        val side = if (k.width > 0f && k.height > 0f) minOf(k.width, k.height) else pitch
        val limit = 0.5 * side
        val oy = (w * sumY / taps).coerceIn(-limit, limit)
        return KeyOffset(k.code, 0f, oy.toFloat(), taps.toInt())
    }

    private val alignableOnly: (Int) -> Boolean = { Keys.isAlignable(it) }

    private fun keyMatcher(stored: List<KeyCell>, now: Map<Int, KeyCell>): (Int) -> Boolean {
        val byCode = stored.associateBy { it.code }
        return { code -> sameKey(byCode[code], now[code]) }
    }

    private fun sameKey(stored: KeyCell?, now: KeyCell?): Boolean =
        // the space bar is what a change of the bottom row's widths (the Enter key setting) stretches: its taps are used for the vertical
        // boundary to the letters above, which does not depend on its width, so for the bar only the row (center y, height) has to be the same
        if (stored != null && now != null && stored.code == Keys.SPACE) abs(stored.cy - now.cy) <= CENTRE_TOLERANCE_PX && abs(stored.height - now.height) <= SIZE_TOLERANCE_PX
        else
        stored != null && now != null &&
            abs(stored.cx - now.cx) <= CENTRE_TOLERANCE_PX && abs(stored.cy - now.cy) <= CENTRE_TOLERANCE_PX &&
            abs(stored.width - now.width) <= SIZE_TOLERANCE_PX && abs(stored.height - now.height) <= SIZE_TOLERANCE_PX

    fun sameScalarGeometry(a: Profile, b: Profile) =
        a.landscape == b.landscape && a.layout == b.layout && a.widthPx == b.widthPx && a.heightPx == b.heightPx &&
            abs(a.pitch - b.pitch) <= SCALAR_TOLERANCE_PX && abs(a.rowHeight - b.rowHeight) <= SCALAR_TOLERANCE_PX &&
            a.numberRow == b.numberRow && a.oneHanded == b.oneHanded && a.split == b.split && a.floating == b.floating
}
