// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.LogBuckets
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.TokenLp
import dev.vibeboard.llm.LlmOutcome

/**
 * Does the previous message as the model's context help? A shadow comparison with numbers only (nothing the user sees changes, no text is kept):
 * for a sampled share of the prediction requests made while a previous message is in memory (the same coin as the other shadow scoring, one in
 * `vb_shadow_sample_every`), the model's next-word suggestions are computed twice at its lowest priority ([PredictEnv.submitLow]: only when nothing
 * else waits, never loads the model, any other request cancels it; a cancelled or failed one is counted and dropped): with the previous message in
 * front of the text and without it. When the user then commits the next word, [onCommitted] counts whether it was the top suggestion and whether it was
 * among the top three, with and without, split by where the word stands in the message and by whether the previous message ended with sentence
 * punctuation. Counters `prevmsg.*` (docs/vibeboard-collect-schema.md). The words of a sample live in memory until that commit, a new text or a field
 * change; they are compared and forgotten, never written. The previous message itself exists only where [MessageMemory] allows it (not in private fields).
 * All calls on the main thread.
 */
class PrevMessageShadow(private val env: PredictEnv, private val sink: PredictSink) {
    private class Sample(val key: Int, val position: Int, val punct: Boolean) {
        var with: List<String>? = null
        var without: List<String>? = null
    }
    private var gen = 0L
    private var sample: Sample? = null

    /**
     * A model request was made for [req] (it has a previous message in [StripRequest.prefix]); [predictor], the context words [ctx] and the keyboard's own
     * words are those of the live request. A request for the same text as the pending sample (another strip update at the same place) keeps it.
     */
    @Synchronized fun onRequest(req: StripRequest, predictor: Predictor, ctx: List<String>) {
        val key = req.text.hashCode() * 31 + req.prefix.hashCode()
        if (sample?.key == key) return
        if (sample != null) sink.countPrev("unused")   // the next word was not committed at that place (typed over, edited, a new request)
        sample = null; val g = ++gen
        if (req.prefix.isEmpty() || !env.shadowSampled()) return
        val s = Sample(key, position(req.text, req.whole), endsWithMark(req.prefix))
        sample = s
        sink.countPrev("sampled")
        val hb = ArrayList<HbCand>(MAX_HB)
        for (i in 0 until minOf(req.shown.size, MAX_HB)) { val w = req.shown.getInfo(i); hb.add(HbCand(w.word, w.sourceDict.mDictType == helium314.keyboard.latin.dictionary.Dictionary.TYPE_USER_HISTORY)) }
        val blocked = req.blocked ?: { _: String -> false }
        top3(req.prefix + req.text, predictor, ctx, hb, blocked, "with") { w1 ->
            if (!current(g)) return@top3
            if (w1 == null) { sample = null; sink.countPrev("dropped"); return@top3 }
            s.with = w1
            top3(req.text, predictor, ctx, hb, blocked, "without") { w2 ->
                if (!current(g)) return@top3
                if (w2 == null) { sample = null; sink.countPrev("dropped"); return@top3 }
                s.without = w2
                sink.countPrev("answered")
            }
        }
    }

    @Synchronized private fun current(g: Long) = g == gen && sample != null

    /** The user committed [word] (the keyboard's final form of it): compared with the pending sample, if both answers are in. */
    @Synchronized fun onCommitted(word: String) {
        val s = sample ?: return
        sample = null; gen++
        val a = s.with; val b = s.without
        if (a == null || b == null) { sink.countPrev("late"); return }   // committed before the model's low-priority answers came
        val w = word.lowercase()
        val w1 = a.firstOrNull() == w; val w3 = w in a
        val o1 = b.firstOrNull() == w; val o3 = w in b
        for (cell in listOf("all", "pos" + s.position, if (s.punct) "punct" else "nopunct")) {
            val p = "$cell."
            sink.countPrev(p + "n")
            if (w1) sink.countPrev(p + "w1"); if (w3) sink.countPrev(p + "w3")
            if (o1) sink.countPrev(p + "o1"); if (o3) sink.countPrev(p + "o3")
            if (w1 && !o1) sink.countPrev(p + "b1"); if (o1 && !w1) sink.countPrev(p + "c1")   // top-1: only with / only without
            if (w3 && !o3) sink.countPrev(p + "b3"); if (o3 && !w3) sink.countPrev(p + "c3")
        }
    }

    /** a field change, a cursor move, a send: the pending sample is void (not counted) */
    @Synchronized fun reset() { sample = null; gen++ }

    private fun top3(text: String, predictor: Predictor, ctx: List<String>, hb: List<HbCand>, blocked: (String) -> Boolean, stage: String, done: (List<String>?) -> Unit) {
        var cands: List<dev.vibeboard.engine.predict.Cand> = emptyList()
        env.submitLow(text, { top -> predictor.gather(ctx, hb, top.map { TokenLp(it.id, it.logProb) }, blocked).also { cands = it }.map { it.display } }) { outcome ->
            var words: List<String>? = null
            if (outcome is LlmOutcome.Done) {
                val r = outcome.value
                sink.timing("prevmsg_$stage", (r.msContext + r.msTop + r.msScore).toFloat(), cands.size)
                words = predictor.rankByBucket(cands, DoubleArray(cands.size) { i -> r.score.words.getOrNull(i)?.logProb?.toDouble() ?: Double.NEGATIVE_INFINITY },
                    LogBuckets.words(r.context.words)).take(3).map { it.display.lowercase() }
            }
            env.postMain { done(words) }
        }
    }

    companion object {
        private const val MAX_HB = 10
        /** 2: the second word of the message, 3: the third, 4: the fourth or later (the first word is not asked of the model) */
        fun position(text: String, whole: Boolean): Int {
            if (!whole) return 4
            var n = 0; var i = 0
            while (i < text.length) {
                if (text[i].isLetterOrDigit()) {
                    n++
                    while (i < text.length && (text[i].isLetterOrDigit() || ((text[i] == '\'' || text[i] == '’') && i + 1 < text.length && text[i + 1].isLetter()))) i++
                } else i++
            }
            return (n + 1).coerceIn(2, 4)
        }
        /** the previous message (the last of [prefix], each followed by a line break) ended with sentence punctuation */
        fun endsWithMark(prefix: String): Boolean = prefix.trimEnd().lastOrNull()?.let { it in ".!?…。！？" } == true
    }
}
