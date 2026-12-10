// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.Key
import dev.vibeboard.engine.decode.KeyParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TouchModel

/**
 * E-mail fields and the ordinary layout's learned key shapes. The e-mail layout differs from the ordinary letters layout only by the @ key, so every key they share sits
 * in the same cell and means the same thing: what was learned for it on the ordinary layout is what the e-mail layout should use. The e-mail layout's own touch model may
 * exist and be empty or sparse (the printed-center default made when the layout was first asked for, or a few taps learned there when "Learn key positions here" is on for
 * e-mail fields); a model that exists is never "no data", so [KeyPriors.aliasFor] (which only answers while a layout has no model) is not enough. [fill] gives each key that
 * the layout's own model knows too little about the ordinary layout's parameters for the same cell. Pure: no Android, nothing stored.
 */
object AliasFill {
    /** a key with fewer own taps than this takes the ordinary layout's parameters when that has more (the touch fit's own prior weight for a key mean, [OffsetBuilder.KEY_PRIOR]) */
    const val MIN_OWN_TAPS = OffsetBuilder.KEY_PRIOR

    /** the two keys are the same cell (within 1.5 px in position and size), as [KeyPriors.sameLetterCells] counts it */
    @JvmStatic fun sameCell(a: Key, b: Key) =
        Math.abs(a.cx - b.cx) <= 1.5 && Math.abs(a.cy - b.cy) <= 1.5 && Math.abs(a.w - b.w) <= 1.5 && Math.abs(a.h - b.h) <= 1.5

    /** the taps behind the letters of [m]: the source with the most is the one to borrow from */
    @JvmStatic fun letterTaps(m: TouchModel): Double = m.params.filter { it.code in 'a'.code..'z'.code }.sumOf { it.n }

    /**
     * [own] with, for every key it has fewer than [minOwn] taps for and that [src] has more taps for in the same cell, the parameters of [src]. [own] itself (the same
     * instance) when nothing is borrowed, so callers can keep a cache by identity. Keys [src] does not have (the @ key) and keys of [own] with enough data stay as they are.
     */
    @JvmStatic fun fill(own: TouchModel, src: TouchModel, minOwn: Double = MIN_OWN_TAPS): TouchModel {
        var changed = false
        val ps = own.params.map { p ->
            val k = own.geometry.byCode[p.code]; val sk = src.geometry.byCode[p.code]
            if (p.n < minOwn && k != null && sk != null && src.covers(p.code) && sameCell(k, sk)) {
                val sp = src.param(p.code)
                if (sp.n > p.n) { changed = true; KeyParams(p.code, sp.ox, sp.oy, sp.cov, sp.n) } else p
            } else p
        }
        return if (!changed) own else TouchModel(own.geometry, ps, own.tailWeight, own.tailScale, own.outlier, own.slip, own.slipDirections)
    }

    /**
     * The learned centers ([KeyOffset]) of the layout [signature] ([own]: null when it has no table) with, for every key it has fewer than [minOwn] taps for that [src] (the ordinary
     * layout's table) has more taps for in the same cell, the ordinary layout's offset. The space bar edge of a letter above the bar is taken along only when the bar sits in the
     * same cell on both layouts. [own] itself when nothing is borrowed.
     */
    @JvmStatic fun fillOffsets(signature: String, own: OffsetTable?, src: OffsetTable, geometry: KeyboardGeometry, srcGeometry: KeyboardGeometry, minOwn: Int = MIN_OWN_TAPS.toInt()): OffsetTable? {
        val bar = geometry.byCode[32]; val srcBar = srcGeometry.byCode[32]
        val barSame = bar != null && srcBar != null && sameCell(bar, srcBar)
        val codes = LinkedHashSet<Int>()
        own?.offsets?.forEach { codes += it.code }
        src.offsets.forEach { if (geometry.byCode.containsKey(it.code)) codes += it.code }
        var changed = false
        val out = ArrayList<KeyOffset>()
        for (code in codes) {
            val p = own?.get(code); val s = src[code]; val k = geometry.byCode[code]; val sk = srcGeometry.byCode[code]
            if (s != null && k != null && sk != null && sameCell(k, sk) && (p == null || p.n < minOwn) && s.n > (p?.n ?: 0)) {
                changed = true
                out += KeyOffset(code, s.x, s.y, s.n, if (barSame) s.spaceEdge else p?.spaceEdge ?: 0f, if (barSame) s.spaceEdgeContext else p?.spaceEdgeContext ?: 0f)
            } else if (p != null) out += p
        }
        return if (!changed) own else OffsetTable(signature, out, own?.profilesUsed ?: emptyList())
    }
}
