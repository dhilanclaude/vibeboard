// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.ModelKeyPrior
import dev.vibeboard.engine.decode.ModelLetterTable
import dev.vibeboard.engine.decode.ModelMixParams
import dev.vibeboard.engine.decode.PunctuationPrior
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.PredictResult
import dev.vibeboard.llm.TokenScore
import java.util.concurrent.atomic.AtomicReference

/**
 * Model-mixed key targets (docs/engine-decoder.md, "Model-mixed key targets"): the model's next-token distribution at a word boundary, kept as a letter
 * table ([ModelLetterTable]) for the word that follows, and mixed into the n-gram's key prior at every state of that word ([mixedFor], a table lookup on
 * the key prior's own thread).
 *
 * Source: the next-word prediction's decode after a space ([LlmEngine.predict], asked by dev.vibeboard.predict.VbPredict) already evaluates the text
 * before the next word; [requested] (main thread, when that request is made) asks it to read its distribution further ([TOKENS] word-start tokens, one
 * partial sort, no extra decode) and hand it to [boundary] (model worker), which builds the table for the word slot ([KeyPriors.slot]) of the request.
 * No prediction for a word (model predictions off or paused, the model not loaded, a field start without text, the request replaced or canceled, an
 * answer for a slot that has moved on): no table for that word, the n-gram's prior stands. A table that arrives while the word is being typed serves
 * from the next state on ([KeyPriors.modelArrived] recomputes the current one). Nothing waits for the model.
 *
 * Switch [PREF] (on by default since generation 1): the mixed prior decides the keys; off, it is only computed for the key-target shadow and view.
 */
object ModelKeyPriors {
    const val PREF = "vb_key_priors_model"
    const val DEFAULT = true
    /** the boundary's best word-start tokens kept in the table */
    const val TOKENS = 1024
    /** the mix (generic values chosen on public text, docs section "Model-mixed key targets") */
    val MIX = ModelMixParams(ngram = 0.25, model = 0.75, floor = 0.05)

    /** the switch; read from the preferences at the start of a field */
    @Volatile @JvmField var live = DEFAULT

    private class Ask(val text: String, val slot: Long)
    private class Held(val slot: Long, val table: ModelLetterTable)
    /**
     * The requests of the current word slot that may still be answered: the table's own request (at the commit), the strip's next-word prediction (100 ms later, its text can
     * differ: a mark's automatic space, the previous message) and a resume. An answer to ANY of them serves the slot (the distribution after the same words is the same); a single
     * remembered request made the first of two answers stale (docs section 76). Guarded by itself; holds the requests of one slot only.
     */
    private val askList = ArrayList<Ask>(4)
    private fun addAsk(a: Ask) = synchronized(askList) { askList.removeAll { !SHARE_ASKS || it.slot != a.slot || it.text == a.text }; askList.add(a); while (askList.size > MAX_ASKS) askList.removeAt(0) }
    private fun askFor(text: String): Ask? = synchronized(askList) { askList.lastOrNull { it.text == text } }
    private fun clearAsks() = synchronized(askList) { askList.clear() }
    private const val MAX_ASKS = 4
    /** false: only the latest request is remembered (the behavior before docs section 76; the baseline build of the measurements) */
    const val SHARE_ASKS = true
    @Volatile private var held: Held? = null

    /** what happened to the table of one word slot (the test hook and the timing; memory only) */
    private class Ledger(val slot: Long) {
        @Volatile var firstAskNs = 0L; @Volatile var asks = 0; @Volatile var arrivedNs = 0L
        @Volatile var stale = 0; @Volatile var dropped = 0; @Volatile var kind = ""
        /** ms by which the first request preceded the start of the slot (a speculative request: the press time of the key; 0 otherwise) */
        @Volatile var leadMs = 0L
    }
    @Volatile private var ledger: Ledger? = null
    private fun ledgerFor(slot: Long): Ledger { val l = ledger; if (l != null && l.slot == slot) return l; return Ledger(slot).also { ledger = it } }

    /** the engine job of a table request of word slot [slot] ended without an answer ([ok] false: superseded, failed, refused); the answer itself arrives through [boundary] */
    fun answered(slot: Long, ok: Boolean) { if (!ok) ledger?.takeIf { it.slot == slot }?.let { it.dropped++ } }

    /**
     * The table's state at a touch of word slot [slot] for the test hook: ` tbl=have|pending|stale|dropped|never|off tblage=MS asks=N kind=K`. have: the table is there (age: from the
     * first request of the slot to its arrival); pending: asked, not answered (age since the request); stale: an answer was thrown away; dropped: the job ended without one; never:
     * nothing was asked in this slot; off: no model or key priors off. [slotAgeMs]: since the slot began.
     */
    fun hookState(slot: Long, slotAgeMs: Long, now: Long = System.nanoTime()): String {
        val on = try { wanted() && modelLoaded() } catch (_: Throwable) { false }
        if (!on) return " tbl=off tblage=-1 asks=0 kind=- slotage=$slotAgeMs"
        val l = ledger?.takeIf { it.slot == slot }
        val have = held?.slot == slot
        val age = when {
            l == null || l.firstAskNs == 0L -> -1L
            have && l.arrivedNs != 0L -> (l.arrivedNs - l.firstAskNs) / 1_000_000L
            else -> (now - l.firstAskNs) / 1_000_000L
        }
        val st = when {
            have -> "have"
            l == null || l.asks == 0 -> "never"
            l.dropped > 0 -> "dropped"
            l.stale > 0 -> "stale"
            else -> "pending"
        }
        return " tbl=$st tblage=$age asks=${l?.asks ?: 0} kind=${l?.kind?.ifEmpty { "-" } ?: "-"} slotage=$slotAgeMs lead=${l?.leadMs ?: 0} wend=${if (wordEnd?.slot == slot) (if (KeyPriors.punctModel) "have" else "shadow") else "none"}"
    }

    // ---- the speculative request (docs section 82)

    /** false: no request is made at the touch-down of a Space or a mark (the behavior before docs section 82; the baseline build of the measurements) */
    const val SPECULATE = true
    /** a speculation that was not adopted by the commit within this time is dead (the key was released elsewhere, slid off, or the touch was a long press) */
    private const val SPEC_LIFE_MS = 700L
    /** the clock of the speculation (tests) */
    @Volatile var clockNs: () -> Long = System::nanoTime
    /**
     * The table for the word after the key that is going down: asked when the finger goes down on Space or on a mark that ends a word, for the text the commit would leave
     * (the text before the composing word, the word the strip would commit, the key's character), 40 to 100 ms before the commit asks. At the commit the real text is compared
     * with it ([adoptSpeculation]): equal, the request is the commit's own (no second one, the answer may be there already); different (a correction changed the word, a pick, a
     * mark that is not the one assumed), the speculation is dropped and aborted in the engine and the commit asks as before. Memory only.
     */
    private class Spec(val text: String, val atNs: Long, val engine: LlmEngine) {
        @Volatile var table: ModelLetterTable? = null
        @Volatile var marks: DoubleArray? = null
        @Volatile var arrivedNs = 0L
        @Volatile var adoptedSlot = -1L
        @Volatile var ended = false
        @Volatile var failed = false
        @Volatile var job: Any? = null
    }
    @Volatile private var spec: Spec? = null
    @Volatile private var lastSpecText = ""

    /**
     * Main thread, at the touch-down of Space or a mark: ask the engine for the table of the word that follows [text] (the whole text before the cursor as the commit would leave it).
     * Not when the same text is being asked already (a second finger, a repeated down). A speculation still open is dropped first. True if a request was made.
     */
    @JvmStatic fun speculate(engine: LlmEngine, text: String): Boolean = speculateWith(engine, text) { t, cb -> engine.predictTable(t, cb) }

    /** [speculate] with the way the request is made given (tests) */
    fun speculateWith(engine: LlmEngine, text: String, submit: (String, (LlmOutcome<PredictResult>) -> Unit) -> Any?): Boolean {
        if (!SPECULATE || !wanted() || text.isEmpty()) return false
        val cur = spec
        if (cur != null && !cur.ended) { if (cur.text.trimEnd() == text.trimEnd()) return false; discardSpeculation("replaced") }
        val s = Spec(text, clockNs(), engine)
        spec = s; lastSpecText = text
        engine.boundaryTokens = TOKENS
        engine.boundaryMarks = MARK_TOKENS
        engine.boundaryTap = tap
        VbCollect.countArm("pred.spec.asked")
        s.job = submit(text) { o -> specJobEnded(s, o is LlmOutcome.Done) }
        return true
    }

    /** the engine job of a speculative request ended ([ok] false: superseded, aborted, failed, refused) */
    private fun specJobEnded(s: Spec, ok: Boolean) {
        if (ok) return
        if (s.adoptedSlot >= 0) answered(s.adoptedSlot, false) else s.failed = true
    }

    /**
     * Main thread, at a commit that begins a word slot with the text [text] before the next word (the new slot has begun): if a speculation asked for the same text (up to trailing
     * spaces) it becomes the request of this slot (a table that arrived already is held at once) and nothing is asked again: true. Otherwise it is discarded (counted as wasted) and false.
     */
    @JvmStatic fun adoptSpeculation(text: String): Boolean {
        val s = spec ?: return false
        if (s.ended) return false
        if (s.text.trimEnd() != text.trimEnd()) { discardSpeculation("differs"); return false }
        if (s.failed) { s.ended = true; spec = null; VbCollect.countArm("pred.spec.failed"); return false }
        val slot = KeyPriors.slot()
        s.ended = true; s.adoptedSlot = slot; spec = null
        addAsk(Ask(s.text, slot))
        val l = ledgerFor(slot)
        if (l.firstAskNs == 0L) { l.firstAskNs = s.atNs; l.kind = "spec"; l.leadMs = if (KeyPriors.slotStartNs != 0L) (KeyPriors.slotStartNs - s.atNs) / 1_000_000L else 0L }
        l.asks++
        val t = s.table
        if (t != null) {
            held = Held(slot, t)
            marks = s.marks?.let { Marks(slot, it) }
            l.arrivedNs = s.arrivedNs
            Timing.recordHist("key_model_after_slot", 0f, 1)   // there before the slot began
            KeyPriors.modelArrived(slot)
        }
        VbCollect.countArm(if (t != null) "pred.spec.hit_ready" else "pred.spec.hit")
        return true
    }

    /** Main thread: the speculation did not come out ([why]: replaced, differs, moved, expired, another key): counted as wasted, and aborted in the engine if it still waits or runs */
    @JvmStatic fun discardSpeculation(why: String) {
        val s = spec ?: return
        spec = null
        if (s.ended) return
        s.ended = true
        VbCollect.countArm("pred.spec.wasted"); VbCollect.countArm("pred.spec.wasted_$why")
        if (s.table != null || s.failed) { if (s.table != null) VbCollect.countArm("pred.spec.wasted_ran"); return }
        val aborted = try { s.engine.cancelTable(s.job) } catch (_: Throwable) { false }
        if (aborted) VbCollect.countArm("pred.spec.aborted")
    }

    /** Main thread, at any touch or input event: a speculation that no commit has taken up in [SPEC_LIFE_MS] is dead */
    @JvmStatic fun expireSpeculation() {
        val s = spec ?: return
        if (!s.ended && (clockNs() - s.atNs) / 1_000_000L > SPEC_LIFE_MS) discardSpeculation("expired")
    }

    /** whether a speculation is open (tests) */
    fun speculating(): Boolean = spec?.let { !it.ended } == true

    /** an answer of the speculative request: kept with the request until the commit adopts it ([boundary], [marks]; model worker) */
    private fun specArrived(s: Spec, tokens: List<TokenScore>, pieces: List<String>) {
        val t0 = System.nanoTime()
        val cpu0 = dev.vibeboard.collect.Cpu.begin()
        val table = ModelLetterTable.build(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() }, TOKENS)
        dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.KEY_MODEL, cpu0)
        Timing.record("key_model_build", (System.nanoTime() - t0) / 1e6f, table.tokens)
        s.table = table; s.arrivedNs = System.nanoTime()
    }

    /**
     * The first tap of a word (main thread): how old the word slot's table request was and whether the table was there, packed for the touch's info word
     * (bits: [AGE_NEVER] = nothing asked in the slot, else the index of the age bin of [AGE_EDGES]); and the request's kind (see [firstTapKind]).
     */
    @JvmStatic fun firstTapAgeBin(slot: Long, now: Long = clockNs()): Int {
        val l = ledger?.takeIf { it.slot == slot } ?: return AGE_NEVER
        if (l.firstAskNs == 0L || now < l.firstAskNs) return AGE_NEVER
        val ms = (now - l.firstAskNs) / 1_000_000L
        var i = 0
        while (i < AGE_EDGES.size && ms >= AGE_EDGES[i]) i++
        return i - 1
    }
    /** the kind of the slot's first request: 0 start (the commit's), 1 spec (speculative), 2 strip (the next-word prediction), 3 other */
    @JvmStatic fun firstTapKind(slot: Long): Int = when (ledger?.takeIf { it.slot == slot }?.kind) { "start" -> 0; "spec" -> 1; "strip" -> 2; else -> 3 }
    /** lower edges (ms) of the bins of the table's age at the first tap of a word: [0,25), [25,50), [50,75), [75,100), [100,150), [150,200), [200,300), [300,500), [500,...) */
    @JvmField val AGE_EDGES = intArrayOf(0, 25, 50, 75, 100, 150, 200, 300, 500)
    const val AGE_NEVER = 15
    private val scratch = ThreadLocal.withInitial { DoubleArray(ModelLetterTable.ALNUM) }

    /** whether a model is loaded (the key-target shadow counts only then); replaced by tests */
    @Volatile var modelLoaded: () -> Boolean = { dev.vibeboard.glue.LlmGlue.modelLoaded() }

    /** whether the boundary decode should keep its distribution: key priors are computed (the setting or the key-target view) in a collected field */
    @JvmStatic fun wanted(): Boolean = KeyPriors.computeWanted() || (dev.vibeboard.typing.VbComplete.on && VbCollect.machinery())

    /** whether the key-target shadow compares the model-mixed rule: key targets in play, data collected, a model loaded */
    @JvmStatic fun shadowWanted(): Boolean = KeyPriors.wanted() && VbCollect.collecting() && (try { modelLoaded() } catch (_: Throwable) { false })

    private class Marks(val slot: Long, val masses: DoubleArray)
    @Volatile private var marks: Marks? = null
    /** tokens of the whole distribution read for the comma and period masses (punctuation is never a word-start token) */
    const val MARK_TOKENS = 64

    private val tap = object : LlmEngine.BoundaryTap {
        override fun boundary(textBeforeCursor: String, tokens: List<TokenScore>, pieces: List<String>) = this@ModelKeyPriors.boundary(textBeforeCursor, tokens, pieces)
        override fun marks(textBeforeCursor: String, tokens: List<TokenScore>, pieces: List<String>) = this@ModelKeyPriors.marks(textBeforeCursor, tokens, pieces)
    }

    /**
     * Model worker, just before [boundary]: the best [MARK_TOKENS] tokens of the whole distribution at the boundary with their texts; the mass of those
     * that begin with a comma or a period is the prior of those keys at the start of the word slot ([punctFor], [PunctuationPrior]).
     */
    fun marks(text: String, tokens: List<TokenScore>, pieces: List<String>) {
        val a = askFor(text) ?: run {
            val s = spec
            if (s != null && !s.ended && s.text == text) s.marks = PunctuationPrior.masses(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() })
            return
        }
        if (a.slot != KeyPriors.slot()) return
        marks =Marks(a.slot, PunctuationPrior.masses(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() }))
    }

    // ---- the word-end odds of the typed string (docs section 134)

    private class WordEnd(val slot: Long, val typed: String, val odds: DoubleArray)
    @Volatile private var wordEnd: WordEnd? = null

    /**
     * Model worker: the cascade's answer for the word typed in word slot [slot] carried the model's word-end odds [e] (comma, period, space and emoji per string of [strings], -1 where unknown): the odds of the typed
     * string [typed] are kept (the newest only) and the current state's prior is computed again ([KeyPriors.wordEndArrived]). No second request is made: they are read from the row the answer scored anyway.
     */
    fun wordEndArrived(slot: Long, typed: String, strings: List<String>, e: FloatArray) {
        val t = typed.lowercase()
        val i = strings.indexOfFirst { it.lowercase() == t }
        val n = dev.vibeboard.glue.LlmGlue.END_ODDS
        if (i < 0 || n * i + 2 >= e.size) return
        val c = e[n * i]; val p = e[n * i + 1]; val s = e[n * i + 2]
        if (c < 0f || p < 0f || s < 0f || c.isNaN() || p.isNaN() || s.isNaN()) return
        if (slot != KeyPriors.slot()) return   // the word moved on
        wordEnd = WordEnd(slot, t, doubleArrayOf(c.toDouble(), p.toDouble(), s.toDouble()))
        VbCollect.countArm("pred.wordend.arrived")
        KeyPriors.wordEndArrived(slot, t)
    }

    /** the model's word-end odds (comma, period, space) of [typed] in word slot [slot], null if none arrived for exactly this string (any thread) */
    fun wordEndFor(slot: Long, typed: String): DoubleArray? = wordEnd?.takeIf { it.slot == slot && it.typed == typed.lowercase() }?.odds

    /** (comma, period) masses of the model at the start of word slot [slot], null if none were read for it (any thread) */
    fun punctFor(slot: Long): DoubleArray? = marks?.takeIf { it.slot == slot }?.masses

    private val EMOJI_TAP: (String, Double) -> Unit = { text, p ->
        if (dev.vibeboard.strip.EmojiWeights.modelWanted) dev.vibeboard.strip.EmojiWeights.afterText(text, p)
        emojiArrived(text, p)
    }

    // ---- how likely an emoji is at the start of the word slot (the emoji key's share, docs section 209)

    private class EmojiAt(val slot: Long, val p: Double)
    @Volatile private var emojiAt: EmojiAt? = null

    /** whether the model's chance of an emoji is read for the emoji key: "Key targets over function keys" (or its comparison) with the emoji key in the choice */
    @JvmStatic fun emojiKeyWants(): Boolean = (FnKeys.on || FnKeys.shadowWanted) && FnKeys.inSet(dev.vibeboard.engine.decode.FunctionKeys.Kind.EMOJI)

    /** Model worker, before [marks] and [boundary] of the same text: the chance [p] that the next token begins with an emoji, kept for the word slot that asked */
    fun emojiArrived(text: String, p: Double) {
        if (p < 0.0 || p.isNaN()) return
        val a = askFor(text) ?: return
        if (a.slot != KeyPriors.slot()) return
        emojiAt = EmojiAt(a.slot, p)
    }

    /** the model's chance of an emoji at the start of word slot [slot], NaN if none was read for it (any thread) */
    @JvmStatic fun emojiFor(slot: Long): Double = emojiAt?.takeIf { it.slot == slot }?.p ?: Double.NaN

    /** Main thread: a next-word prediction is about to ask [engine] about [text] (the text before the next word). */
    @JvmStatic @JvmOverloads fun requested(engine: LlmEngine, text: String, kind: String = "strip"): Boolean {
        engine.emojiTap = if (dev.vibeboard.strip.EmojiWeights.modelWanted || emojiKeyWants()) EMOJI_TAP else null
        if (!wanted()) { engine.boundaryTap = null; clearAsks(); return false }
        // completions without key priors: nothing else starts a word slot, so each new text of a prediction does (the table of the slot before is never read for this word)
        if (!KeyPriors.computeWanted() && !alreadyAsked(text)) KeyPriors.slotForCompletions()
        val slot = KeyPriors.slot()
        addAsk(Ask(text, slot))
        ledgerFor(slot).also { if (it.firstAskNs == 0L) { it.firstAskNs = System.nanoTime(); it.kind = kind }; it.asks++ }
        engine.boundaryTokens = TOKENS
        engine.boundaryMarks = MARK_TOKENS
        engine.boundaryTap = tap
        return true
    }

    /** Model worker: the prediction's decode of [text] gave [tokens] (best first) with their texts [pieces]. */
    fun boundary(text: String, tokens: List<TokenScore>, pieces: List<String>) {
        val a = askFor(text)
        if (a == null) {
            val s = spec
            if (s != null && !s.ended && s.text == text) { specArrived(s, tokens, pieces); return }   // the answer of the speculative request: kept until the commit
            if (text == lastSpecText) return                                                            // of a speculation that was dropped meanwhile: nobody's
        }
        if (a == null || a.slot != KeyPriors.slot()) {
            Timing.record("key_model_stale", 0f, 1)
            ledger?.takeIf { it.slot == KeyPriors.slot() }?.let { it.stale++ }   // an answer for this slot was thrown away (its request had been replaced)
            return
        }
        val t0 = System.nanoTime()
        val cpu0 = dev.vibeboard.collect.Cpu.begin()
        val table = ModelLetterTable.build(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() }, TOKENS)
        dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.KEY_MODEL, cpu0)
        held = Held(a.slot, table)
        ledger?.takeIf { it.slot == a.slot }?.let { if (it.arrivedNs == 0L) it.arrivedNs = System.nanoTime() }
        Timing.record("key_model_build", (System.nanoTime() - t0) / 1e6f, table.tokens)
        // from the start of the word slot (the space or pick that began it) to the table: whether it can be there before the first tap of the word
        if (KeyPriors.slotStartNs != 0L) Timing.recordHist("key_model_after_slot", (System.nanoTime() - KeyPriors.slotStartNs) / 1e6f, 1)
        KeyPriors.modelArrived(a.slot)
    }

    /** a table for [text] was already asked for in the word slot now, up to trailing spaces (a mark and the space after it read the same words): a request for it is under way or its answer is held; asking again would only repeat it (main thread) */
    fun alreadyAsked(text: String): Boolean { val s = KeyPriors.slot(); val t = text.trimEnd(); return synchronized(askList) { askList.any { it.slot == s && it.text.trimEnd() == t } } }

    /** The table of word slot [slot], null if none arrived for it (any thread). */
    fun tableFor(slot: Long): ModelLetterTable? = held?.takeIf { it.slot == slot }?.table

    /**
     * The model-mixed prior for the composing word [typed] of word slot [slot] whose n-gram prior is [ngram]; null without a table of that slot. [record]:
     * time it (`key_prior_model`, n = letters typed). Any thread.
     */
    fun mixedFor(slot: Long, typed: String, ngram: KeyPrior, record: Boolean): KeyPrior? {
        val t = tableFor(slot) ?: return null
        val t0 = System.nanoTime()
        val out = ModelKeyPrior.mix(ngram, t, typed.lowercase(), MIX, scratch.get())
        if (record) Timing.record("key_prior_model", (System.nanoTime() - t0) / 1e6f, typed.length)
        return out
    }

    /** "Erase collected data", tests: nothing kept */
    @JvmStatic fun forget() { held = null; marks = null; wordEnd = null; emojiAt = null; clearAsks(); ledger = null; spec = null; lastSpecText = ""; clockNs = System::nanoTime }

    /** tests */
    fun resetForTest() { forget(); live = DEFAULT; modelLoaded = { dev.vibeboard.glue.LlmGlue.modelLoaded() } }
    fun putForTest(slot: Long, table: ModelLetterTable) { held = Held(slot, table) }
}
