// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Evaluation of a "space repair" rule: a conventional autocorrect (the plain corrector) acts on a token; the decoder's best two-word hypothesis S replaces
 * its output iff score(S) - max(score(literal), score(corrected)) > margin. One decode serves every margin and every hidden-space prior: the prior is added
 * to every two-word hypothesis alike (so it neither changes which pairs survive the cut nor their order) and is therefore the same as a shift of the margin
 * by alpha * prior; [SpaceFixSystem.checkCore] verifies that by decoding with the prior itself.
 */
class SpaceFixView(val literal: String, val baseOut: String, val tScore: Double, val bScore: Double?, val split: Hypothesis?)

class SpaceFixCore(private val dec: Decoder, private val plain: PlainCorrector, private val geometry: KeyboardGeometry) {
    private var lastTok: SimToken? = null
    private val cache = HashMap<String, SpaceFixView>()
    var views = 0; var withSplit = 0; var correctedDiffers = 0; var correctedUnscorable = 0

    fun view(tok: SimToken, ctx: List<String>): SpaceFixView {
        if (tok !== lastTok) { cache.clear(); lastTok = tok }
        return cache.getOrPut(ctx.joinToString(" ")) { compute(tok, ctx) }
    }

    private fun compute(tok: SimToken, ctx: List<String>): SpaceFixView {
        val lit = Literal.printed(geometry, tok.xs, tok.ys)
        val b = plain.correct(lit)[0]
        val r = dec.decode(tok.xs, tok.ys, ctx, extra = if (b != lit) Pair(b, 0.0) else null)
        val t = r.ranked.first { it.isLiteral }
        val s = r.ranked.firstOrNull { it.words == 2 }
        val bh = if (b == lit) t else r.ranked.firstOrNull { it.words == 1 && it.text == b }
        views++
        if (s != null) { withSplit++; if (b != lit) { correctedDiffers++; if (bh == null) correctedUnscorable++ } }
        return SpaceFixView(lit, b, t.score, bh?.score, s)
    }

    fun info() = "INFO\tspacefix views=$views with_split=$withSplit corrected_differs=$correctedDiffers corrected_unscorable=$correctedUnscorable"
}

class SpaceFixSystem(private val core: SpaceFixCore, private val margin: Double, private val shift: Double, private val checkCore: SpaceFixCore?, private val stats: Metrics) {
    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val v = core.view(tok, ctx)
        var out = v.baseOut
        val s = v.split
        if (s != null) {
            val ref = if (v.bScore != null) maxOf(v.tScore, v.bScore) else v.tScore
            if (s.score + shift - ref > margin) out = s.text
            if (checkCore != null) {
                val c = checkCore.view(tok, ctx).split
                stats.add("check_n")
                if (c == null || c.text != s.text || Math.abs(c.score - (s.score + shift)) > 1e-6) stats.add("check_mismatch")   // rare: ties at the top-12 cut of the pairs
            }
        }
        return Pair(out, listOf(out))
    }
}
