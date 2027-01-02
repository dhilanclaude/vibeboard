// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.inspect

import dev.vibeboard.engine.decode.CascadeRule
import dev.vibeboard.engine.decode.DecisionBreakdown
import dev.vibeboard.engine.decode.DecisionBreakdown.ModelState
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.DecoderParams
import dev.vibeboard.engine.decode.Hypothesis
import dev.vibeboard.engine.decode.JoinResult
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.WordEval
import dev.vibeboard.engine.personal.PersonalLm
import dev.vibeboard.glue.LlmGlue
import dev.vibeboard.shadow.CascadeLive
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.LiveState
import dev.vibeboard.shadow.LiveWhy
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The decision inspector (setting `vb_decision_inspector`, a debug setting, off by default; docs/engine-decoder.md, section "The decision inspector"): the numbers
 * of the word decision, on the phone, at the moment something looks wrong.
 *
 * With the setting off nothing here runs: [on] is false, every hook returns at its first line, nothing is held. With it on, a hook in [LiveDecoder.decide] keeps the
 * decision's own objects for the composing word (the decoder's result, the taps' arrays, the model's ticket: references, no copy, no arithmetic); the breakdown is
 * computed only when the panel draws it, from those objects ([DecisionBreakdown]). The last [HISTORY] decided words of the field are kept. Everything is held in
 * memory only: never stored, exported, logged or put in the editor trace; dropped when the field changes ([fieldChanged]), when the setting is turned off, and in
 * a private field exactly as in any other (nothing outlives the field). Password fields and every field where the keyboard's machinery is off: not available.
 */
object DecisionInspector {
    const val PREF = "vb_decision_inspector"
    const val DEFAULT = false
    const val HISTORY = 10
    const val EVALS_KEPT = 3
    const val MAX_EVAL_LETTERS = 24

    /** who decided what is typed: the word decoder, or HeliBoard's own corrector (the decoder only looked, or the field's rules left it to HeliBoard) */
    const val DECODER = 0
    const val HELIBOARD = 1

    /** the setting, read at every field start and when it changes (VbCollect.readConfig) */
    @Volatile @JvmField var on = false
    /** how many hooks did work for the inspector (tests: with the setting off this stays 0) */
    @Volatile @JvmField var work = 0L

    /** The weights the mixture used and where they came from. */
    class MixInfo(val ngram: Double, val model: Double, val user: Double, val margin: Double, val shorts: DoubleArray, val source: String, val marginCustom: Boolean = false)

    /** One evaluated string: the decoder's numbers (computed off the main thread) and the model's whole-word score (asked at low priority; arrives later). */
    class EvalRow(val text: String) {
        @Volatile var eval: WordEval? = null
        @Volatile var known: Hypothesis? = null
        @Volatile var why: String? = null
        @Volatile var modelState = ModelState.PENDING
        @Volatile var model = Double.NaN
        @Volatile var modelMs = Double.NaN
        @Volatile var done = false
    }

    /** What one decision left behind (references only). [r] null: the decoder made no reading of this word ([why] says why). */
    class Snap(val typed: String, val r: DecodeResult?, val xs: DoubleArray, val ys: DoubleArray, val context: List<String>, val st: LiveState?,
               val userWords: Lexicon?, val params: DecoderParams?, val ticket: CascadeLive.Ticket?, val mixtureUsed: Boolean, val mix: MixInfo?,
               val modelWhy: Int, corrector0: Int, val why: Int, val ruleVersion: Int, val ngram: Boolean) {
        /** the edits of the one-word readings over the taps (spelling channel or thumb), by reading; empty when none were computed */
        var edits: Map<String, List<dev.vibeboard.engine.decode.SpellEdit>> = emptyMap()
        /** the model could be asked when this word was decided */
        val modelReady: Boolean get() = modelWhy == dev.vibeboard.glue.ModelWhy.READY
        /** why the model is not in play for this word now: the live word asks the engine again (the model may have loaded since the letter before), a committed one keeps its moment */
        fun whyNow(): Int = if (committed || modelWhy == dev.vibeboard.glue.ModelWhy.UNKNOWN) modelWhy else LlmGlue.modelWhy()
        @Volatile var finalOut: String? = null
        @Volatile var committed = false
        @Volatile var corrector = corrector0
        @Volatile var stockExplicit = false
        @Volatile var join: JoinResult? = null
        val evals = ArrayList<EvalRow>(EVALS_KEPT)
        internal var cachedFor: Any? = null
        internal var cached: DecisionBreakdown.Breakdown? = null
    }

    private val lock = Any()
    private val history = ArrayList<Snap>(HISTORY + 1)
    @Volatile private var live: Snap? = null
    /** set by the panel while it is open: called (any thread) when something it shows may have changed */
    @Volatile @JvmField var changed: Runnable? = null
    private var executor: ExecutorService? = null
    private var evalDecoder: dev.vibeboard.engine.decode.Decoder? = null
    private var evalDecoderFor: Lexicon? = null
    private var evalDecoderTouch: Any? = null

    // ---- the setting, the field

    /** The setting was read. Off: everything held is dropped and the evaluate mode ends. */
    @JvmStatic fun apply(enabled: Boolean) {
        SuggestInspector.enabled = enabled   // the Suggestions page holds the current position only while the inspector is on
        if (enabled == on) return
        on = enabled
        if (!enabled) { dropAll(); setEvaluating(false) }
    }

    /** A field started or ended (or incognito changed): nothing of the last field stays, and the keyboard types into the editor again. */
    @JvmStatic fun fieldChanged() {
        if (!on && history.isEmpty() && live == null && !evalActive) return
        dropAll(); setEvaluating(false)
    }

    private fun dropAll() {
        CascadeLive.forgetContexts()
        synchronized(lock) { history.clear(); live = null; evalDecoder = null; evalDecoderFor = null; evalDecoderTouch = null; executor?.shutdownNow(); executor = null }
        fire()
    }

    /** whether anything may be held in this field: the keyboard's machinery runs (private fields included, where it is memory only; never password, e-mail, address, lock-screen fields) */
    private fun holds(): Boolean = dev.vibeboard.collect.VbCollect.machinery()

    private fun fire() { try { changed?.run() } catch (_: Throwable) {} }

    // ---- what the decisions leave

    /**
     * The decoder decided (or declined) the composing word [typed] ([LiveDecoder.decide], suggestion thread, once per suggestion computation). Keeps references.
     * [cas]: the cascade's say; [output]: what the decision output (the typed string when it kept it).
     */
    @JvmStatic fun noteLive(typed: String, r: DecodeResult, xs: DoubleArray, ys: DoubleArray, context: List<String>, st: LiveState, uw: Lexicon?, params: DecoderParams,
                            cas: CascadeLive.Eval, output: String, stockExplicit: Boolean, edits: Map<String, List<dev.vibeboard.engine.decode.SpellEdit>> = emptyMap()) {
        if (!on || !holds()) return
        work++
        val used = cas.status == CascadeLive.USED_READY || cas.status == CascadeLive.USED_WAITED
        val s = Snap(typed, r, xs, ys, context, st, uw, params, cas.ticket, used, if (used) captureMix(r) else null, LlmGlue.modelWhy(),
            if (stockExplicit) HELIBOARD else DECODER, LiveWhy.DECIDED, LiveDecoder.RULE_VERSION, st.asset != null)
        s.finalOut = output
        s.edits = edits
        val prev = live
        if (prev != null && !(typed.startsWith(prev.typed) || prev.typed.startsWith(typed))) { prev.committed = true; push(prev) }   // a new word began without a commit we saw (a suggestion was picked)
        live = s
        fire()
    }

    /** The decoder kept [typed] but the keyboard's own explicit replacement (whitelist, shortcut) went through: the corrector that acted was HeliBoard's. */
    @JvmStatic fun noteStock(typed: String) {
        if (!on) return
        live?.takeIf { it.typed == typed }?.let { it.corrector = HELIBOARD; it.stockExplicit = true }
    }

    /** The decoder did not read this word (autocorrection off here, resumed, not by taps ...): the panel says why. */
    @JvmStatic fun noteNone(typed: String, why: Int) {
        if (!on || !holds()) return
        work++
        live = Snap(typed, null, DoubleArray(0), DoubleArray(0), emptyList(), null, null, null, null, false, null, dev.vibeboard.glue.ModelWhy.UNKNOWN, HELIBOARD, why, LiveDecoder.RULE_VERSION, false).also { it.finalOut = typed }
        fire()
    }

    /**
     * The decoder's shadow run of a committed word (decoder thread) when the decoder did not decide it: the same numbers, the corrector that acted was HeliBoard's.
     * [stockOut]: what HeliBoard's own autocorrection turned it into, or null if it kept it.
     */
    @JvmStatic fun noteShadow(typed: String, r: DecodeResult, xs: DoubleArray, ys: DoubleArray, context: List<String>, st: LiveState, uw: Lexicon?, params: DecoderParams,
                              ticket: CascadeLive.Ticket?, stockOut: String?) {
        if (!on || !holds()) return
        work++
        val s = Snap(typed, r, xs, ys, context, st, uw, params, ticket, false, null, LlmGlue.modelWhy(), HELIBOARD, LiveWhy.OFF, LiveDecoder.RULE_VERSION, st.asset != null)
        synchronized(lock) { val l = history.lastOrNull(); if (l != null && l.r == null && l.typed == typed) { s.finalOut = l.finalOut; history.removeAt(history.size - 1) } else s.finalOut = stockOut ?: typed }
        s.committed = true
        push(s)
        fire()
    }

    /** The word [typed] was committed as [finalText] (main thread, InputLogic.commitCurrentAutoCorrection): its latest decision moves to the history. */
    @JvmStatic fun committed(typed: String, finalText: String) {
        if (!on || !holds()) return
        work++
        val s = live
        live = null
        if (s != null) { s.committed = true; if (s.typed == typed) s.finalOut = finalText; push(s) }   // a decision for another string: the latest thing decided, kept as it was
        fire()
    }

    private fun push(s: Snap) {
        synchronized(lock) { if (history.lastOrNull() === s) return; history.add(s); while (history.size > HISTORY) history.removeAt(0) }
    }

    /** the decided words of this field, oldest first, then the one being typed (if any) */
    @JvmStatic fun snaps(): List<Snap> = synchronized(lock) { history.toList() + listOfNotNull(live) }

    @JvmStatic fun heldCount(): Int = synchronized(lock) { history.size + (if (live != null) 1 else 0) }

    /** The inspector can show something here: the setting is on and the keyboard's machinery runs in this field (not in password and similar fields). */
    @JvmStatic fun available(): Boolean = on && dev.vibeboard.collect.VbCollect.machinery()

    // ---- the weights in effect

    /** The weights [CascadeLive.evaluate] uses for [r] now, and where they come from. */
    @JvmStatic fun captureMix(r: DecodeResult): MixInfo {
        val mp = dev.vibeboard.llm.ModelProfiles.active
        val lw = dev.vibeboard.collect.VbLearner.liveWord(mp)
        return if (lw == null) {
            val custom = dev.vibeboard.llm.MixWeights.isCustom()
            MixInfo(dev.vibeboard.llm.MixWeights.ngram(mp), dev.vibeboard.llm.MixWeights.model(mp), CascadeRule.MIX_USER, dev.vibeboard.llm.MixWeights.margin(CascadeRule.MIX_MARGIN), CascadeRule.SHORT_MARGINS,
                if (custom) "custom weights (set by you)" else if (mp.known) "catalog: ${mp.title}" else "catalog: generic weights (this model is not in the table)", dev.vibeboard.llm.MixWeights.marginIsCustom())
        } else MixInfo(lw.ngram, lw.model, lw.user, lw.margin(dev.vibeboard.engine.learn.WordWeights.letters(r.literal), r.literalUnknown), lw.shortMargins(), "learned on this phone")
    }

    // ---- the breakdown

    /** The arithmetic of [s], from its own objects (null: no reading). Cached while the model's answer is the same. */
    @JvmStatic fun breakdownOf(s: Snap): DecisionBreakdown.Breakdown? {
        val r = s.r ?: return null
        val t = s.ticket
        val lm = t?.lm
        val key: Any = lm ?: (if (t != null && !t.finished) "pending" else "none" + s.whyNow())   // the reason the model was not in play can change while the word is typed
        if (s.cachedFor === key && s.cached != null) return s.cached
        val b: DecisionBreakdown.Breakdown
        val set = if (lm != null) CascadeRule.candidateSet(r) else null
        if (s.mixtureUsed && lm != null && set != null && set.size == lm.size) {
            val m = s.mix ?: captureMix(r)
            b = DecisionBreakdown.of(r, DecisionBreakdown.mixtureRule(m.ngram, m.model, m.user, m.margin, m.shorts, r.literal), set, lm, modelMs = t!!.modelMs)
        } else {
            val state = when {
                lm != null -> ModelState.LATE
                t != null && !t.finished -> ModelState.PENDING
                !s.modelReady && s.whyNow() != dev.vibeboard.glue.ModelWhy.READY -> stateOfWhy(s.whyNow())
                else -> ModelState.NOT_ASKED
            }
            b = DecisionBreakdown.of(r, DecisionBreakdown.decoderRule(s.params!!, r), if (lm != null && set != null && set.size == lm.size) set else null,
                if (set != null && set.size == lm!!.size) lm else null, state, t?.modelMs ?: Double.NaN)
        }
        s.cachedFor = key; s.cached = b
        return b
    }

    /** the model column's state for a reason from [dev.vibeboard.glue.ModelWhy] */
    @JvmStatic fun stateOfWhy(why: Int): ModelState = when (why) {
        dev.vibeboard.glue.ModelWhy.OFF -> ModelState.OFF
        dev.vibeboard.glue.ModelWhy.NOT_LOADED -> ModelState.NOT_LOADED
        dev.vibeboard.glue.ModelWhy.LOADING -> ModelState.LOADING
        dev.vibeboard.glue.ModelWhy.COLD -> ModelState.COLD
        dev.vibeboard.glue.ModelWhy.UNUSABLE -> ModelState.UNUSABLE
        else -> ModelState.NO_MODEL
    }

    /** the sentence above the table */
    @JvmStatic fun sentenceOf(s: Snap): String {
        val r = s.r
        if (r == null) return "The word decoder did not read \"${s.typed}\": ${whyText(s.why)}."
        val b = breakdownOf(s) ?: return "No reading."
        return DecisionBreakdown.sentence(b, s.typed, s.finalOut) + (if (s.stockExplicit) " The keyboard's own explicit replacement (a dictionary shortcut) was applied instead." else "")
    }

    @JvmStatic fun whyText(why: Int): String = when (why) {
        LiveWhy.OFF -> "the setting \"Word decoder decides corrections\" is off"
        LiveWhy.NO_LEXICON -> "the decoder's dictionary is not loaded"
        LiveWhy.NO_TAPS, LiveWhy.TOO_FEW_TAPS -> "no taps of this word are known"
        LiveWhy.MISMATCH -> "the taps do not spell the word"
        LiveWhy.RESUMED -> "the word was re-opened, not typed"
        LiveWhy.NON_TAP -> "part of the word was not typed by taps (an apostrophe, a popup letter, pasted text)"
        LiveWhy.LAYOUT -> "this layout has not the 26 letters"
        LiveWhy.NOT_ELIGIBLE -> "autocorrection is off in this field or the word is a number, has a cursor inside it, or is mostly capitals"
        LiveWhy.NOT_ASKED -> "the suggestions of this word were never computed"
        LiveWhy.COMMIT_STALE -> "there was no decision for the complete word at the commit"
        LiveWhy.STOCK_EXPLICIT -> "the keyboard's own explicit replacement went through"
        else -> "no decision was made"
    }

    /** the key targets' context weight (gamma) in effect, one line: "(custom)" when it is the user's own number */
    @JvmStatic fun keyGammaLine(): String =
        if (!dev.vibeboard.engine.KeyPriors.enabled) "key targets: off"
        else "key targets (${dev.vibeboard.engine.KeyPriors.mode.name.lowercase()})" + dev.vibeboard.engine.KeyPriors.gammaNote().replace(" | ", ": ")

    /** where the weights of [s] came from, one line */
    @JvmStatic fun weightsLine(s: Snap): String {
        val r = s.r ?: return ""
        val b = breakdownOf(s) ?: return ""
        val ru = b.rule
        return if (ru.mixture) "weights: touch 1, n-gram ${fmt(ru.ngramW)}, model ${fmt(ru.modelW)}, user's words ${fmt(ru.userW)} (${s.mix?.source ?: "current"}); margin${if (s.mix?.marginCustom == true) " (custom)" else ""} ${fmt(ru.base)} + short ${fmt(ru.short)}, apostrophe ${fmt(ru.apostrophe)}"
        else "weights: the decoder's own rule: touch x${fmt(ru.touchW)} + language model, ${ru.kindOfBase} ${fmt(ru.base)} + short ${fmt(ru.short)}, apostrophe ${fmt(ru.apostrophe)}" +
            (if (s.ngram) "" else "; unigram only (no n-gram loaded)")
    }

    private fun fmt(v: Double) = java.lang.String.format(java.util.Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')

    // ---- evaluate a word: the panel's own buffer

    @Volatile @JvmField var evalActive = false
    /** set by the panel while it is open: the decision it shows (what an evaluated word is scored against) */
    @Volatile @JvmField var shownTarget: (() -> Snap?)? = null
    private val evalBuf = StringBuilder()
    @Volatile var evalFinished = false; private set

    @JvmStatic fun evalText(): String = synchronized(evalBuf) { evalBuf.toString() }

    @JvmStatic fun setEvaluating(active: Boolean) {
        synchronized(evalBuf) { evalBuf.setLength(0); evalFinished = false }
        if (evalActive != active) { evalActive = active; fire() }
    }

    /**
     * A key while the keyboard types into the inspector ([evalActive]); true = consumed (always: nothing is sent to the editor from this mode). Letters and the
     * apostrophe go into the one-word buffer, Backspace edits it, Space or Enter finishes and evaluates it against the shown decision ([target]); anything else is ignored.
     * [codePoint]: the character (or -1), [keyCode]: a function key (or 0).
     */
    @JvmStatic fun evalKey(codePoint: Int, keyCode: Int): Boolean {
        if (!evalActive) return false
        var finish = false
        synchronized(evalBuf) {
            when {
                keyCode == helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.DELETE -> {
                    if (evalBuf.isNotEmpty()) evalBuf.setLength(evalBuf.length - 1); evalFinished = false
                }
                codePoint == 32 || codePoint == 10 || codePoint == 13 || keyCode == helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.SHIFT_ENTER -> finish = evalBuf.isNotEmpty() && !evalFinished
                codePoint > 0 && (Character.isLetter(codePoint) || codePoint == '\''.code || codePoint == '’'.code) -> {
                    if (evalFinished) { evalBuf.setLength(0); evalFinished = false }
                    if (evalBuf.length < MAX_EVAL_LETTERS) evalBuf.appendCodePoint(Character.toLowerCase(codePoint).let { if (it == '’'.code) '\''.code else it })
                }
            }
            if (finish) evalFinished = true
        }
        if (finish) shownTarget?.invoke()?.let { evaluate(it, evalText()) }
        fire()
        return true
    }

    /**
     * Evaluate [raw] against the decision [s]: the decoder's alignment of the same taps to it and its scores (a background thread of its own), and the model's
     * whole-word score after the same text asked at the model's lowest priority (the row fills in when it answers). Nothing is sent to the editor.
     */
    @JvmStatic fun evaluate(s: Snap, raw: String) {
        if (!on) return
        val text = raw.trim().lowercase().replace('’', '\'').replace(Regex(" +"), " ")
        if (text.isEmpty() || s.r == null || s.st == null) return
        work++
        val row = EvalRow(text)
        synchronized(s.evals) { s.evals.removeAll { it.text == text }; s.evals.add(row); while (s.evals.size > EVALS_KEPT) s.evals.removeAt(0) }
        val ex = synchronized(lock) { executor ?: Executors.newSingleThreadExecutor { Thread(dev.vibeboard.typing.ThreadPrio.lowered(it, dev.vibeboard.typing.ThreadPrio.LOG_BG, dev.vibeboard.typing.ThreadPrio.NICE_LOG_BG), "vb-inspector").also { t -> t.isDaemon = true } }.also { executor = it } }
        try { ex.execute { try { compute(s, row) } catch (_: Throwable) { row.why = "could not be evaluated"; row.done = true; row.modelState = ModelState.NO_MODEL; fire() } } } catch (_: Throwable) {}
    }

    private fun compute(s: Snap, row: EvalRow) {
        val st = s.st ?: return
        val r = s.r ?: return
        var d = evalDecoder
        if (d == null || evalDecoderFor !== st.lexicon || evalDecoderTouch !== st.touch || d.params.channel !== LiveDecoder.channelNow()) {
            d = LiveDecoder.newDecoder(st.lexicon, st.chars, st.touch, st.asset)
            synchronized(lock) { evalDecoder = d; evalDecoderFor = st.lexicon; evalDecoderTouch = st.touch }
        }
        d!!.compounds = st.compounds
        d.userWords = s.userWords
        (d.lm as? PersonalLm)?.startDecision()
        val ev = d.evaluateWord(s.xs, s.ys, if (st.asset != null) s.context else emptyList(), row.text)
        row.eval = ev
        row.known = r.ranked.firstOrNull { it.text == ev.text }
        row.why = DecisionBreakdown.whyNot(r, ev, st.lexicon, d.params)
        fire()
        // the model: the cascade's own score if the evaluated string was one of the readings it scored, else a low-priority question after the same text
        val lm = s.ticket?.lm
        val set = if (lm != null) CascadeRule.candidateSet(r) else null
        val k = row.known
        if (k != null && lm != null && set != null && set.size == lm.size) {
            val i = set.indexOfFirst { it === k }
            if (i >= 0) { row.model = lm[i]; row.modelState = if (lm[i].isFinite()) ModelState.USED else ModelState.UNSCORED; row.modelMs = s.ticket.modelMs; row.done = true; fire(); return }
        }
        val ctx = s.ticket?.context ?: (s.context.joinToString(" ") + " ")
        if (!LlmGlue.cascadeReady() && !LlmGlue.modelLoaded()) { row.modelState = stateOfWhy(LlmGlue.modelWhy()); row.done = true; fire(); return }
        LlmGlue.submitPrev(ctx, listOf(ev.text)) { scores, ms ->
            val v = scores?.getOrNull(0)
            row.modelMs = ms
            row.model = if (v != null && v.isFinite()) v else Double.NaN
            row.modelState = if (scores == null) ModelState.NO_MODEL else if (v != null && v.isFinite()) ModelState.USED else ModelState.UNSCORED
            row.done = true
            fire()
        }
    }

    /** the evaluated row's total in the scale of the breakdown's rule, or NaN while a factor is missing (the model's answer under the mixture) */
    @JvmStatic fun evalTotal(b: DecisionBreakdown.Breakdown, e: EvalRow): Double {
        val ev = e.eval ?: return Double.NaN
        val k = e.known
        if (k != null) return b.rows.firstOrNull { it.text == k.text && it.isLiteral == k.isLiteral }?.total ?: Double.NaN
        val t = ev.touch ?: return Double.NaN
        val ru = b.rule
        if (ru.mixture && !(e.modelState == ModelState.USED && e.model.isFinite())) return Double.NaN
        return ru.total(t, ev.lmBase, ev.lmLogProb - ev.lmBase, if (ru.mixture) e.model else 0.0)
    }

    /** "would rank 3 of 7" among the readings with a total in the same scale; null while it cannot be told */
    @JvmStatic fun rankText(b: DecisionBreakdown.Breakdown, e: EvalRow): String? {
        val total = evalTotal(b, e)
        if (total.isNaN()) return null
        val others = b.rows.filter { !it.total.isNaN() && it.text != e.text }
        val rank = 1 + others.count { it.total > total }
        return "would rank $rank of ${others.size + 1}" + (if (b.rule.mixture) " (the readings the model scored)" else "")
    }

    /** the stray-space join reading of this word, if the repair computed one (sticky once seen) */
    @JvmStatic fun joinOf(s: Snap): JoinResult? {
        s.join?.let { return it }
        val j = try { dev.vibeboard.shadow.StrayJoin.readyFor(s.typed) } catch (_: Throwable) { null }
        if (j != null) s.join = j
        return j
    }

    /** tests: forget everything including the setting */
    @JvmStatic fun resetForTest() { on = false; work = 0; dropAll(); setEvaluating(false); changed = null }
}
