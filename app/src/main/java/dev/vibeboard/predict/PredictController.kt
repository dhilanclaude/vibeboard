// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.collect.PredSlot
import dev.vibeboard.collect.RelativeScores
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.Boundary
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.Cand
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PersonalPredictParams
import dev.vibeboard.engine.predict.PersonalState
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
    /** the model is installed, the switch is on and the model is loaded */
    fun modelReady(): Boolean
    /** the pipeline for words that follow [lead] (" " or "", see [ContextWords.lead]) shown capitalized or not; null while its index is being built */
    fun predictor(lead: String, capitalize: Boolean): Predictor?
    /** one model request on the model's worker; [gather] runs there. Never blocks the caller. */
    fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit)
    /** the model's next-token distribution at [text] for the key targets only (dev.vibeboard.engine.ModelKeyPriors), no strip result; default: nothing */
    fun submitKeyTable(text: String) {}
    /** what the personal predictions without the model need, or null (switch off, the store not usable in this field, no n-gram) */
    fun personalTable(): PersonalTable? = null
    /**
     * At a sentence, line or field start: the same with the store only where it is usable (null store: the n-gram's sentence starts alone), so that empty
     * slots of the strip can be filled; null when the personal predictions are switched off or the n-gram is not ready.
     */
    fun startTable(): PersonalTable? = personalTable()
    /** runs the personal ranking off the main thread (one worker, in order); tests run it at once */
    fun runPersonal(job: Runnable) { job.run() }
    /** the form a lower-case word is shown in (the keyboard's capital rules), capitalized at a sentence start if [capitalize] */
    fun display(word: String, capitalize: Boolean): String = if (capitalize) word.replaceFirstChar { it.uppercaseChar() } else word
    /** the shadow comparison of the previous message draws this request (one in vb_shadow_sample_every; [PrevMessageShadow]); default never */
    fun shadowSampled(): Boolean = false
    /** two models at once: the model was asked for the next word after [text] (a sampled share is put to both models, see [DualPredict]); default nothing */
    fun dualRequest(text: String) {}
    /** one model request at the lowest priority (only when nothing else waits, never loads the model); the default has no model */
    fun submitLow(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { done(LlmOutcome.NoModel) }
    /** the model's answer was handled (shown or not): a picture of the keyboard's own that waits for it is drawn now ([StripHold]); default nothing */
    fun released() {}
    /** the starters shipped with the app (the n-gram's best sentence starts, best first) when the real tables are not ready; null: none (switched off, not English, no asset). Main thread, quick. */
    fun shippedStarters(): List<String>? = null
    /**
     * A model pass ran without (all of) the user's personal store ([state] BUSY: a write held it, LOADING: it is not read from its file yet) and the strip it
     * would have replaced shows the user's words, which stay. True: [r] will be run (any thread, at least once, within about a second) when asking again is
     * worth it; false: nothing is to be waited for (the store is not coming), and the pass is drawn as it is. The default asks again at once.
     */
    fun whenPersonalMayBeBack(state: PersonalState, tries: Int, r: Runnable): Boolean { r.run(); return true }
}

/** The personal store, its settings and the bundled n-gram, for [PersonalPredict.rankTable]. */
class PersonalTable(val store: PersonalModel?, val params: PersonalPredictParams, val lm: LanguageModel, val lexicon: Lexicon?, val followers: AssetFollowers?)

/** Where the numbers go (the collect package in the keyboard). All calls are cheap and never throw. */
interface PredictSink {
    fun attachPred(eventId: Long, pred: PredEvent): Boolean
    fun attachCtx(eventId: Long, ctx: ModelCtx): Boolean
    fun tapPred(slot: Int): Boolean
    fun timing(stage: String, ms: Float, n: Int)
    /** a scorecard counter of the open field ([dev.vibeboard.collect.VbCollect.countArm]) */
    fun count(metric: String) {}
    /** a counter `prevmsg.<name>` of the previous-message shadow comparison ([PrevMessageShadow]; numbers only) */
    fun countPrev(name: String) {}
    /** the decision inspector's Suggestions page is open: the stages below report what they ranked (numbers stay in memory, nothing is stored) */
    fun inspectOn(): Boolean = false
    /** starter words were drawn in an empty field: [source] 1 the shipped list, 2 the ranking over the n-gram tables (once per process is enough: [StartTiming]) */
    fun startsShown(source: Int) {}
    /**
     * A stage of the strip at this position decided ([stage] "model" or "personal"): [outcome] what became of its answer (shown, same as the strip, late,
     * touched, newer request, no answer), [ms] after the request, [ranked] / [table] its full ranking, [arranged] the slots it put on the strip (null: none).
     */
    fun inspect(stage: String, outcome: String, ms: Float, ranked: List<Ranked>?, table: List<TableRanked>?, arranged: List<String?>?) {}
}

/** A strip of predictions that was just shown, and what is needed to replace it. */
class StripRequest(
    /** the object the strip shows (HeliBoard's own predictions) */
    val shown: SuggestedWords,
    /** the text before the cursor as the model should read it (see Truecase) */
    val text: String,
    /** the TEXT asks for a capital where the next word goes (a sentence start with automatic capitalization on), decided from the text and the setting, never from Shift or Caps Lock (they only set the case of the words shown, see VbTyping.predictionsInCase) */
    val capitalize: Boolean,
    /** the offensive-word filter, null when the setting is off */
    val blocked: ((String) -> Boolean)?,
    /** true while nothing was typed since: no composing word and [shown] is still what the keyboard holds */
    val stillCurrent: () -> Boolean,
    /** puts new words on the strip (main thread) */
    val show: (SuggestedWords) -> Unit,
    /** the tuning event of these predictions (0: none) */
    val eventId: Long,
    /** [text] starts where the field starts (it is shorter than what was read) */
    val whole: Boolean = text.length < dev.vibeboard.glue.LlmGlueCore.READ_CHARS,
    /**
     * Text the model reads before [text]: the previous message(s) of this field, each followed by a line break (see [MessageMemory]); empty when there
     * are none. Only the model reads it; the store and the n-gram never do.
     */
    val prefix: String = "",
    /** which message of the field this is ([MessageMemory.epoch]; 0: unknown): the per-message counters of the previous-message comparison */
    /**
     * The strip was neutral (empty or punctuation: HeliBoard had nothing to offer here): the ranking may fill it from the sentence starts of the table even where no sentence
     * boundary stands (after a sign, a mark, in the middle of a line); dev.vibeboard.strip.NeverEmpty
     */
    val neutral: Boolean = false,
    /** Backspace is held and its finger is the one that is down: a strip refreshed under a held Backspace is shown though a finger is down (no key is under that finger to mistap) */
    val held: Boolean = false,
    val messageId: Long = 0L,
) {
    /** the same request for another strip object (the start-suggestions hint counts as an empty strip) */
    fun withShown(s: SuggestedWords) = StripRequest(s, text, capitalize, blocked, stillCurrent, show, eventId, whole, prefix, neutral, held, messageId)
}

/** A strip of next-word predictions made here: in an empty field the start suggestions do not take its place (dev.vibeboard.start.VbStart.apply). */
class PredictedWords(infos: List<SuggestedWordInfo>, raw: List<SuggestedWordInfo>?, style: helium314.keyboard.latin.InputStyle, seq: Int,
                     /** the stage that made it ("model", "personal") and the source code of each word in list order (0 history, 1 table, 2 model, 3 store; -1 unknown) */
                     val stage: String = "model", val sourceCodes: IntArray = IntArray(0)) :
    SuggestedWords(infos, raw, null, false, false, false, style, seq)

/**
 * Next-word predictions from the model on top of HeliBoard's own: HeliBoard's strip is shown at once ([onStripShown] is called after that); the model's
 * answer replaces it only if it is still the right moment:
 *  - it arrives within [maxAgeMs] of the request (the target is 120 ms, the arrival time is logged either way),
 *  - no touch went down since the request started, and no pointer is down now (a strip that changes under a finger causes wrong taps),
 *  - nothing was typed or changed since ([StripRequest.stillCurrent]).
 * Words HeliBoard already showed stay in their slot where possible ([StripArranger]); a result that equals the strip changes nothing (no flicker).
 * Every model call runs on the model's worker: this class runs on the main thread and in the worker's callbacks and never calls native code.
 */
class PredictController(private val env: PredictEnv, private val sink: PredictSink, val maxAgeMs: Long = MAX_AGE_MS) {
    private val seq = AtomicLong()
    private val touchEpoch = AtomicInteger()
    @Volatile private var pointersDown = 0
    @Volatile private var latest = 0L
    /** the shadow comparison of the previous message as the model's context (see [PrevMessageShadow]) */
    val shadow = PrevMessageShadow(env, sink)
    private var lastMessageId = 0L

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
    fun onStripShown(req0: StripRequest, modelAllowed: Boolean = true): Boolean {
        val cpu0 = dev.vibeboard.collect.Cpu.begin()
        try { return stripShown(req0, modelAllowed) } finally { dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.LLM_GLUE_PREDICT, cpu0) }
    }

    private fun stripShown(req0: StripRequest, modelAllowed: Boolean): Boolean {
        val s0 = req0.shown
        if (!s0.isPrediction) return false
        // an empty field: the user's own start suggestions stay; the hint to set some (none set) gives way to predictions, as an empty strip
        if (s0 is dev.vibeboard.start.StartSuggestions && !s0.isHint) return false
        val req = if (s0 is dev.vibeboard.start.StartSuggestions) req0.withShown(SuggestedWords(ArrayList(), null, null, false, false, false,
            helium314.keyboard.latin.InputStyle.BEGINNING_OF_SENTENCE_PREDICTION, s0.sequenceNumber)) else req0
        val shown = req.shown
        val text = req.text
        if (text.isNotEmpty() && ContextWords.endsInWord(text)) return false   // a word is being typed or resumed: not a next-word prediction
        // the context of the store and the n-gram: the last words, or at a sentence, line or field start the word before the boundary and its marker
        // (the n-gram then reads its sentence start, the store its starts); at a message start the word before is the previous message's last word
        val at = Boundary.at(text, req.whole)
        val ctx0 = if (at != null && at.type == Boundary.FIELD && req.prefix.isNotEmpty()) Boundary.At(Boundary.FIELD, Boundary.at(req.prefix, false)?.before).context()
            else at?.context() ?: ContextWords.last(text)
        // a neutral strip with no plain word before the cursor (after "/", "//", a mark): the sentence starts of the table are the fallback, as at a sentence start
        val ctx = if (req.neutral && ctx0.isEmpty()) listOf(Boundary.marker(Boundary.SENTENCE)) else ctx0
        val atStart = at != null || req.neutral
        if (at != null) sink.count("pred.start_" + START_NAMES[at.type]) else if (req.neutral) sink.count("pred.neutral_fill")
        if (!modelAllowed || !env.modelReady()) { personalWithoutModel(req, ctx, atStart); return false }
        val shape = ContextShape.of(text, req.whole)
        if (shape.field == 0) {
            // no word before the cursor (the start of a field): the model is worse than the table there (offline, casual text: top-1 2.7 % against 12.0 %), and
            // still with the previous message as its context (IRC message starts: hit@1 8.4 % against the table's 10.4 %, hit@3 equal; docs/engine-decoder.md
            // section 44). No request; the table's sentence starts and the store's field starts fill the strip; the event says so. The previous message is
            // the model's context from the message's second word on.
            sink.attachPred(req.eventId, PredEvent(ARRIVAL_SKIPPED_NO_CONTEXT, 0f, hbSlots(shown), -1))
            personalWithoutModel(req, ctx, atStart)
            // the key targets still read the model at the first word of the field (its letter table; nothing reaches the strip)
            env.submitKeyTable(req.prefix + text)
            return false
        }
        val modelText = req.prefix + text
        val lead = ContextWords.lead(modelText)
        // The model reads Truecased text, in which the word after a sentence end, a line break or at the field start is capitalized: there it scores (and its
        // index maps) the capitalized forms. What the strip shows follows the keyboard's own capitalization (req.capitalize, i.e. the user's settings):
        // with auto-capitalization off a sentence start is shown in lower case, a word with a learned capital keeps it (see [shownForm]).
        val modelCap = req.capitalize || at != null
        val predictor = env.predictor(lead, modelCap) ?: run { personalWithoutModel(req, ctx, atStart); return false }
        val id = seq.incrementAndGet(); latest = id
        if (req.prefix.isNotEmpty()) sink.count("pred.prev_message")
        // per message: how often a previous message was available at all (messages in which the model was asked at least once)
        if (req.messageId != 0L && req.messageId != lastMessageId) { lastMessageId = req.messageId; sink.countPrev("msgs"); if (req.prefix.isNotEmpty()) sink.countPrev("msgs_with_prev") }
        askModel(req, id, predictor, shape, ctx, modelText, if (modelCap && !req.capitalize) START_LOWER else 0)
        if (!dev.vibeboard.collect.Quiet.on) shadow.onRequest(req, predictor, ctx)   // the previous-message comparison is measuring only
        if (!dev.vibeboard.collect.Quiet.on) env.dualRequest(modelText)   // so is the comparison of the two models
        return true
    }

    /** the form a word the model scored capitalized is shown in when the keyboard does not capitalize now: the keyboard's own form of the lower-case word */
    private fun shownForm(display: String, flags: Int): String = if (flags and START_LOWER != 0) env.display(display.lowercase(), false) else display

    /** The model's request for the predictions of [req] (main thread; [id] = its sequence number): one job on the model's worker, then [deliver] on the main thread. */
    private fun askModel(req: StripRequest, id: Long, predictor: Predictor, shape: ContextShape, ctxWords: List<String>, text: String, flags: Int, tries: Int = 0, epoch0: Int = -1) {
        val shown = req.shown
        val start = env.nowMs(); val epoch = if (epoch0 >= 0) epoch0 else touchEpoch.get()   // a repeated request keeps the touch count of the first: a touch since then still voids it
        val hb = ArrayList<HbCand>(MAX_HB)
        for (i in 0 until minOf(shown.size, MAX_HB)) { val w = shown.getInfo(i); hb.add(HbCand(w.word, w.sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY)) }
        val before = slotWords(shown)
        // a provisional record: the event is kept (and says "no result") even if the user types on before the model answers
        sink.attachPred(req.eventId, PredEvent(5, 0f, hbSlots(shown), -1))
        var cands: List<Cand> = emptyList()
        var evidence = PersonalState.READY   // what the personal store could give this request (set by the gather on the worker, read by its callback after it)
        var waited = false
        if (tries == 0 && ctxWords.isNotEmpty() && Boundary.endsAtBoundary(ctxWords)) sink.timing(if (req.prefix.isNotEmpty()) STAGE_PREV_MESSAGE else STAGE_START, 0f, 1)
        env.submit(text, { top -> predictor.gatherStated(ctxWords, hb, top.map { TokenLp(it.id, it.logProb) }, req.blocked ?: NOT_BLOCKED).also { cands = it.cands; evidence = it.personal; waited = it.waited }.cands.map { it.display } }) { outcome ->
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
                predictor.rankByBucket(cands, DoubleArray(cands.size) { i -> r.score.words.getOrNull(i)?.logProb?.toDouble() ?: Double.NEGATIVE_INFINITY }, LogBuckets.words(c.words), RANK_ALL, shape.sentence)   // the n-gram weight depends on how much text the model really had (as in the offline table); the user's share on how far the sentence has come
                    .let { rk -> if (flags == 0) rk else rk.map { x -> x.withDisplay(shownForm(x.display, flags)) } }
            } else null
            val ev = evidence; val w = waited
            env.postMain { deliver(req, id, start, epoch, before, ranked, if (Boundary.endsAtBoundary(ctxWords)) ctxWords else null, ev, w, tries) {
                // asked again: the same request (the strip is the same one), a new number, the touch count of the first
                askModel(req, seq.incrementAndGet().also { latest = it }, predictor, shape, ctxWords, text, flags, tries + 1, epoch)
            } }
        }
    }

    /** numbers only: what the personal store could give a model pass that has an answer ([PersonalState]), once per pass; repeated passes count as passes */
    private fun countEvidence(state: PersonalState, waited: Boolean, tries: Int) {
        sink.count("pred.evidence_" + state.name.lowercase())
        if (waited && state == PersonalState.READY) sink.count("pred.evidence_waited")
        if (tries > 0 && state == PersonalState.READY) sink.count("pred.hold_retry_informed")
    }

    /**
     * The words of the strip that carry the user's evidence, by slot (left, middle, right; false = empty or a word the keyboard's dictionaries or the model put
     * there): a word from HeliBoard's user history, or in a strip made by the model or the store stage a word of the history or the store.
     */
    private fun personalSlots(shown: SuggestedWords): BooleanArray {
        val p = BooleanArray(3)
        for (i in 0 until minOf(3, shown.size)) {
            val own = shown.getInfo(i).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY ||
                (shown is PredictedWords && shown.sourceCodes.getOrElse(i) { -1 }.let { it == 0 || it == 3 })
            p[LIST_TO_SLOT[i]] = own
        }
        return p
    }

    /**
     * Main thread: the model's answer is in. [startCtx]: the request was at a sentence, line or field start (its context); there, when the model gives
     * nothing or is late and nothing happened since, the table's starts fill the strip instead ([personalWithoutModel]), since the keyboard's own strip
     * has little or nothing there.
     */
    private fun deliver(req: StripRequest, id: Long, start: Long, epoch: Int, before: List<String?>, ranked: List<Ranked>?, startCtx: List<String>? = null,
                        evidence: PersonalState = PersonalState.READY, waited: Boolean = false, tries: Int = 0, again: () -> Unit = {}) {
        try {
            val ms = (env.nowMs() - start).toFloat()
            val rounded = Math.round(ms / 5f) * 5f
            val quiet = id == latest && epoch == touchEpoch.get() && (pointersDown == 0 || req.held) && req.stillCurrent()
            if (ranked != null && ranked.isNotEmpty()) { noteAnswer(ms); countEvidence(evidence, waited, tries) }
            val ins = sink.inspectOn()
            if (ranked == null || ranked.isEmpty()) {
                record(req, 5, 0f, hbSlots(req.shown))
                if (ins) sink.inspect("model", "no answer", ms, null, null, null)
                if (startCtx != null && quiet) { sink.timing(STAGE_START_FALLBACK, ms, 1); personalWithoutModel(req, startCtx, true) }
                return
            }
            if (id != latest) { record(req, 4, rounded, hbSlots(req.shown)); if (ins) sink.inspect("model", "not shown: a newer request", ms, ranked, null, null); return }
            if (ms > maxAgeMs) {
                record(req, 3, rounded, hbSlots(req.shown)); sink.timing("predict_late", ms, 1)
                if (ins) sink.inspect("model", "not shown: late (over ${maxAgeMs} ms)", ms, ranked, null, null)
                if (startCtx != null && quiet) { sink.timing(STAGE_START_FALLBACK, ms, 1); personalWithoutModel(req, startCtx, true) }
                return
            }
            if (epoch != touchEpoch.get() || (pointersDown > 0 && !req.held) || !req.stillCurrent()) {
                record(req, 4, rounded, hbSlots(req.shown))
                if (ins) sink.inspect("model", if (!req.stillCurrent()) "not shown: typed or changed since" else "not shown: a touch since the request", ms, ranked, null, null)
                return
            }
            var order = ranked.map { it.display }
            if (evidence.transient) {
                // This pass ranked without (all of) the user's store: a write held it, or it is not read from its file yet. The words that the user's evidence put on the
                // strip (HeliBoard's history, the store's own words of an earlier pass) stay in their slots; the pass is repeated when the store may be back, and only if
                // it still is not, its words fill what is left free. A less informed pass never takes a personalized slot.
                val own = personalSlots(req.shown)
                val pinned = before.filterIndexed { i, w -> w != null && own[i] }.filterNotNull()
                if (pinned.isNotEmpty()) {
                    val plain = StripArranger.arrange(before, order)
                    if (pinned.any { p -> plain.none { it.equals(p, ignoreCase = true) } }) sink.count("pred.hold_kept")
                    if (tries < MAX_RETRIES) {
                        val done = java.util.concurrent.atomic.AtomicBoolean()
                        val retry = Runnable { if (done.compareAndSet(false, true)) env.postMain { if (id == latest && epoch == touchEpoch.get() && req.stillCurrent()) again() } }
                        if (env.whenPersonalMayBeBack(evidence, tries, retry)) {
                            sink.count("pred.hold_retry")
                            record(req, 2, rounded, hbSlots(req.shown))
                            if (ins) sink.inspect("model", "held: the personal store is ${evidence.name.lowercase()} (try ${tries + 1}), the strip stays", ms, ranked, null, before)
                            return
                        }
                    }
                    sink.count("pred.hold_final")
                    order = pinned + order.filter { w -> pinned.none { it.equals(w, ignoreCase = true) } }
                }
            }
            val arranged = StripArranger.arrange(before, order)
            val same = arranged.map { it?.lowercase() } == before.map { it?.lowercase() }
            val slots = arranged.map { w -> if (w == null) null else ranked.firstOrNull { it.display == w } }
            val best = slots.filterNotNull().maxOfOrNull { it.modelLp }
            val logSlots = slots.map { r -> r?.let { PredSlot(it.source, best?.takeIf { _ -> it.modelLp.isFinite() }?.let { b -> RelativeScores.round((it.modelLp - b).toFloat()) }, it.personalCode) } }
            if (same) { record(req, 2, rounded, logSlots); if (ins) sink.inspect("model", "same words as the strip: not redrawn", ms, ranked, null, arranged); return }
            req.show(build(req.shown, arranged, "model", slots.map { it?.source ?: -1 }))
            if (ins) sink.inspect("model", "shown", ms, ranked, null, arranged)
            record(req, 1, rounded, logSlots)
            sink.timing("predict_shown", ms, 1)
            sink.count("pred.model_shown")
        } catch (_: Throwable) {
        } finally {
            env.released()
        }
    }

    /**
     * The personal predictions when the model gives none (not installed, not loaded, switched off, no index yet, the start of a field): the n-gram ranks
     * HeliBoard's words, its own followers and the store's continuations with the store blended in ([PersonalPredict.rankTable]). The ranking runs on
     * its own worker ([PredictEnv.runPersonal]), never on the main thread; its cost goes to the timing log ([STAGE_PERSONAL], n = candidates scored).
     * The strip is replaced only when a word the store lifted is among the best three ([PersonalPredict.replacesStrip]) and, as for the model's answer,
     * only if it is still the right moment ([deliverPersonal]); until then, and otherwise, HeliBoard's strip stays. At a sentence, line or field start
     * ([atStart]) the ranking also runs without a usable store ([PredictEnv.startTable]: the n-gram's sentence starts) and fills the strip's empty slots
     * with its best words even when the store lifted nothing (HeliBoard's own words keep their slots). True if a ranking was started.
     */
    private fun personalWithoutModel(req: StripRequest, ctx: List<String>, atStart: Boolean): Boolean {
        try {
            val pt = (if (atStart) env.startTable() else env.personalTable()) ?: run { if (atStart) { sink.count("pred.start_no_table"); return shippedStarts(req) }; return false }
            val shown = req.shown
            val hb = ArrayList<HbCand>(MAX_HB)
            for (i in 0 until minOf(shown.size, MAX_HB)) { val w = shown.getInfo(i); hb.add(HbCand(w.word, w.sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY)) }
            val before = slotWords(shown)
            // at a start the keyboard's own words stay only when they come from the user's history (its dictionary has no useful sentence starts): empty
            // slots and dictionary words give way to the table's best
            val histSlots = BooleanArray(3)
            for (i in 0 until minOf(3, shown.size)) histSlots[LIST_TO_SLOT[i]] = shown.getInfo(i).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY
            val fillable = atStart && (0..2).any { before[it] == null || !histSlots[it] }
            val blocked = req.blocked ?: NOT_BLOCKED
            val id = seq.incrementAndGet(); latest = id
            val epoch = touchEpoch.get(); val start = env.nowMs()
            env.runPersonal {
                try {
                    val t0 = System.nanoTime()
                    val stats = IntArray(1)
                    var ranked0 = PersonalPredict.rankTable(ctx, hb, pt.followers, pt.lm, pt.lexicon, pt.store, pt.params, blocked, stats = stats)
                    // a neutral strip whose words the table does not know as a context (names, a language it has no n-gram for): the sentence starts are the fallback, as after a sign
                    if (ranked0.isEmpty() && req.neutral && !Boundary.endsAtBoundary(ctx)) ranked0 = PersonalPredict.rankTable(listOf(Boundary.marker(Boundary.SENTENCE)), hb, pt.followers, pt.lm, pt.lexicon, pt.store, pt.params, blocked, stats = stats)
                    val ranked = ranked0
                    val replace = PersonalPredict.replacesStrip(ranked)
                    sink.timing(STAGE_PERSONAL, (System.nanoTime() - t0) / 1e6f, stats[0])
                    if (replace || (fillable && ranked.any { it.hbRank < 0 })) env.postMain { deliverPersonal(req, id, epoch, start, before, ranked, fillOnly = !replace, keep = histSlots, atStart = atStart) }
                    else if (atStart || sink.inspectOn()) env.postMain { if (atStart) sink.count(if (!fillable) "pred.start_full" else "pred.start_nothing"); if (sink.inspectOn()) sink.inspect("personal", "kept the keyboard's strip: no word the store lifted is among the best three", (env.nowMs() - start).toFloat(), null, ranked, null) }
                } catch (_: Throwable) {
                }
            }
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    /**
     * At a sentence, line or field start while the n-gram tables are not ready (the first field after the process started): the starters shipped with the app fill the slots the keyboard's own
     * strip leaves empty ([ShippedStarters]), under the same rule as the table's own words ([deliverPersonal] with fillOnly: history words stay, nothing is drawn if nothing changes). True if started.
     */
    private fun shippedStarts(req: StripRequest): Boolean {
        val words = env.shippedStarters() ?: return false
        if (words.isEmpty()) return false
        val shown = req.shown
        val before = slotWords(shown)
        val histSlots = BooleanArray(3)
        for (i in 0 until minOf(3, shown.size)) histSlots[LIST_TO_SLOT[i]] = shown.getInfo(i).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY
        if (!(0..2).any { before[it] == null || !histSlots[it] }) return false
        val id = seq.incrementAndGet(); latest = id
        val epoch = touchEpoch.get(); val start = env.nowMs()
        val ranked = words.take(SHIPPED_TAKE).mapIndexed { i, w -> TableRanked(w, -i.toDouble(), 0.0, false, false, -1, 0) }
        sink.count("pred.start_shipped")
        env.postMain { deliverPersonal(req, id, epoch, start, before, ranked, fillOnly = true, keep = histSlots, atStart = true, shipped = true) }
        return true
    }

    /**
     * Main thread: the personal ranking is in; it replaces the strip under the same rule as the model's answer (nothing typed, touched or newer since).
     * [fillOnly]: the store lifted nothing (a sentence, line or field start): the words of the slots in [keep] (the user's history) stay, the ranking fills
     * the others.
     */
    private fun deliverPersonal(req: StripRequest, id: Long, epoch: Int, start: Long, before: List<String?>, ranked: List<TableRanked>, fillOnly: Boolean = false,
                                keep: BooleanArray = BooleanArray(3) { true }, atStart: Boolean = false, shipped: Boolean = false) {
        try {
            if (id != latest || epoch != touchEpoch.get() || (pointersDown > 0 && !req.held) || !req.stillCurrent()) {
                if (sink.inspectOn()) sink.inspect("personal", "not shown: " + when { id != latest -> "a newer request"; !req.stillCurrent() -> "typed or changed since"; else -> "a touch since the request" }, (env.nowMs() - start).toFloat(), null, ranked, null)
                // at a start, why the table's words were not shown (numbers only): a newer request, a touch, a finger down, the strip changed meanwhile
                if (atStart) sink.count("pred.start_void_" + when { id != latest -> "newer"; epoch != touchEpoch.get() -> "touch"; pointersDown > 0 -> "down"; else -> "changed" })
                return
            }
            val shown = req.shown
            val own = ranked.map { r -> if (r.hbRank >= 0) shown.getWord(r.hbRank) else env.display(r.key, req.capitalize) }
            val words = if (!fillOnly) own else {
                val kept = before.filterIndexed { i, w -> w != null && keep[i] }.filterNotNull()
                kept + own.filter { w -> kept.none { it.equals(w, ignoreCase = true) } }
            }
            val arranged = StripArranger.arrange(before, words)
            val pms = (env.nowMs() - start).toFloat()
            if (arranged.map { it?.lowercase() } == before.map { it?.lowercase() }) { if (sink.inspectOn()) sink.inspect("personal", "same words as the strip: not redrawn", pms, null, ranked, arranged); return }
            // the log: shown (arrival 1), each slot with its source (history, table or personal store) and the store's factor code; no model scores
            val slots = arranged.map { w -> ranked.getOrNull(own.indexOfFirst { it.equals(w, ignoreCase = true) })?.let { r ->
                PredSlot(if (r.byStore || (r.hbRank < 0 && r.lifted)) 3 else if (r.hbRank >= 0 && shown.getInfo(r.hbRank).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY) 0 else 1, null, r.code) }
                ?: if (w != null) shown.suggestedWordInfoList.firstOrNull { it.word.equals(w, ignoreCase = true) }?.let { PredSlot(if (it.sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY) 0 else 1, null) } else null }
            req.show(build(shown, arranged, "personal", slots.map { it?.source ?: -1 }))
            if (atStart) sink.startsShown(if (shipped) 1 else 2)
            if (sink.inspectOn()) sink.inspect("personal", "shown", pms, null, ranked, arranged)
            if (fillOnly) sink.count("pred.start_filled")
            sink.attachPred(req.eventId, PredEvent(1, Math.round((env.nowMs() - start) / 5f) * 5f, slots, -1))
        } catch (_: Throwable) {
        }
    }

    private fun record(req: StripRequest, arrival: Int, ms: Float, slots: List<PredSlot?>) {
        sink.attachPred(req.eventId, PredEvent(arrival, ms, slots, -1))
    }

    private val answerMs = LongArray(16)
    private var answers = 0
    @Volatile private var lastAnswerAt = 0L
    private fun noteAnswer(ms: Float) { synchronized(answerMs) { answerMs[answers % answerMs.size] = ms.toLong(); answers++ }; lastAnswerAt = env.nowMs() }

    /**
     * How long the keyboard's own next-word strip may wait for the model's answer, so that the strip is drawn once instead of twice (0: draw at once).
     * Only when the model is known to be warm and quick: at least [HOLD_MIN_ANSWERS] answers, the last within [HOLD_WARM_MS], and 3 of 4 of the recent
     * ones within [HOLD_MAX_MS] - [HOLD_SLACK_MS]; then the 75th percentile of the recent answer times plus [HOLD_SLACK_MS]. Main thread.
     */
    fun holdMs(): Long {
        if (env.nowMs() - lastAnswerAt > HOLD_WARM_MS) return 0
        val s = synchronized(answerMs) { if (answers < HOLD_MIN_ANSWERS) return 0; answerMs.copyOf(minOf(answers, answerMs.size)) }
        s.sort()
        val p75 = s[minOf(s.size - 1, s.size * 3 / 4)]
        return if (p75 + HOLD_SLACK_MS > HOLD_MAX_MS) 0 else p75 + HOLD_SLACK_MS
    }

    /** The user picked [picked] from [shown]: the slot it was in, for the log. */
    fun onPick(shown: SuggestedWords?, picked: SuggestedWordInfo) {
        try {
            if (shown == null) return
            var i = shown.suggestedWordInfoList.indexOfFirst { it === picked }
            if (i < 0) i = shown.suggestedWordInfoList.indexOfFirst { it.word == picked.word }
            if (i in 0..2) {
                sink.tapPred(LIST_TO_SLOT[i])
                // predictions taken by source (numbers only): the stage that made the strip knows each word's source; the keyboard's own strip its dictionary
                if (shown.isPrediction) sink.count("pred.take_" + if (shown is PredictedWords) TAKE_NAMES.getOrElse(shown.sourceCodes.getOrElse(i) { -1 }) { "other" }
                    else if (shown.getInfo(i).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY) "hist" else "dict")
            }
        } catch (_: Throwable) {
        }
    }

    private fun hbSlots(shown: SuggestedWords): List<PredSlot?> {
        val slots = arrayOfNulls<PredSlot>(3)
        for (i in 0 until minOf(3, shown.size)) slots[LIST_TO_SLOT[i]] = PredSlot(if (shown.getInfo(i).sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY) 0 else 1, null)
        return slots.toList()
    }

    /** the strip of [arranged] (slots left, middle, right) made by [stage]; [slotSources] the source code of each slot (see [PredictedWords.sourceCodes]) */
    private fun build(shown: SuggestedWords, arranged: List<String?>, stage: String, slotSources: List<Int>): SuggestedWords {
        val infos = ArrayList<SuggestedWordInfo>(3)
        val codes = ArrayList<Int>(3)
        for (i in 0..2) {
            val slot = LIST_TO_SLOT[i]
            val w = arranged[slot] ?: continue
            codes.add(slotSources.getOrNull(slot) ?: -1)
            val keep = shown.suggestedWordInfoList.firstOrNull { it.word.equals(w, ignoreCase = true) }
            infos.add(keep ?: SuggestedWordInfo(w, "", MODEL_SCORE - infos.size, SuggestedWordInfo.KIND_PREDICTION, Dictionary.DICTIONARY_USER_TYPED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE))
        }
        return PredictedWords(infos, shown.rawSuggestions, shown.inputStyle, shown.sequenceNumber, stage, codes.toIntArray())
    }

    companion object {
        const val MAX_AGE_MS = 250L
        /** how often a pass that ranked without the personal store is repeated before its words may fill free slots ([PredictEnv.whenPersonalMayBeBack]) */
        const val MAX_RETRIES = 2
        /** how many of the shipped starters are offered to the strip (it takes three; the others stand in when a history word keeps a slot) */
        const val SHIPPED_TAKE = 6
        /** the hold of the keyboard's own strip while a warm model answers ([holdMs]) */
        const val HOLD_MAX_MS = 120L
        const val HOLD_SLACK_MS = 15L
        const val HOLD_MIN_ANSWERS = 4
        const val HOLD_WARM_MS = 60_000L
        /** the ranking is kept whole (the inspector lists it; the strip takes the best three) */
        const val RANK_ALL = 40
        /** counter names of the sources of a taken prediction ([PredictedWords.sourceCodes]) */
        val TAKE_NAMES = arrayOf("hist", "table", "model", "store")
        /** the timing-log stage of the personal ranking without the model (ms of the ranking on its worker, n = candidates scored) */
        const val STAGE_PERSONAL = "predict_personal_table"
        /** [PredEvent.arrival] of an event whose request was not made because there was no word of context */
        const val ARRIVAL_SKIPPED_NO_CONTEXT = 6
        // (arrival 7, "model predictions only after a pause", schema 21, is no longer produced: that switch was removed)
        /** timing-log stages counting the model requests at a sentence, line or field start (n = 1 each), without and with the previous message as context */
        const val STAGE_START = "predict_start"
        const val STAGE_PREV_MESSAGE = "predict_prev_message"
        /** the model gave nothing or was late at a start: the table's starts were asked instead (ms = time since the request) */
        const val STAGE_START_FALLBACK = "predict_start_fallback"
        /** counter names of the boundary kinds ([Boundary] types) */
        private val START_NAMES = arrayOf("sentence", "line", "field")
        /** [askModel] flag: the model scored capitalized forms that the strip shows in the keyboard's lower-case form */
        private const val START_LOWER = 1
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
