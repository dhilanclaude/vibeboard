// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.collect.PredSlot
import dev.vibeboard.collect.RelativeScores
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.Cand
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PersonalPredictParams
import dev.vibeboard.engine.predict.ContextShape
import dev.vibeboard.engine.predict.ContextWords
import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.LogBuckets
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.Ranked
import dev.vibeboard.engine.predict.StripArranger
import dev.vibeboard.engine.predict.TableRanked
import dev.vibeboard.engine.predict.TokenLp
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.PredictResult
import dev.vibeboard.llm.TokenScore
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** What the controller needs from the keyboard and the model: the real one is [VbPredict], tests use fakes. */
interface PredictEnv {
    fun nowMs(): Long
    /** runs [r] on the main thread (the keyboard's UI thread) */
    fun postMain(r: Runnable)
    /** runs [r] on the main thread after [ms] milliseconds (model predictions only after a pause) */
    fun postMainDelayed(r: Runnable, ms: Long) { postMain(r) }
    /** the model is installed, the switch is on and the model is loaded */
    fun modelReady(): Boolean
    /** the pipeline for words that follow [lead] (" " or "", see [ContextWords.lead]) shown capitalised or not; null while its index is being built */
    fun predictor(lead: String, capitalize: Boolean): Predictor?
    /** one model request on the model's worker; [gather] runs there. Never blocks the caller. */
    fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit)
    /** what the personal predictions without the model need, or null (switch off, the store not usable in this field, no n-gram) */
    fun personalTable(): PersonalTable? = null
    /** runs the personal ranking off the main thread (one worker, in order); tests run it at once */
    fun runPersonal(job: Runnable) { job.run() }
    /** the form a lower-case word is shown in (the keyboard's capital rules), capitalised at a sentence start if [capitalize] */
    fun display(word: String, capitalize: Boolean): String = if (capitalize) word.replaceFirstChar { it.uppercaseChar() } else word
}

/** The personal store, its settings and the bundled n-gram, for [PersonalPredict.rankTable]. */
class PersonalTable(val store: PersonalModel, val params: PersonalPredictParams, val lm: LanguageModel, val lexicon: Lexicon?, val followers: AssetFollowers?)

/** Where the numbers go (the collect package in the keyboard). All calls are cheap and never throw. */
interface PredictSink {
    fun attachPred(eventId: Long, pred: PredEvent): Boolean
    fun attachCtx(eventId: Long, ctx: ModelCtx): Boolean
    fun tapPred(slot: Int): Boolean
    fun timing(stage: String, ms: Float, n: Int)
    /** a scorecard counter of the open field ([dev.vibeboard.collect.VbCollect.countArm]) */
    fun count(metric: String) {}
}

/** A strip of predictions that was just shown, and what is needed to replace it. */
class StripRequest(
    /** the object the strip shows (HeliBoard's own predictions) */
    val shown: SuggestedWords,
    /** the text before the cursor as the model should read it (see Truecase) */
    val text: String,
    /** the shift state asks for capitalised predictions (a sentence start) */
    val capitalize: Boolean,
    /** the offensive-word filter, null when the setting is off */
    val blocked: ((String) -> Boolean)?,
    /** true while nothing was typed since: no composing word and [shown] is still what the keyboard holds */
    val stillCurrent: () -> Boolean,
    /** puts new words on the strip (main thread) */
    val show: (SuggestedWords) -> Unit,
    /** the tuning event of these predictions (0: none) */
    val eventId: Long,
)

/**
 * Next-word predictions from the model on top of HeliBoard's own: HeliBoard's strip is shown at once ([onStripShown] is called after that); the model's
 * answer replaces it only if it is still the right moment:
 *  - it arrives within [maxAgeMs] of the request (the target is 120 ms, the arrival time is logged either way),
 *  - no touch went down since the request started, and no pointer is down now (a strip that changes under a finger causes wrong taps),
 *  - nothing was typed or changed since ([StripRequest.stillCurrent]).
 * Words HeliBoard already showed stay in their slot where possible ([StripArranger]); a result that equals the strip changes nothing (no flicker).
 * Every model call runs on the model's worker: this class runs on the main thread and in the worker's callbacks and never calls native code.
 */
class PredictController(private val env: PredictEnv, private val sink: PredictSink, val maxAgeMs: Long = MAX_AGE_MS,
                        /** model predictions only after this many ms without a touch, a key or a change (0: at once, as always; the switch vb_model_predict_pause) */
                        private val pauseMs: () -> Long = { 0L }) {
    private val seq = AtomicLong()
    private val touchEpoch = AtomicInteger()
    @Volatile private var pointersDown = 0
    @Volatile private var latest = 0L

    /** From the input view's dispatchTouchEvent (any touch on the keyboard or the strip): [action] is MotionEvent.getActionMasked, [pointerCount] its pointer count. */
    fun onTouch(action: Int, pointerCount: Int) {
        when (action) {
            ACTION_DOWN, ACTION_POINTER_DOWN -> { touchEpoch.incrementAndGet(); pointersDown = pointerCount }
            ACTION_UP, ACTION_CANCEL -> pointersDown = 0
            ACTION_POINTER_UP -> pointersDown = maxOf(0, pointerCount - 1)
            else -> pointersDown = pointerCount
        }
    }

    /** Something other than a touch changed the field (a key, a pick, a cursor move): the pending request is void. */
    fun invalidate() { latest = 0L }

    /**
     * True if a model request was made. Main thread, after the keyboard's own predictions were put on the strip. [modelAllowed]: the model's switch is on.
     * Whenever no model request is made, the personal predictions without the model may replace the strip ([personalWithoutModel]).
     */
    fun onStripShown(req: StripRequest, modelAllowed: Boolean = true): Boolean {
        val shown = req.shown
        if (!shown.isPrediction || shown is dev.vibeboard.start.StartSuggestions) return false
        val text = req.text
        if (text.isNotEmpty() && ContextWords.endsInWord(text)) return false   // a word is being typed or resumed: not a next-word prediction
        if (!modelAllowed || !env.modelReady()) { personalWithoutModel(req); return false }
        val shape = ContextShape.of(text, text.length < dev.vibeboard.glue.LlmGlueCore.READ_CHARS)
        if (shape.field == 0) {
            // no word before the cursor (the start of a field): the model has nothing to go on and is worse than the table (offline, casual text: top-1 2.7 % against 12.0 %).
            // No request, HeliBoard's strip stays; the event says so.
            sink.attachPred(req.eventId, PredEvent(ARRIVAL_SKIPPED_NO_CONTEXT, 0f, hbSlots(shown), -1))
            personalWithoutModel(req)
            return false
        }
        val lead = ContextWords.lead(text)
        val predictor = env.predictor(lead, req.capitalize) ?: run { personalWithoutModel(req); return false }
        val id = seq.incrementAndGet(); latest = id
        val pause = try { pauseMs() } catch (_: Throwable) { 0L }
        if (pause > 0) {
            // Model predictions only after a pause (switch vb_model_predict_pause, off by default). HeliBoard's strip is shown at once as always and stays; the model is
            // asked only when nothing was touched, typed or changed for [pause] ms after the strip appeared, and its answer then replaces the strip under the usual rule
            // ([deliver]). Otherwise the model does no work for this strip and the event says so (arrival 7).
            sink.attachPred(req.eventId, PredEvent(5, 0f, hbSlots(shown), -1))
            val epoch0 = touchEpoch.get()
            env.postMainDelayed(Runnable {
                try {
                    if (id != latest || epoch0 != touchEpoch.get() || pointersDown > 0 || !req.stillCurrent()) {
                        record(req, ARRIVAL_PAUSE_INTERRUPTED, 0f, hbSlots(shown)); sink.timing("predict_pause_skipped", 0f, 1)
                    } else { sink.timing("predict_pause_asked", pause.toFloat(), 1); askModel(req, id, predictor, shape) }
                } catch (_: Throwable) {
                }
            }, pause)
            return true
        }
        askModel(req, id, predictor, shape)
        return true
    }

    /** The model's request for the predictions of [req] (main thread; [id] = its sequence number): one job on the model's worker, then [deliver] on the main thread. */
    private fun askModel(req: StripRequest, id: Long, predictor: Predictor, shape: ContextShape) {
        val shown = req.shown
        val text = req.text
        val start = env.nowMs(); val epoch = touchEpoch.get()
        val hb = ArrayList<HbCand>(MAX_HB)
        for (i in 0 until minOf(shown.size, MAX_HB)) { val w = shown.getInfo(i); hb.add(HbCand(w.word, w.sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY)) }
        val before = slotWords(shown)
        // a provisional record: the event is kept (and says "no result") even if the user types on before the model answers
        sink.attachPred(req.eventId, PredEvent(5, 0f, hbSlots(shown), -1))
        var cands: List<Cand> = emptyList()
        val ctxWords = ContextWords.last(text)
        env.submit(text, { top -> predictor.gather(ctxWords, hb, top.map { TokenLp(it.id, it.logProb) }, req.blocked ?: NOT_BLOCKED).also { cands = it }.map { it.display } }) { outcome ->
            val ranked: List<Ranked>? = if (outcome is LlmOutcome.Done) {
                val r = outcome.value
                val c = r.context
                sink.attachCtx(req.eventId, ModelCtx(4, LogBuckets.tokens((c.tokens - c.prefixTokens).coerceAtLeast(0)), LogBuckets.words(c.words),
                    LogBuckets.warmth(c.fresh, c.restored || c.windowJump || c.windowReset), shape.field, shape.sentence))
                sink.timing("predict_context", r.msContext.toFloat(), c.tokensEvaluated)
                sink.timing("predict_gather", r.msTop.toFloat(), cands.size)
                sink.timing("predict_score", r.msScore.toFloat(), cands.size)
                // how the scoring was done: decodes, words answered from the native memo
                sink.timing("predict_decodes", r.msScore.toFloat(), r.score.decodes)
                if (r.score.memoHits > 0) sink.timing("predict_memo_hits", 0f, r.score.memoHits)
                predictor.rankByBucket(cands, DoubleArray(cands.size) { i -> r.score.words.getOrNull(i)?.logProb?.toDouble() ?: Double.NEGATIVE_INFINITY }, LogBuckets.words(c.words))   // the n-gram weight depends on how much text the model really had (as in the offline table)
            } else null
            env.postMain { deliver(req, id, start, epoch, before, ranked) }
        }
    }

    private fun deliver(req: StripRequest, id: Long, start: Long, epoch: Int, before: List<String?>, ranked: List<Ranked>?) {
        try {
            val ms = (env.nowMs() - start).toFloat()
            val rounded = Math.round(ms / 5f) * 5f
            if (ranked == null || ranked.isEmpty()) { record(req, 5, 0f, hbSlots(req.shown)); return }
            if (id != latest) { record(req, 4, rounded, hbSlots(req.shown)); return }
            if (ms > maxAgeMs) { record(req, 3, rounded, hbSlots(req.shown)); sink.timing("predict_late", ms, 1); return }
            if (epoch != touchEpoch.get() || pointersDown > 0 || !req.stillCurrent()) { record(req, 4, rounded, hbSlots(req.shown)); return }
            val arranged = StripArranger.arrange(before, ranked.map { it.display })
            val same = arranged.map { it?.lowercase() } == before.map { it?.lowercase() }
            val slots = arranged.map { w -> if (w == null) null else ranked.firstOrNull { it.display == w } }
            val best = slots.filterNotNull().maxOfOrNull { it.modelLp }
            val logSlots = slots.map { r -> r?.let { PredSlot(it.source, best?.let { b -> RelativeScores.round((it.modelLp - b).toFloat()) }, it.personalCode) } }
            if (same) { record(req, 2, rounded, logSlots); return }
            req.show(build(req.shown, arranged))
            record(req, 1, rounded, logSlots)
            sink.timing("predict_shown", ms, 1)
            sink.count("pred.model_shown")
        } catch (_: Throwable) {
        }
    }

    /**
     * The personal predictions when the model gives none (not installed, not loaded, switched off, no index yet, the start of a field): the n-gram ranks
     * HeliBoard's words, its own followers and the store's continuations with the store blended in ([PersonalPredict.rankTable]). The ranking runs on
     * its own worker ([PredictEnv.runPersonal]), never on the main thread; its cost goes to the timing log ([STAGE_PERSONAL], n = candidates scored).
     * The strip is replaced only when a word the store lifted is among the best three ([PersonalPredict.replacesStrip]) and, as for the model's answer,
     * only if it is still the right moment ([deliverPersonal]); until then, and otherwise, HeliBoard's strip stays. True if a ranking was started.
     */
    private fun personalWithoutModel(req: StripRequest): Boolean {
        try {
            val pt = env.personalTable() ?: return false
            val shown = req.shown
            val hb = ArrayList<HbCand>(MAX_HB)
            for (i in 0 until minOf(shown.size, MAX_HB)) { val w = shown.getInfo(i); hb.add(HbCand(w.word, w.sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY)) }
            val ctx = ContextWords.last(req.text)
            val before = slotWords(shown)
            val blocked = req.blocked ?: NOT_BLOCKED
            val id = seq.incrementAndGet(); latest = id
            val epoch = touchEpoch.get(); val start = env.nowMs()
            env.runPersonal {
                try {
                    val t0 = System.nanoTime()
                    val stats = IntArray(1)
                    val ranked = PersonalPredict.rankTable(ctx, hb, pt.followers, pt.lm, pt.lexicon, pt.store, pt.params, blocked, stats = stats)
                    val replace = PersonalPredict.replacesStrip(ranked)
                    sink.timing(STAGE_PERSONAL, (System.nanoTime() - t0) / 1e6f, stats[0])
                    if (replace) env.postMain { deliverPersonal(req, id, epoch, start, before, ranked) }
                } catch (_: Throwable) {
                }
            }
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    /** Main thread: the personal ranking is in; it replaces the strip under the same rule as the model's answer (nothing typed, touched or newer since). */
    private fun deliverPersonal(req: StripRequest, id: Long, epoch: Int, start: Long, before: List<String?>, ranked: List<TableRanked>) {
        try {
            if (id != latest || epoch != touchEpoch.get() || pointersDown > 0 || !req.stillCurrent()) return
            val shown = req.shown
            val words = ranked.map { r -> if (r.hbRank >= 0) shown.getWord(r.hbRank) else env.display(r.key, req.capitalize) }
            val arranged = StripArranger.arrange(before, words)
            if (arranged.map { it?.lowercase() } == before.map { it?.lowercase() }) return
            req.show(build(shown, arranged))
            // the log: shown (arrival 1), each slot with its source (history, table or personal store) and the store's factor code; no model scores
            val slots = arranged.map { w -> ranked.getOrNull(words.indexOf(w))?.let { r ->
                PredSlot(if (r.byStore || (r.hbRank < 0 && r.lifted)) 3 else if (r.hbRank >= 0 && shown.getInfo(r.hbRank).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY) 0 else 1, null, r.code) } }
            sink.attachPred(req.eventId, PredEvent(1, Math.round((env.nowMs() - start) / 5f) * 5f, slots, -1))
        } catch (_: Throwable) {
        }
    }

    private fun record(req: StripRequest, arrival: Int, ms: Float, slots: List<PredSlot?>) {
        sink.attachPred(req.eventId, PredEvent(arrival, ms, slots, -1))
    }

    /** The user picked [picked] from [shown]: the slot it was in, for the log. */
    fun onPick(shown: SuggestedWords?, picked: SuggestedWordInfo) {
        try {
            if (shown == null) return
            var i = shown.suggestedWordInfoList.indexOfFirst { it === picked }
            if (i < 0) i = shown.suggestedWordInfoList.indexOfFirst { it.word == picked.word }
            if (i in 0..2) sink.tapPred(LIST_TO_SLOT[i])
        } catch (_: Throwable) {
        }
    }

    private fun hbSlots(shown: SuggestedWords): List<PredSlot?> {
        val slots = arrayOfNulls<PredSlot>(3)
        for (i in 0 until minOf(3, shown.size)) slots[LIST_TO_SLOT[i]] = PredSlot(if (shown.getInfo(i).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY) 0 else 1, null)
        return slots.toList()
    }

    private fun build(shown: SuggestedWords, arranged: List<String?>): SuggestedWords {
        val infos = ArrayList<SuggestedWordInfo>(3)
        for (i in 0..2) {
            val slot = LIST_TO_SLOT[i]
            val w = arranged[slot] ?: continue
            val keep = shown.suggestedWordInfoList.firstOrNull { it.word.equals(w, ignoreCase = true) }
            infos.add(keep ?: SuggestedWordInfo(w, "", MODEL_SCORE - infos.size, SuggestedWordInfo.KIND_PREDICTION, Dictionary.DICTIONARY_USER_TYPED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE))
        }
        return SuggestedWords(infos, shown.rawSuggestions, null, false, false, false, shown.inputStyle, shown.sequenceNumber)
    }

    companion object {
        const val MAX_AGE_MS = 250L
        /** the timing-log stage of the personal ranking without the model (ms of the ranking on its worker, n = candidates scored) */
        const val STAGE_PERSONAL = "predict_personal_table"
        /** [PredEvent.arrival] of an event whose request was not made because there was no word of context */
        const val ARRIVAL_SKIPPED_NO_CONTEXT = 6
        /** [PredEvent.arrival] (schema 21): model predictions only after a pause, and a touch, a key or a change came before the pause was over: the model was not asked */
        const val ARRIVAL_PAUSE_INTERRUPTED = 7
        /** the pause of the switch vb_model_predict_pause (the model's answer then takes another ~100-165 ms on the phone) */
        const val PAUSE_MS = 350L
        const val TARGET_MS = 120L
        private const val MAX_HB = 10
        private const val MODEL_SCORE = 1_000_000
        private val NOT_BLOCKED: (String) -> Boolean = { false }
        /** list index of the strip's words (entry 0 is shown in the middle, 1 left, 2 right: SuggestionStripLayoutHelper.getPositionInSuggestionStrip) to the slot (0 left, 1 middle, 2 right) */
        val LIST_TO_SLOT = intArrayOf(1, 0, 2)
        // MotionEvent action codes (android.view.MotionEvent), repeated so that the controller is plain Kotlin
        const val ACTION_DOWN = 0
        const val ACTION_UP = 1
        const val ACTION_CANCEL = 3
        const val ACTION_POINTER_DOWN = 5
        const val ACTION_POINTER_UP = 6

        /** the words of [shown] by slot: left, middle, right (null = empty) */
        fun slotWords(shown: SuggestedWords): List<String?> {
            val s = arrayOfNulls<String>(3)
            for (i in 0 until minOf(3, shown.size)) s[LIST_TO_SLOT[i]] = shown.getWord(i)
            return s.toList()
        }
    }
}
