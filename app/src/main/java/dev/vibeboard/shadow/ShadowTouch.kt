// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Counter
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.Tier
import dev.vibeboard.collect.TouchCell
import dev.vibeboard.engine.OffsetBuilder
import dev.vibeboard.engine.decode.FitOptions
import dev.vibeboard.engine.decode.Key
import dev.vibeboard.engine.decode.KeySums
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.MoveModel
import dev.vibeboard.engine.decode.TouchModel
import kotlin.math.abs

/** The touch model of one keyboard geometry for the shadow decoder, and what it was made from. */
class ShadowTouchModel(val model: TouchModel, val personal: Boolean, val moves: MoveModel, val letterTaps: Double, val builtAtMs: Long)

/** Builds the decoder's touch model from the collector's live statistics (the same cell sums an export carries). */
object ShadowTouch {
    /** with fewer labelled letter taps than this the printed-centre model with default spreads is used */
    const val MIN_LETTER_TAPS = 300.0
    /** generic spread of a landing point in key widths (a thumb on a key: a third of a key), the same for every key, for a typist with no data yet */
    const val DEFAULT_SD = 0.30
    /** generic allowance for slips: 4 % of taps from a component three times as wide (a heavy tail; the fit and the printed-centre model both use it) */
    const val TAIL_WEIGHT = 0.04
    const val TAIL_SCALE = 3.0
    /** average letters per word and doubled-letter positions per word of ordinary English text, for turning the per-word counters into per-letter move rates */
    private const val AVG_LETTERS = 4.3
    private const val AVG_DOUBLES = 0.3

    /** The engine's key rectangles from the collect package's key table (cells without a size get the letter-key size). */
    fun keyboardGeometry(g: KeyGeometry): KeyboardGeometry {
        val p = g.profile
        val keys = g.keyTable().filter { it.cx.isFinite() && it.cy.isFinite() }.map {
            Key(it.code, it.cx.toDouble(), it.cy.toDouble(), if (it.width > 0f) it.width.toDouble() else p.pitch.toDouble(),
                if (it.height > 0f) it.height.toDouble() else p.rowHeight.toDouble())
        }
        return KeyboardGeometry(p.widthPx.toDouble(), p.pitch.toDouble(), keys)
    }

    /** All 26 letters must be on the layout for the decoder to run (other alphabets are not supported). */
    fun usable(kg: KeyboardGeometry) = ('a'..'z').all { kg.byCode.containsKey(it.code) }

    /** Offset sums per target key for [g], from the stored profiles whose keys sit where the current ones do (the rule of the hit regions, [OffsetBuilder]). */
    fun sums(stats: StatsStore, g: KeyGeometry): Map<Int, KeySums> {
        val cur = g.profile
        val now = g.keyTable().associateBy { it.code }
        val matchers = stats.profiles.indices.map { id ->
            val stored = stats.keyTables[id]
            val p = stats.profiles[id]
            when {
                stored != null && stored.isNotEmpty() -> {
                    val byCode = stored.associateBy { it.code }
                    val f: (Int) -> Boolean = { code ->
                        val s = byCode[code]; val n = now[code]
                        s != null && n != null && abs(s.cx - n.cx) <= OffsetBuilder.CENTRE_TOLERANCE_PX && abs(s.cy - n.cy) <= OffsetBuilder.CENTRE_TOLERANCE_PX &&
                            abs(s.width - n.width) <= OffsetBuilder.SIZE_TOLERANCE_PX && abs(s.height - n.height) <= OffsetBuilder.SIZE_TOLERANCE_PX
                    }
                    f
                }
                p.signature.isEmpty() && OffsetBuilder.sameScalarGeometry(p, cur) -> { code: Int -> Keys.isAlignable(code) }
                else -> null
            }
        }
        val out = HashMap<Int, KeySums>()
        for ((k, c) in stats.cells) {
            val m = matchers.getOrNull(k.profile) ?: continue
            if (!m(k.target) || c.v[TouchCell.N] <= 0.0) continue
            val s = out.getOrPut(k.target) { KeySums() }
            s.n += c.v[TouchCell.N]; s.sx += c.v[TouchCell.SDX]; s.sy += c.v[TouchCell.SDY]
            s.sxx += c.v[TouchCell.SDXX]; s.syy += c.v[TouchCell.SDYY]; s.sxy += c.v[TouchCell.SDXY]
        }
        return out
    }

    fun build(stats: StatsStore, g: KeyGeometry, kg: KeyboardGeometry, nowMs: Long): ShadowTouchModel {
        val sums = sums(stats, g)
        val letterTaps = sums.entries.filter { it.key in 'a'.code..'z'.code }.sumOf { it.value.n }
        val moves = MoveModel.fromCounters({ name -> stats.counterTotal(name).toDouble() }, AVG_LETTERS, AVG_DOUBLES)
        if (letterTaps < MIN_LETTER_TAPS)
            return ShadowTouchModel(TouchModel.simple(kg, DEFAULT_SD, tailWeight = TAIL_WEIGHT, tailScale = TAIL_SCALE), false, moves, letterTaps, nowMs)
        return ShadowTouchModel(TouchModel.fit(kg, sums, FitOptions(tailWeight = TAIL_WEIGHT, tailScale = TAIL_SCALE)), true, moves, letterTaps, nowMs)
    }

    fun default(kg: KeyboardGeometry, nowMs: Long) =
        ShadowTouchModel(TouchModel.simple(kg, DEFAULT_SD, tailWeight = TAIL_WEIGHT, tailScale = TAIL_SCALE), false, MoveModel(), 0.0, nowMs)
}
