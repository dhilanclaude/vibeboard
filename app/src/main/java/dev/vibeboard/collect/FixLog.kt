// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.EditClass
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.engine.decode.KeyboardGeometry

/**
 * Schema 41, `fix` of the decoder element: what the keyboard knows about a word the user changed by hand afterwards or whose correction the user took back
 * (docs/engine-decoder.md, "What the user fixes by hand"). Numbers only: the strings were compared on the phone and are gone.
 * [how]: 1 the correction was restored (the typed string is the final word), 2 another word was picked from the strip, 3 the word was re-opened and committed as another word,
 * 4 changed otherwise. [rank]: the final word's index in the decoder's full ranking at the decision (0 first; -1 it was not a candidate). [lead]: its score minus the score of the
 * word the decoder output (nats, 0.25 steps; negative: it trailed; null: not a candidate or no output among the ranking). [cls]: [EditClass] from the typed string to the final word;
 * [corrCls]: from the typed string to the committed word (0: the typed string was kept). [dict]: the final word is in the main dictionary (bit 1) and / or the user's store (bit 2:
 * the decoder had it as a user word at the decision, or the personal store knows it). [len]: its letters. [typedStatus]: the typed string in the personal store when it was decided: -1 no store in use, 0 absent or kept once,
 * 1 known, 2 doubted (kept twice or more, not known), 3 vouched; [typedUses], [typedFixes]: its kept uses and fixes against it (0..15). [asked], [inTime]: the model was asked about this word
 * (1 / 0, -1 not recorded) and its answer was in time (1 / 0, -1 not asked). [posture]: the posture the decision used (0 two thumbs, 1 right, 2 left; +3 when one thumb is
 * assumed without knowing which).
 */
class FixLog(val how: Int, val rank: Int, val lead: Float?, val cls: Int, val corrCls: Int, val dict: Int, val len: Int, val typedStatus: Int,
             val typedUses: Int, val typedFixes: Int, val asked: Int, val inTime: Int, val posture: Int) {
    companion object { const val SIZE = 13 }
}

/**
 * What a decision leaves in memory for a possible later [FixLog] (never stored, never exported): the decoder's full ranking, which hypothesis was output, the layout's notion of
 * neighboring keys, and the typed string's entry in the personal store when it was decided. Dropped when the event closes.
 */
class FixSnap(val ranked: List<Hypothesis>, val outputIndex: Int, val near: (Int, Int) -> Boolean, val typedStatus: Int, val typedUses: Int, val typedFixes: Int, val posture: Int)

object FixLook {
    const val RESTORED = 1
    const val PICKED = 2
    const val RETYPED = 3
    const val CHANGED = 4
    private fun norm(s: String) = s.lowercase().replace('’', '\'')

    /** the memory of a decision, made at the decoder (the typed string's store entry: [uses, fixes, status] or null) */
    fun snapOf(r: DecodeResult, g: KeyboardGeometry?, entry: IntArray?, storeInUse: Boolean, posture: Int): FixSnap {
        val out = r.ranked.indexOfFirst { it.text == r.output && it.isLiteral == (r.output == r.literal) }
        return FixSnap(r.ranked, out, if (g == null) EditClass.QWERTY else nearFrom(g),
            if (!storeInUse) -1 else entry?.get(2) ?: 0, entry?.get(0)?.coerceIn(0, 15) ?: 0, entry?.get(1)?.coerceIn(0, 15) ?: 0, posture)
    }

    /** two letter keys are neighbors when their rows are the same or adjacent and they are at most one key apart */
    fun nearFrom(g: KeyboardGeometry): (Int, Int) -> Boolean = { a, b ->
        val ka = g.byCode[a]; val kb = g.byCode[b]
        ka != null && kb != null && a != b && Math.abs(g.row(ka) - g.row(kb)) <= 1 && Math.abs(ka.cx - kb.cx) <= 1.05 * g.pitch
    }

    /**
     * Main dictionary (bit 1) and personal store (bit 2: known to the store, that is kept at least twice or vouched) membership of a word (every part of a multi-word text must be in it).
     * Not the keyboard's history: a word committed just now is already in it. A candidate that the decoder flagged as a user word at the decision adds bit 2 in [fill].
     */
    val defaultDict: (String) -> Int = { w ->
        try {
            val parts = norm(w).split(' ').filter { it.isNotEmpty() }
            val main = dev.vibeboard.shadow.DecoderShadow.mainLexicon()?.let { lx -> parts.isNotEmpty() && parts.all { lx.indexOf(it) >= 0 } } == true
            val user = parts.isNotEmpty() && parts.all { dev.vibeboard.shadow.DecoderShadow.userStoreHas(it) }
            (if (main) 1 else 0) or (if (user) 2 else 0)
        } catch (_: Throwable) { 0 }
    }

    /**
     * The record for a finished word, or null when the word was not changed: [finalWord] the word that finally stands (null: not known), [how] the collector's CorrHow.
     * Pure apart from [dictOf]; the strings are compared here and not kept.
     */
    fun fill(typed: String?, committed: String?, finalWord: String?, outcome: TuningOutcome, how: Int, snap: FixSnap?, cascade: CascadeLog?, dictOf: (String) -> Int): FixLog? {
        if (typed == null || committed == null || finalWord == null || snap == null || finalWord.isBlank()) return null
        val fn = norm(finalWord); val cn = norm(committed); val tn = norm(typed)
        if (!outcome.undone && !outcome.fixedLater && fn == cn) return null
        val kind = when {
            outcome.undone && fn == tn -> RESTORED
            how == CorrHow.PICKED -> PICKED
            how == CorrHow.RETYPED -> RETYPED
            else -> CHANGED
        }
        val rank = snap.ranked.indexOfFirst { norm(it.text) == fn }
        val out = snap.ranked.getOrNull(snap.outputIndex)
        val lead = if (rank < 0 || out == null) null else DualLog.round(snap.ranked[rank].score - out.score)
        val dict = dictOf(finalWord) or (if (rank >= 0 && snap.ranked[rank].userWord) 2 else 0)
        return FixLog(kind, rank, lead, EditClass.of(typed, finalWord, snap.near), EditClass.of(typed, committed, snap.near), dict, finalWord.count { it.isLetter() }.coerceAtMost(99),
            snap.typedStatus, snap.typedUses, snap.typedFixes, cascade?.asked ?: -1, cascade?.inTime ?: -1, snap.posture)
    }
}
