// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.Quiet
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.shadow.DualModel

/**
 * Next words of the two models on a sample (docs/engine-decoder.md, "Two models at once"). For a sampled share of the model's prediction requests (the coin of the other
 * shadow scoring) both models are asked the same question, the live model's first and the comparison model's after it, each at its lowest priority ([LlmEngine.nextWordsLow]:
 * only when nothing else waits, aborted by any other request): their best three whole words after the same text. When the user commits the next word, [onCommitted] counts whether it was
 * the top word and whether it was among the top three, for each model (counters `dual.pred.*`, numbers only; the words of a sample live in memory until that commit, a new text or a
 * field change; they are compared and forgotten, never written). This is the two models' own next words, not what the strip showed (which also mixes the keyboard's lexicon and n-gram).
 * Private fields and quiet mode: nothing is asked.
 *
 * A sample ends in at most one of `unused` (replaced by another request), `late` (committed before both answers were in), `n` (compared) or `dropped` (an answer failed while the
 * sample was still the current one; a field change counts nothing). An answer that arrives after its sample was voided (a commit, a new text, a field change) is not counted and the comparison model is not asked for it.
 */
object DualPredict {
    private class Sample(val key: Int) { var live: List<String>? = null; var cmp: List<String>? = null }
    private val lock = Any()
    private var sample: Sample? = null
    private var gen = 0L
    @Volatile @JvmField var liveEngineForTest: LlmEngine? = null

    /** a model request was made for [text] (what the live model reads); [sampled] is the coin. Any thread. */
    fun onRequest(text: String, live: LlmEngine?, sampled: Boolean) {
        if (live == null || !DualModel.on() || Quiet.on || !Keep.allowed()) return
        val key = text.hashCode()
        val g: Long; val s: Sample
        synchronized(lock) {
            if (sample?.key == key) return
            if (sample != null) VbCollect.countOnly("dual.pred.unused")
            sample = null; g = ++gen
            if (!sampled) return
            s = Sample(key); sample = s
        }
        VbCollect.countOnly("dual.pred.sampled")
        live.nextWordsLow(text, "", 3) { o ->
            val a = words(o)
            if (a == null) { drop(g, "dropped"); return@nextWordsLow }
            // the sample was voided meanwhile (a commit, a new text, a field change): it is already counted, and the comparison model is not asked
            if (!synchronized(lock) { if (g == gen) { s.live = a; true } else false }) return@nextWordsLow
            val cmp = DualModel.engine()
            if (cmp == null) { drop(g, "dropped"); return@nextWordsLow }
            cmp.nextWordsLow(text, "", 3) { o2 ->
                val b = words(o2)
                if (b == null) { drop(g, "dropped"); return@nextWordsLow }
                if (!synchronized(lock) { if (g == gen) { s.cmp = b; true } else false }) return@nextWordsLow
                VbCollect.countOnly("dual.pred.answered")
            }
        }
    }

    private fun words(o: LlmOutcome<dev.vibeboard.llm.NextWordsResult>): List<String>? =
        if (o is LlmOutcome.Done) o.value.words.map { it.word.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().take(3) else null

    /** the sample of generation [g] failed: counted only if it is still the current one (a voided sample has its count already) */
    private fun drop(g: Long, what: String) {
        val current = synchronized(lock) { if (g == gen) { sample = null; true } else false }
        if (current) VbCollect.countOnly("dual.pred.$what")
    }

    /** the user committed [word]: compared with the pending sample, if both answers are in. Any thread. */
    fun onCommitted(word: String) {
        val s = synchronized(lock) { val x = sample; sample = null; gen++; x } ?: return
        val a = s.live; val b = s.cmp
        if (a == null || b == null) { VbCollect.countOnly("dual.pred.late"); return }
        if (!Keep.allowed()) return
        val w = word.trim().lowercase()
        val l1 = a.firstOrNull() == w; val l3 = w in a
        val c1 = b.firstOrNull() == w; val c3 = w in b
        VbCollect.countOnly("dual.pred.n")
        if (l1) VbCollect.countOnly("dual.pred.live1"); if (l3) VbCollect.countOnly("dual.pred.live3")
        if (c1) VbCollect.countOnly("dual.pred.cmp1"); if (c3) VbCollect.countOnly("dual.pred.cmp3")
        if (l1 && !c1) VbCollect.countOnly("dual.pred.only_live1"); if (c1 && !l1) VbCollect.countOnly("dual.pred.only_cmp1")
        if (l3 && !c3) VbCollect.countOnly("dual.pred.only_live3"); if (c3 && !l3) VbCollect.countOnly("dual.pred.only_cmp3")
    }

    /** a field change, a cursor move, a send: the pending sample is void (not counted) */
    fun reset() { synchronized(lock) { sample = null; gen++ } }
}
