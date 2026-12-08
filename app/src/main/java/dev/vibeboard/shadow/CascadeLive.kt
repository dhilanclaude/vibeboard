// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.CascadeLog
import dev.vibeboard.collect.Timing
import dev.vibeboard.engine.decode.CascadeRule
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.glue.LlmGlue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The cascade in the live path: the on-device model as a second opinion where the decoder is unsure (rule: [CascadeRule]; defined and measured offline, see docs/engine-decoder.md section 16).
 *
 * Nothing here runs the model on the thread that types or computes suggestions, and nothing here stalls typing for longer than the wait budget:
 *  1. [evaluate] (called by [LiveDecoder.decide] on every suggestion computation of the composing word, handler thread) decides whether the decoder is unsure. If it is, and the model is
 *     loaded with a warm context ([LlmGlue.cascadeReady]), it looks for a [Ticket] of this exact typed word and candidate set: a finished one gives the model's decision; otherwise a ticket is
 *     made and noted as wanting a request ([pending]); the decoder's own decision stands for now.
 *  2. [submitPending] (main thread, right after the suggestions were shown; the typed word must not change within [DEBOUNCE_MS], see InputLogic) reads the text before the word from the
 *     connection's cache and queues the request on the model's one worker through the glue, which puts it in front of the shadow scoring that is still queued. The answer arrives on the
 *     worker, finishes the ticket and asks for the suggestions to be computed again ([refresh]), which now uses the model's decision.
 *  3. [beforeCommit] (main thread, the user pressed Space or a mark) uses a finished ticket at once, otherwise waits for it as long as [AdaptiveWait] plans from this device's recent
 *     answer times and the age of this request (the whole budget, default 60 ms, whenever the answer is not there; no wait only when the budget is 0 or the device has hardly ever answered within it, [AdaptiveWait.planAlways]; never longer than the budget), then lets the decoder's own
 *     decision stand; the late answer is not used for the text (the log still gets it).
 */
object CascadeLive {
    // codes of CascadeLog.status
    const val NOT_NEEDED = 0
    const val USED_READY = 1
    const val USED_WAITED = 2
    const val TIMED_OUT = 3
    const val UNAVAILABLE = 4
    // codes of CascadeLog.change
    const val SAME = 0
    const val OTHER = 1
    const val LITERAL = 2

    /**
     * The request is queued this long after the last suggestion computation of the word. 0 since p2-llmfast: at once. Keys on a phone come 100 to 300 ms
     * apart, so a delay shorter than that never saved a request (each key makes a new typed word and a new request anyway); it only moved the answer
     * 60 ms closer to the space (the model's answer came after the 40 ms wait on about a third of the unsure words).
     */
    const val DEBOUNCE_MS = 0L
    /** tests set 0: the request is queued at once, not after a delay on the main looper */
    @Volatile @JvmField var debounceMs = DEBOUNCE_MS

    /**
     * a word with fewer letters is not asked about at every word (a lone letter only where the decoder is unsure since rule version 23, CascadeRule.asks). 2 since rule version 8 (section "Short words" of docs/engine-decoder.md): two-letter words are a sixth of
     * what is typed and a large share of what goes wrong ("us" for "is", "bt" for "by"). One-letter words gained nothing measurable from the model on public text
     * (their candidates are few: the decoder with its short margin decides), so they are not asked about: every request at a word's first letter would be work
     * for nothing on most words. A request costs about one decode (whole-word scores need the row after the word: the context's next-token distribution alone
     * does not give them).
     */
    const val MIN_LETTERS = 2

    class Settings(val threshold: Double, val waitMs: Long)

    class Ticket(val key: String, val typed: String, val strings: List<String>,
                 /** the wait budget of the decision that made it: an answer within it after the commit counts as in time */
                 val waitMs: Long = 40L,
                 /** made by [shadowEvaluate] (decoder switch off): nothing waits for it and its answer never refreshes the suggestions */
                 val shadow: Boolean = false,
                 /** 0 the first request for this string, 1 the one repeat after a request that ended without an answer ([ticketFor]) */
                 val attempt: Int = 0) : dev.vibeboard.collect.ModelAnswer {
        @Volatile var lm: DoubleArray? = null
        @Volatile var finished = false
        /** where it was made ([dev.vibeboard.collect.Keep.ticket]): an answer to a private field's word teaches the adaptive wait nothing */
        val keepTicket = dev.vibeboard.collect.Keep.ticket()
        @Volatile var submitted = false
        @Volatile var modelMs = 0.0
        @Volatile var waitedMs = -1f
        @Volatile var timedOut = false
        /** what the adaptive wait planned at the commit (null: the answer was there, or no commit yet) and for how long (ms) */
        @Volatile var waitPlan: AdaptiveWait.Kind? = null
        @Volatile var plannedWaitMs = -1L
        /** a decision (a suggestion computation) used this ticket's scores */
        @Volatile var used = false
        /** the text before the word as the model read it; kept only while the decision inspector is on (memory only) */
        @Volatile var context: String? = null
        @Volatile var change = -1
        internal val latch = CountDownLatch(1)
        /** [now] (System.nanoTime() outside tests) of the ticket being made (the suggestion computation of the key that made this word and candidate set), of the request being queued, of the answer, and of the space or mark that committed the word (0: not yet) */
        val createdAt = now()
        @Volatile var submittedAt = 0L
        @Volatile var answeredAt = 0L
        @Volatile var committedAt = 0L
        // dev.vibeboard.collect.ModelAnswer: read when the word's log event is completed (memory only, the strings and scores never leave the device)
        override val answerStrings: List<String> get() = strings
        override val askedNs: Long get() = if (submitted && submittedAt != 0L) createdAt else 0L
        override val answeredNs: Long get() = if (lm != null) answeredAt else 0L
        override val committedNs: Long get() = committedAt
        override val budgetMs: Long get() = waitMs
        override val scores: DoubleArray? get() = lm
        // the comparison model (two models at once, [DualModel]): its request is made after the live answer; read when the word's event is completed
        @Volatile override var cmpStatus: Int = 0
        @Volatile override var cmpScores: DoubleArray? = null
        @Volatile override var cmpModelMs: Double = 0.0
        @Volatile override var liveProfile: dev.vibeboard.llm.ModelProfile? = null
        @Volatile override var cmpProfile: dev.vibeboard.llm.ModelProfile? = null
        override val liveModelMs: Double get() = modelMs
    }

    class Eval(val status: Int, val output: String?, val ticket: Ticket?)

    /** the clock of the tickets' times (ns); tests replace it */
    @Volatile @JvmField var clockNs: () -> Long = System::nanoTime
    fun now(): Long = clockNs()

    /** how [beforeCommit] waits for the answer: (the ticket's latch, the planned wait in ms) -> true when the answer came; tests replace it so that no test depends on the wall clock */
    @Volatile @JvmField var awaitAnswer: (CountDownLatch, Long) -> Boolean = { l, ms -> l.await(ms, TimeUnit.MILLISECONDS) }

    /** this device's recent answer times: how long a commit waits for an answer that is not there yet ([beforeCommit]) */
    @JvmField val answerTimes = AdaptiveWait()

    private val lock = Any()
    private val tickets = LinkedHashMap<String, Ticket>()
    /** the ticket of the word being typed that waits for its request to be queued (set on the handler thread, taken on the main thread) */
    @Volatile private var pending: Ticket? = null
    /** the ticket of the word being typed (the newest one) */
    @Volatile private var current: Ticket? = null

    /** set by InputLogic: asks for the suggestions of the composing word to be computed again (any thread) */
    @Volatile @JvmField var refresh: Runnable? = null
    /** the settings of the latest suggestion computation, for the shadow (which logs what the cascade would do whatever the switch says) */
    @Volatile @JvmField var thresholdNow: Double = CascadeRule.DEFAULT_THRESHOLD

    /** whether the decoder's latest decision for [typed] noted a ticket that has no request yet (main thread) */
    fun wantsRequest(typed: String): Boolean = pending?.let { it.typed == typed && !it.submitted } == true

    /** the decoder's margins of the decision the rule looks at: the live decoder's own ([LiveDecoder.MARGIN] / [LiveDecoder.MARGIN_NGRAM]; for a typed string outside the lexicon [unknownMarginFor]) */
    fun marginFor(ngram: Boolean) = if (ngram) LiveDecoder.MARGIN_NGRAM else LiveDecoder.MARGIN
    fun unknownMarginFor(ngram: Boolean) = if (ngram) LiveDecoder.UNKNOWN_MARGIN_NGRAM else LiveDecoder.MARGIN

    /**
     * The cascade's say for [typed] after the decoder decided ([r]): status NOT_NEEDED (the decoder is sure and [askEveryWord] is off or no model is ready), UNAVAILABLE
     * (unsure, no model or cold context or no answer), USED_READY / USED_WAITED (output = the mixture's decision, a lower-case string), or -1 while the answer is still on
     * its way (the decoder's decision stands; the commit waits for it at most the budget).
     */
    fun evaluate(typed: String, r: DecodeResult, ngram: Boolean, s: Settings): Eval {
        thresholdNow = s.threshold
        activeAt = System.currentTimeMillis()
        whyTyped = typed; whyAtDecision = LlmGlue.modelWhy()   // the reason, at the key that made this string, for the word's export record
        if (dev.vibeboard.personal.VbPersonal.isImported(typed)) { pending = null; return Eval(NOT_NEEDED, null, null) }   // vibeboard: a word the user imported is kept as typed (the decoder already decided so)
        val letters = typed.count { it.isLetter() }
        // every word (vb_model_every_word): the model is asked about every word of MIN_LETTERS letters or more, and its answer, when it is there in time, decides by the
        // mixture (CascadeRule.decide) exactly as for an unsure word; otherwise only where the decoder is unsure
        val unsure = letters >= MIN_LETTERS && CascadeRule.unsure(r, marginFor(ngram), LiveDecoder.APOSTROPHE_MARGIN, s.threshold, unknownMarginFor(ngram))
        // without a ready model a word the decoder is sure of stays NOT_NEEDED (log and text as without every-word asking)
        // vibeboard rule 23: a lone letter is asked about too, but only where the decoder is unsure (CascadeRule.ONE_LETTER_THRESHOLD), never for every word
        val unsureOne = letters == 1 && CascadeRule.unsure(r, marginFor(ngram), LiveDecoder.APOSTROPHE_MARGIN, CascadeRule.ONE_LETTER_THRESHOLD, unknownMarginFor(ngram))
        val sure = !CascadeRule.asks(letters, unsure, unsureOne, askEveryWord && LlmGlue.cascadeReady())
        if (sure) { pending = null; return Eval(NOT_NEEDED, null, null) }
        if (!LlmGlue.cascadeReady()) return Eval(UNAVAILABLE, null, null)
        val set = CascadeRule.candidateSet(r)
        val ticket = ticketFor(typed, set.map { it.text }, s.waitMs, false)
        current = ticket
        if (!ticket.finished) {
            if (!ticket.submitted) pending = ticket
            return Eval(-1, null, ticket)
        }
        val lm = ticket.lm ?: return Eval(UNAVAILABLE, null, ticket)
        val mp = dev.vibeboard.llm.ModelProfiles.active   // the weights fitted for the installed model (rule version 11)
        // the switch vb_learned_weights (off by default): the weights learned on the phone (dev.vibeboard.collect.VbLearner) once they have moved; else the catalog weights, or the user's custom ones (MixWeights; they win over the learned ones)
        val lw = dev.vibeboard.collect.VbLearner.liveWord(mp)
        // run-together words (vb_eager_split): a reading flagged Hypothesis.commonSplit needs this much less of the mixture's margin (touch nats)
        val eagerRelief = if (LiveDecoder.eagerSplit) dev.vibeboard.engine.decode.LiveParams.EAGER_SPLIT_MIX_RELIEF else 0.0
        val out = (if (lw == null) CascadeRule.decide(set, r.literal, lm, ngramWeight = dev.vibeboard.llm.MixWeights.ngram(mp), modelWeight = dev.vibeboard.llm.MixWeights.model(mp), margin = dev.vibeboard.llm.MixWeights.margin(CascadeRule.MIX_MARGIN), eagerRelief = eagerRelief)
            else CascadeRule.decide(set, r.literal, lm, ngramWeight = lw.ngram, modelWeight = lw.model, margin = lw.margin(dev.vibeboard.engine.learn.WordWeights.letters(r.literal), r.literalUnknown),
                userWeight = lw.user, shortMargins = lw.shortMargins(), eagerRelief = eagerRelief)) ?: return Eval(UNAVAILABLE, null, ticket)
        ticket.used = true
        ticket.change = when { out == r.output -> SAME; out == r.literal -> LITERAL; else -> OTHER }
        return Eval(if (ticket.waitedMs >= 0f) USED_WAITED else USED_READY, out, ticket)
    }

    private fun ticketFor(typed: String, strings: List<String>, waitMs: Long, shadow: Boolean): Ticket {
        val key = typed + "\u0001" + strings.joinToString("\u0001")
        synchronized(lock) {
            // a request that ended without an answer (replaced by a newer key's request, failed) is asked once more when the same string comes again (backspace, retype)
            val old = tickets[key]
            if (old != null && !(old.finished && old.lm == null && old.submittedAt != 0L && old.attempt < 1)) return old
            val t = Ticket(key, typed, strings, waitMs, shadow, (old?.attempt ?: -1) + 1)
            tickets[key] = t
            while (tickets.size > MAX_TICKETS) { val k = tickets.keys.first(); tickets.remove(k) }
            return t
        }
    }

    /**
     * Shadow of every-word asking, the decoder switch off (LiveDecoder.shadowAsk, suggestion thread): the model is asked about the decoder's top hypotheses and the
     * typed string of [typed] (at least [MIN_LETTERS] letters) exactly as a live decision would ask, and the answer is timed against the commit, but nothing waits
     * for it and nothing the user sees changes. Returns whether a ticket is there for the word.
     */
    fun shadowEvaluate(typed: String, r: DecodeResult, s: Settings): Boolean {
        if (typed.count { it.isLetter() } < MIN_LETTERS || r.ranked.size < 1 || !LlmGlue.cascadeReady()) { pending = null; return false }
        val ticket = ticketFor(typed, CascadeRule.candidateSet(r).map { it.text }, s.waitMs, true)
        current = ticket
        if (!ticket.finished && !ticket.submitted) pending = ticket
        return true
    }

    /**
     * Main thread, as the word [typed] is committed (live or shadow; the decoder's capture calls it): the commit time of its ticket, if the newest ticket is this word's;
     * that ticket is returned for the word's log event (read when the event is completed: was the model asked, was its answer there within the wait budget).
     */
    fun noteCommit(typed: String): Ticket? {
        val t = current?.takeIf { it.typed == typed } ?: return null
        if (t.committedAt == 0L) { t.committedAt = now(); shadowPlan(t) }
        return t
    }

    /**
     * Main thread, after the suggestions of the composing word [typed] were shown: queues the request of the word's ticket if it has none yet. [readContext] reads the text before the
     * composing word as the model should read it (null: cannot). Never blocks; the model runs on its own worker.
     */
    fun submitPending(typed: String, readContext: () -> String?) {
        val t = pending ?: return
        if (t.typed != typed || t.submitted) { return }
        pending = null
        submit(t, readContext())
    }

    private fun submit(t: Ticket, context: String?) {
        if (t.submitted) return
        t.submitted = true
        if (dev.vibeboard.inspect.DecisionInspector.on) t.context = context
        if (context == null) { finish(t, null, 0.0); return }
        Timing.record("cascade_call", 0f, t.strings.size)
        t.submittedAt = now()
        // with "Comma and period odds from the language model" the same answer carries the model's word-end odds of the typed string (docs section 134): kept for the key prior of this word slot, nothing is asked twice
        val slot = dev.vibeboard.engine.KeyPriors.slot()
        // (also with the switch off, for the shadow counters of docs section 135 (dev.vibeboard.collect.PunctShadow): the callback only keeps the numbers of the answer, nothing more is asked or computed)
        // (and for "Suggest emojis": how likely an emoji is after each string, docs section 143)
        val marks = dev.vibeboard.engine.KeyPriors.punctModel || dev.vibeboard.collect.PunctShadow.wanted()
        val emoji = dev.vibeboard.strip.EmojiWeights.modelWanted
        val ends: ((FloatArray) -> Unit)? = if (marks || emoji) { e ->
            if (emoji) dev.vibeboard.strip.EmojiWeights.afterStrings(context, t.strings, e)
            if (marks) dev.vibeboard.engine.ModelKeyPriors.wordEndArrived(slot, t.typed, t.strings, e)
        } else null
        LlmGlue.submitCascade(context, t.strings, ends) { scores, ms ->
            finish(t, scores, ms)
            // two models at once: the comparison model is asked the same question once the live model has answered (never before, never delaying a decision)
            if (scores != null) try { DualModel.afterLive(t, context) } catch (_: Throwable) {}
        }
    }

    private fun finish(t: Ticket, scores: DoubleArray?, ms: Double) {
        if (t.finished) return
        t.lm = scores; t.modelMs = ms
        val now = now()
        t.answeredAt = now
        t.finished = true
        t.latch.countDown()
        // the device's answer times for the adaptive wait: answered after T, or ended without an answer after d (all we know: T > d)
        if (t.submittedAt != 0L && dev.vibeboard.collect.Keep.allowed(t.keepTicket)) {
            val ms = (now - t.submittedAt) / 1e6f
            if (scores != null) answerTimes.answered(ms) else answerTimes.noAnswer(ms)
        }
        // the commit did not wait (the rule expected the answer too late) but it came within the longest wait: what skipping cost
        if (scores != null && t.waitPlan == AdaptiveWait.Kind.SKIP && t.committedAt != 0L && now - t.committedAt <= t.waitMs * 1_000_000L)
            Timing.record(if (t.shadow) "cascade_wait_shadow_skip_lost" else "cascade_wait_skip_lost", (now - t.committedAt) / 1e6f, 1)
        if (scores != null) {
            Timing.record("cascade_model", ms.toFloat(), t.strings.size)
            // request queued -> answer: the queue (another request running) plus the model's own time
            if (t.submittedAt != 0L) Timing.record("cascade_turnaround", (now - t.submittedAt) / 1e6f, t.strings.size)
            // the word was committed before the answer came: how long after the space (whether the wait budget covered it or not)
            val c = t.committedAt
            if (c != 0L) Timing.record("cascade_answer_after_end", (now - c) / 1e6f, 1)
        }
        if (!t.timedOut && !t.shadow && current === t) try { refresh?.run() } catch (_: Throwable) {}
    }

    /**
     * Every-word asking (the setting vb_model_every_word, set by Suggest before each decision): when true, [evaluate] treats every word of at least [MIN_LETTERS]
     * letters like an unsure one while a model is ready (request at the key, the mixture decides when the answer is there, the commit waits at most the budget),
     * and with the decoder switch off LiveDecoder.shadowAsk makes the same request in shadow ([shadowEvaluate]). False: only unsure words (live) and nothing in shadow.
     */
    @Volatile @JvmField var askEveryWord = false

    /**
     * The model's scores for exactly this typed word and candidate strings (one per string, -infinity where it could not score one), null while there
     * is no answer (not asked, still on its way, superseded or failed). Any thread, never blocks.
     */
    fun scoresFor(typed: String, strings: List<String>): DoubleArray? =
        synchronized(lock) { tickets[typed + "\u0001" + strings.joinToString("\u0001")] }?.takeIf { it.finished }?.lm

    /** when [evaluate] last ran (the cascade is switched on and the decoder asks it): the context prefetch only works for a cascade in use */
    @Volatile private var activeAt = 0L
    /** the last text a prefetch was asked for (one per word start) */
    @Volatile private var prefetched: String? = null
    /** the reason ([dev.vibeboard.glue.ModelWhy]) the model was or was not in play at the latest decision, and for which string */
    @Volatile private var whyTyped = ""
    @Volatile private var whyAtDecision = dev.vibeboard.glue.ModelWhy.UNKNOWN
    /** the reason for [typed]'s latest decision (the commit's own, when no decision was made for it) */
    fun whyOf(typed: String): Int = if (whyTyped == typed) whyAtDecision else dev.vibeboard.glue.ModelWhy.UNKNOWN

    /**
     * Main thread, after the suggestions of the composing word [typed] were shown. At the first letter of a word, while the cascade is in use (or every-word asking is on) and the
     * model installed (an unloaded model is woken: this is also what warms a cold field), asks the model to evaluate the text before the word now ([readContext], as [submitPending] reads it), so that a question at the end of
     * the word only has to decode its candidates. The prefetch is the model's lowest-priority job and is dropped by nothing it could delay; with
     * next-word predictions on, the prediction after the space has usually evaluated the same text already and the prefetch costs no decode.
     */
    fun maybePrefetch(typed: String, readContext: () -> String?) {
        if (typed.length != 1 || prefetchOff) return
        if (!(askEveryWord || System.currentTimeMillis() - activeAt <= PREFETCH_ACTIVE_MS) || !LlmGlue.canWake()) return   // an unloaded or cold model is woken here, not skipped (it used to need cascadeReady, which a cold field never had)
        val c = readContext() ?: return
        if (c == prefetched && LlmGlue.cascadeReady()) return   // the same text again only if the model is not warm for it (after a pause or an unload)
        if (dev.vibeboard.engine.ModelKeyPriors.alreadyAsked(c)) return   // the table request of this word slot reads the same text (a prefetch would replace it while it waits)
        prefetched = c
        LlmGlue.prefetchContext(c)
    }

    /** tests and the benchmark: no prefetch */
    @Volatile @JvmField var prefetchOff = false
    private const val PREFETCH_ACTIVE_MS = 120_000L

    /**
     * Main thread, a space or mark commits the composing word [typed]. A finished answer is used at once; one that is still on its way is waited for as [answerTimes] plans:
     * not at all, a few ms, or at most [waitMs] (the only place where typing can wait for the model); then the decoder's own decision stands. Timing entries:
     * cascade_wait_skipped (ms = the request's age), cascade_wait_taken / _nohistory / _grace (ms = the wait; n = 1 if the answer came within it), cascade_wait_skip_lost. Returns whether the suggestions must be computed again (an answer is there that no decision used yet).
     */
    fun beforeCommit(typed: String, waitMs: Long, readContext: () -> String?): Boolean {
        val t = current ?: return false
        if (t.typed != typed) return false
        t.committedAt = now()
        if (!t.submitted) { pending = null; submit(t, readContext()) }
        if (t.finished) {
            // the answer was there before the word ended: by how much (the margin the speed work is about)
            if (t.lm != null && t.answeredAt != 0L) Timing.record("cascade_answer_before_end", (t.committedAt - t.answeredAt) / 1e6f, 1)
            return t.lm != null && !t.used
        }
        // the adaptive wait: from how long ago this exact request was queued and this device's recent answer times (AdaptiveWait)
        val age = if (t.submittedAt != 0L) ((t.committedAt - t.submittedAt) / 1e6f).coerceAtLeast(0f) else 0f
        val plan = answerTimes.planAlways(age, waitMs)
        t.plannedWaitMs = plan.waitMs
        t.waitPlan = plan.kind
        if (plan.waitMs <= 0L) {
            // not plausibly in time: no wait at all; the answer still comes for the shadow log
            t.waitedMs = 0f
            t.timedOut = true
            Timing.record("cascade_wait_skipped", age, 1)
            recordMiss(t, age)
            return false
        }
        val t0 = System.nanoTime()
        val ok = try { awaitAnswer(t.latch, plan.waitMs) } catch (_: InterruptedException) { false }
        val w = (System.nanoTime() - t0) / 1e6f
        t.waitedMs = w
        Timing.record(when (plan.kind) {
            AdaptiveWait.Kind.NO_HISTORY -> "cascade_wait_nohistory"
            AdaptiveWait.Kind.GRACE -> "cascade_wait_grace"
            else -> "cascade_wait_taken"
        }, w, if (ok) 1 else 0)   // n = 1: the answer came within the wait
        if (!ok) { t.timedOut = true; recordMiss(t, if (t.submittedAt != 0L) ((now() - t.submittedAt) / 1e6f).coerceAtLeast(0f) else 0f); return false }
        return t.lm != null
    }

    /**
     * A live decision's wait ran out (or was skipped) with no answer: why, as a count of one of a fixed set of names (numbers only, no text): `cascade_miss_<state>`, ms = the request's age,
     * n = 1. The state is what the model's worker was doing at that moment ([dev.vibeboard.llm.LlmEngine.workState]: control, decision, context, predict, shadow, low, queued, idle,
     * loading, no_model, unloaded, unavailable), or `not_submitted` when the request had not been queued at all. A running "decision" may be this request itself, slow, or an older key's.
     */
    private fun recordMiss(t: Ticket, ageMs: Float) {
        if (t.shadow || !dev.vibeboard.collect.Keep.allowed(t.keepTicket)) return
        val why = if (!t.submitted) "not_submitted" else try { LlmGlue.workState() } catch (_: Throwable) { "unknown" }
        Timing.record("cascade_miss_$why", ageMs, 1)
    }

    /**
     * The shadow of the adaptive wait (decoder switch off: nothing waits), at the commit of a shadow ticket whose answer is not there: what [beforeCommit]
     * would plan. Timing "cascade_wait_shadow_skip" (ms = the request's age) or "cascade_wait_shadow_wait" (ms = the planned wait).
     */
    private fun shadowPlan(t: Ticket) {
        if (!t.shadow || t.finished || t.waitPlan != null) return
        val age = if (t.submittedAt != 0L) ((t.committedAt - t.submittedAt) / 1e6f).coerceAtLeast(0f) else 0f
        val plan = answerTimes.planAlways(age, t.waitMs)
        t.waitPlan = plan.kind; t.plannedWaitMs = plan.waitMs
        if (plan.waitMs <= 0L) Timing.record("cascade_wait_shadow_skip", age, 1) else Timing.record("cascade_wait_shadow_wait", plan.waitMs.toFloat(), 1)
    }

    /**
     * What to log for the word [typed] just committed (live decisions): the cascade's final status and the model's change; records the timing stages that count how often the model was
     * not needed, ready, waited for, timed out, or unavailable (numbers only). [lastStatus]/[lastTicket]: what the latest decision said ([evaluate]).
     */
    fun finalLog(lastStatus: Int, ticket: Ticket?, change: Int): CascadeLog {
        var status = lastStatus
        var wait: Float? = null
        if (status == -1 || (ticket != null && !ticket.used && status in listOf(USED_READY, USED_WAITED))) status = TIMED_OUT
        if (ticket != null) {
            if (ticket.waitedMs >= 0f) wait = ticket.waitedMs
            if (status == USED_READY && ticket.waitedMs >= 0f) status = USED_WAITED
        }
        when (status) {
            NOT_NEEDED -> Timing.record("cascade_not_needed", 0f, 1)
            USED_READY -> Timing.record("cascade_ready", 0f, 1)
            USED_WAITED -> Timing.record("cascade_waited", wait ?: 0f, 1)
            TIMED_OUT -> { Timing.record("cascade_timeout", wait ?: 0f, 1); try { DualModel.noteLiveLate() } catch (_: Throwable) {} }
            else -> Timing.record("cascade_unavailable", 0f, 1)
        }
        val used = status == USED_READY || status == USED_WAITED
        return CascadeLog(status = status, change = if (used) change else -1, waitMs = if (status == USED_WAITED || status == TIMED_OUT) wait else null)
    }

    /**
     * A word was committed (main thread, [LlmGlue.onCommit], after the word's own log record took its ticket): the text before the cursor has changed, so every answer in
     * the tickets was read for text that is no longer the one before the next word. The same string typed again later (a short word, a typo repeated) asks again.
     * The newest ticket stays as [current] for the word's own record; answers that arrive late for it are still logged.
     */
    fun wordCommitted() { synchronized(lock) { tickets.clear() }; pending = null }

    /** the decision inspector dropped what it holds: the tickets forget the text the model read (memory only) */
    fun forgetContexts() { synchronized(lock) { for (t in tickets.values) t.context = null } }

    /** a field change: the tickets go; the device's answer times stay (they describe the device, not the field) */
    fun reset() { synchronized(lock) { tickets.clear() }; pending = null; current = null; prefetched = null; whyTyped = "" }

    /** tests: also forget the answer times and use the real clock */
    fun resetForTest() { reset(); answerTimes.reset(); clockNs = System::nanoTime; awaitAnswer = { l, ms -> l.await(ms, TimeUnit.MILLISECONDS) } }

    private const val MAX_TICKETS = 6
}
