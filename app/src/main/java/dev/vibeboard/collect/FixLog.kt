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
 *
 * Schema 52 adds the decision record (elements 13 and on; a record of an older export reads them as -1 / null): [gapTop], [gapTyped]: the final word's score minus the best
 * candidate's and minus the typed string's (nats, 0.25 steps; null: the final word was not a candidate or the ranking has no such entry); [typedDict]: the typed string's
 * dictionary bits as for [dict]; [finalBand], [typedBand]: the word's absolute unigram frequency rank in the main lexicon as a band, round(4 * log2(rank + 1)) (0 the most frequent word,
 * 40 about rank 1,000, 68 about 130,000; -1 not a lexicon word); [timeBand]: the time from the word's commit to the moment its record closed, 0 under half a second, else
 * 1 + floor(log2(seconds * 2)) up to 14 (-1 unknown); [finalTouch], [finalLm]: the final word's touch log-likelihood and n-gram score as the decoder had them (0.25 steps; null as for the gaps),
 * so that the decoder's own score of a word outside the logged candidates can be rebuilt; and the tap ledger's four numbers ([TapLedger.summarize]): [lostIn], [lostPos], [lostLetter], [lostReason].
 */
class FixLog(val how: Int, val rank: Int, val lead: Float?, val cls: Int, val corrCls: Int, val dict: Int, val len: Int, val typedStatus: Int,
             val typedUses: Int, val typedFixes: Int, val asked: Int, val inTime: Int, val posture: Int,
             val gapTop: Float? = null, val gapTyped: Float? = null, val typedDict: Int = -1, val finalBand: Int = -1, val typedBand: Int = -1, val timeBand: Int = -1,
             val finalTouch: Float? = null, val finalLm: Float? = null, val lostIn: Int = -1, val lostPos: Int = -1, val lostLetter: Int = -1, val lostReason: Int = -1) {
    companion object { const val SIZE = 25 }
}

/** What the collector knows when it closes a word's record, besides the decision: the time since the commit, the lost touches of the word's window, the frequency rank of a word. */
class FixExtra(val commitToFixMs: Long, val lost: List<TapLedger.Lost>?, val rankOf: (String) -> Int)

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
    /** the main lexicon's frequency rank of a word (-1: not in it, or no lexicon yet); the multi-word text of a split has none */
    val defaultRank: (String) -> Int = { w ->
        try {
            val n = norm(w)
            if (n.isEmpty() || n.contains(' ')) -1 else dev.vibeboard.shadow.DecoderShadow.mainLexicon()?.rankOf(n) ?: -1
        } catch (_: Throwable) { -1 }
    }

    /**
     * Counter names (numbers only) for the loop that should learn a word no dictionary has: of the words the user fixed by hand (not a restored one) whose final word is in the main
     * dictionary (bit 1) not at all, `unknownword.fix_target` counts them; of those `unknownword.fix_target_generated` the decoder had as a candidate, `unknownword.fix_target_unseen` it did not and
     * no store of the user's knew (the gap a faster loop would close), `unknownword.fix_target_known_missed` it did not although a store of the user's knew it (the loop is broken: must stay near 0).
     */
    fun unknownWordCounters(f: FixLog): List<String> {
        if (f.how == RESTORED || (f.dict and 1) != 0) return emptyList()
        val kind = if (f.rank >= 0) "generated" else if ((f.dict and 2) != 0) "known_missed" else "unseen"
        return listOf("unknownword.fix_target", "unknownword.fix_target_" + kind)
    }

    /** the band of a frequency rank: round(4 * log2(rank + 1)); -1 for no rank */
    fun bandOfRank(rank: Int): Int = if (rank < 0) -1 else Math.round(4.0 * Math.log(rank + 1.0) / Math.log(2.0)).toInt()

    /** the band of a time since the commit: 0 under half a second, else 1 + floor(log2(seconds * 2)), at most 14; -1 unknown */
    fun timeBandOf(ms: Long): Int = if (ms < 0) -1 else if (ms < 500) 0 else minOf(14, 1 + (63 - java.lang.Long.numberOfLeadingZeros(ms / 500)))

    fun fill(typed: String?, committed: String?, finalWord: String?, outcome: TuningOutcome, how: Int, snap: FixSnap?, cascade: CascadeLog?, dictOf: (String) -> Int, extra: FixExtra? = null): FixLog? {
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
        // schema 52: the decision record
        val fh = if (rank >= 0) snap.ranked[rank] else null
        val top = snap.ranked.firstOrNull()
        val lit = snap.ranked.firstOrNull { it.isLiteral }
        val gapTop = if (fh == null || top == null) null else DualLog.round(fh.score - top.score)
        val gapTyped = if (fh == null || lit == null) null else DualLog.round(fh.score - lit.score)
        val typedDict = dictOf(typed) or (if (lit != null && lit.userWord) 2 else 0)
        val rankOf = extra?.rankOf
        val finalBand = if (rankOf == null) -1 else bandOfRank(rankOf(finalWord))
        val typedBand = if (rankOf == null) -1 else bandOfRank(rankOf(typed))
        val lostNums = if (extra?.lost == null) null else TapLedger.summarize(extra.lost, TapLedger.missingLetter(typed, finalWord))
        return FixLog(kind, rank, lead, EditClass.of(typed, finalWord, snap.near), EditClass.of(typed, committed, snap.near), dict, finalWord.count { it.isLetter() }.coerceAtMost(99),
            snap.typedStatus, snap.typedUses, snap.typedFixes, cascade?.asked ?: -1, cascade?.inTime ?: -1, snap.posture,
            gapTop, gapTyped, typedDict, finalBand, typedBand, if (extra == null) -1 else timeBandOf(extra.commitToFixMs),
            DualLog.round(fh?.touchLogLik), DualLog.round(fh?.lmLogProb),
            lostNums?.get(0) ?: -1, lostNums?.get(1) ?: -1, lostNums?.get(2) ?: -1, lostNums?.get(3) ?: -1)
    }
}
