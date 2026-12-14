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
import dev.vibeboard.engine.decode.TapFieldParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.MoveModel
import dev.vibeboard.engine.decode.TouchModel
import kotlin.math.abs

/** The touch model of one keyboard geometry for the shadow decoder, and what it was made from. */
class ShadowTouchModel(val model: TouchModel, val personal: Boolean, val moves: MoveModel, val letterTaps: Double, val builtAtMs: Long,
                        /** the personal missed-space rate of this typist at [builtAtMs] (dev.vibeboard.engine.learn.MissedSpaceRate); the decoder reads it only with the setting vb_personal_space_rate on */
                        val spaceMiss: Double = dev.vibeboard.engine.learn.MissedSpaceRate.PRIOR)

/** Builds the decoder's touch model from the collector's live statistics (the same cell sums an export carries). */
object ShadowTouch {
    /** with fewer labeled letter taps than this the printed-center model with default spreads is used */
    const val MIN_LETTER_TAPS = 300.0
    /** generic spread of a landing point in key widths (a thumb on a key: a third of a key), the same for every key, for a typist with no data yet */
    const val DEFAULT_SD = 0.30
    /**
     * the heavy tail of the touch distribution (the fit and the printed-center model both use it): the same narrow + wide mixture as the key decision's touch
     * term ([TapFieldParams.TOUCH_TAIL_WEIGHT] of taps from a component [TapFieldParams.TOUCH_TAIL_SCALE] times as wide), fitted on public taps (How We Type,
     * docs/engine-decoder.md section "Constants from public data")
     */
    const val TAIL_WEIGHT = TapFieldParams.TOUCH_TAIL_WEIGHT
    const val TAIL_SCALE = TapFieldParams.TOUCH_TAIL_SCALE
    /**
     * Slips (docs/engine-decoder.md, section "Slips"): the generic share of letter taps that land squarely on an adjacent letter (TouchModel.slip), chosen on public text with
     * simulated typists with and without slips; the evidence one tap gives against an adjacent letter saturates at about ln(1 / (SLIP x a neighbor's share)).
     */
    const val SLIP = 0.01
    /** pseudo-taps of the generic share in the user's estimate ([userSlip]) */
    const val SLIP_PRIOR_TAPS = 3000.0
    /**
     * average letters per word and doubled-letter positions per word of ordinary English text, for turning the per-word counters into per-letter move rates:
     * measured on the public conversational text of the evaluation (oasst1 and hh-rlhf human turns, train split, 692,363 words: 4.82 and 0.093), the same
     * statistics the simulation computes from that text (engine-eval textStats)
     */
    private const val AVG_LETTERS = 4.8
    private const val AVG_DOUBLES = 0.09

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
        val spaceMiss = PersonalSpaceRate.rateOf(stats, nowMs)
        if (letterTaps < MIN_LETTER_TAPS)
            return ShadowTouchModel(TouchModel.simple(kg, DEFAULT_SD, tailWeight = TAIL_WEIGHT, tailScale = TAIL_SCALE, slip = SLIP), false, moves, letterTaps, nowMs, spaceMiss)
        return ShadowTouchModel(TouchModel.fit(kg, sums, FitOptions(tailWeight = TAIL_WEIGHT, tailScale = TAIL_SCALE, slip = userSlip(stats, kg))), true, moves, letterTaps, nowMs, spaceMiss)
    }

    /**
     * The user's slip share from the stored tap sample (labeled letter taps; no other stored data): the labeled taps aimed at a letter that landed in the
     * central half of an adjacent letter's cell, shrunk toward [generic] with [SLIP_PRIOR_TAPS] pseudo-taps; never below [generic] (the labels see only
     * slips that were corrected or fixed by hand, so the count is a lower bound) and at most twice it. With the sample erased it is [generic].
     */
    fun userSlip(stats: StatsStore, kg: KeyboardGeometry, generic: Double = SLIP): Double {
        val rows = try { synchronized(stats) { ArrayList(stats.sample) } } catch (_: Throwable) { return generic }
        var n = 0; var s = 0
        for (r in rows) {
            if (r.target !in 'a'.code..'z'.code) continue
            val t = kg.byCode[r.target] ?: continue
            n++
            if (r.pressed == r.target || r.pressed !in 'a'.code..'z'.code) continue
            val p = kg.byCode[r.pressed] ?: continue
            if (!dev.vibeboard.engine.decode.TapField.adjacent(t, p, kg.pitch)) continue
            val x = t.cx + r.dx100 / 100.0 * kg.pitch; val y = t.cy + r.dy100 / 100.0 * kg.pitch
            if (abs(x - p.cx) <= p.w / 4 && abs(y - p.cy) <= p.h / 4) s++
        }
        return ((s + SLIP_PRIOR_TAPS * generic) / (n + SLIP_PRIOR_TAPS)).coerceIn(generic, 2 * generic)
    }

    fun default(kg: KeyboardGeometry, nowMs: Long) =
        ShadowTouchModel(TouchModel.simple(kg, DEFAULT_SD, tailWeight = TAIL_WEIGHT, tailScale = TAIL_SCALE, slip = SLIP), false, MoveModel(), 0.0, nowMs)
}
