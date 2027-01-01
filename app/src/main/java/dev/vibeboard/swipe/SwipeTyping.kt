// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbLearner
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Keep
import dev.vibeboard.engine.decode.AssetLm
import dev.vibeboard.engine.decode.FloorLm
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.UnigramLm
import dev.vibeboard.engine.learn.SwipeAlt
import dev.vibeboard.engine.learn.SwipeLearner
import dev.vibeboard.engine.personal.PersonalLm
import dev.vibeboard.engine.swipe.SwipeCandidate
import dev.vibeboard.engine.swipe.SwipeDecoder
import dev.vibeboard.engine.swipe.Resampled
import dev.vibeboard.engine.swipe.SwipeEnds
import dev.vibeboard.engine.swipe.SwipeKeys
import dev.vibeboard.engine.swipe.SwipeScorer
import dev.vibeboard.engine.swipe.SwipeMix
import dev.vibeboard.engine.swipe.SwipePersonal
import dev.vibeboard.engine.swipe.SwipeSums
import dev.vibeboard.engine.swipe.SwipeParams
import dev.vibeboard.engine.swipe.SwipeTrace
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.ShadowTouch
import dev.vibeboard.shadow.UserDict
import dev.vibeboard.typing.LearnedCapitals
import dev.vibeboard.typing.LearnedCorrections
import dev.vibeboard.typing.VbDecoderStrip
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.WordComposer
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.CapsMode
import helium314.keyboard.latin.InputStyle
import java.util.Locale

/**
 * Swipe typing with the Vibeboard decoder (setting vb_swipe_typing, off by default), in place of HeliBoard's closed-source gesture library.
 *
 * [suggestions] runs on InputLogicHandler's non-UI thread for the finished gesture only (TAIL_BATCH; the updates while the finger moves get
 * nothing, so the strip and the floating preview stay empty during the gesture). It reads the lexicon, the n-gram asset and the snapshot of
 * the user's words that the tap decoder keeps ([DecoderShadow]; the user trie is rebuilt only at idle moments, never from here), decodes the
 * trace with the geometry of the keyboard that is shown, and returns the best three words in the user's form. InputLogic commits the first
 * one (vbCommitSwipe). The language model is the tapped words' (the n-gram with the user's own word and pair counts on top, [PersonalLm]).
 * Privacy: the trace of a swipe is held in memory until its outcome is known (two more words committed, or the field's end, as for the taps; a swiped word
 * changed by hand before that is not kept as it was), then reduced to the 25 sums of [SwipeSums] if the collection gating allows it, and dropped; nothing
 * else of it is kept.
 */
object SwipeTyping {
    const val BEAM = 400
    const val SUGGESTIONS = 3

    // counters (numbers only)
    const val C_MADE = "swipe.made"
    const val C_NO_RESULT = "swipe.no_result"
    // why a swipe came out empty (each empty swipe counts C_NO_RESULT and exactly one of these)
    /** the trace was under two points or shorter than the least a swipe can be: a tap-like slide */
    const val C_NO_RESULT_TRACE = "swipe.no_result.trace"
    /** nothing of a word was left once the part on the space bar was cut off */
    const val C_NO_RESULT_ENDS = "swipe.no_result.ends"
    /** the search found no word that fits the trace */
    const val C_NO_RESULT_WORDS = "swipe.no_result.words"
    /** every word found was one the user removed from the strip */
    const val C_NO_RESULT_BLOCKED = "swipe.no_result.blocked"
    /** the decoder threw */
    const val C_NO_RESULT_FAILED = "swipe.no_result.failed"
    /** the decoder could not run (no lexicon yet, a layout without the 26 letters): [canDecode] keeps this from happening, the count is the safety net */
    const val C_NO_RESULT_NOT_READY = "swipe.no_result.not_ready"
    /** a swipe handed to the keyboard's own gesture library because the decoder could not run */
    const val C_STOCK = "swipe.stock_library"
    /** a swipe that came before the lexicon was built and waited for it (swipe crash follow-up 2026-12-15); numbers only */
    const val C_WAITED = "swipe.waited"
    /** of those, the swipes whose wait ran out with no lexicon: they typed nothing */
    const val C_WAIT_TIMEOUT = "swipe.wait_timeout"
    /** key, text, pick and swipe events that arrived during such a wait and were replayed in order after it */
    const val C_WAIT_HELD = "swipe.wait_held"
    /** the longest a swipe waits for the lexicon, ms */
    const val WAIT_MS = 3000L
    const val C_DELETED = "swipe.deleted"
    const val C_PAIR_AUTOMATIC = "swipe.pair_automatic"
    const val C_PAIR_OFFERED = "swipe.pair_offered"
    fun keptCounter(slot: Int) = when (slot) { 1 -> "swipe.kept.first"; 2 -> "swipe.kept.second"; 3 -> "swipe.kept.third"; else -> "swipe.kept.none" }
    const val T_DECODE = "swipe_decode"
    const val T_FIT = "swipe_fit"

    private val lock = Any()
    private var decoder: SwipeDecoder? = null
    private var decLex: Lexicon? = null
    private var decGeom: KeyboardGeometry? = null
    private var decParams: SwipeParams? = null
    private var lm: LanguageModel? = null
    private var lmLex: Lexicon? = null
    private var lmAsset: NgramAsset? = null
    private var geomKb: Keyboard? = null
    private var geom: KeyboardGeometry? = null
    private var keyGeom: KeyGeometry? = null

    /** tests: the geometry to decode with (the test keyboard has no keys) */
    @Volatile @JvmField var geometryForTest: KeyboardGeometry? = null
    /** tests: what happened to each swiped word (the counter names, in order) */
    @JvmField val outcomesForTest = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile @JvmField var decodesForTest = 0
    /** tests: the sums of a kept swipe are computed and handed to the collector at once, on the calling thread */
    @Volatile @JvmField var inlineForTest = false

    /** the defaults (section 3 of docs/engine-swipe.md) with the app's beam */
    fun params() = SwipeParams().also { it.beam = BEAM }

    // ---- personal parameters (vb_swipe_personal): fitted at idle moments from the stored sums (older weeks fade, [SwipeSums.faded]), picked up by the next swipe

    /** the parameters fitted from the user's kept swipes; null: the defaults */
    @Volatile var personal: SwipeParams? = null; private set
    /** kept swipes behind [personal], after the fading of older weeks (0: defaults) */
    @Volatile @JvmStatic var personalSwipes = 0; private set
    /** the sums [personal] was fitted from; null: not fitted yet (an empty array: fitted from nothing) */
    @Volatile private var fittedFrom: DoubleArray? = null
    private val fitting = java.util.concurrent.atomic.AtomicBoolean(false)

    /** An idle moment (field ended, keyboard hidden): refits off the main thread if the stored sums changed. Never during typing. */
    @JvmStatic fun idleMoment() {
        val sv = Settings.getValues() ?: return
        if (!sv.mVbTyping.swipeTyping) return
        readHints()
        if (!sv.mVbTyping.swipePersonal) return
        if (!fitting.compareAndSet(false, true)) return
        VbCollect.background(Runnable {
            try { refit(VbCollect.data()?.stats?.swipeSumsForFit()) } finally { fitting.set(false) }
        })
    }

    /** Fits [sums] (null: none) unless they are the ones the current fit came from. */
    @JvmStatic fun refit(sums: DoubleArray?) {
        val key = sums ?: DoubleArray(0)
        if (fittedFrom?.contentEquals(key) == true) return
        val t0 = System.nanoTime()
        val r = if (sums == null) null else SwipePersonal.fit(sums, params())
        if (r == null || r.fallback) { personal = null; personalSwipes = 0 } else { personal = r.params; personalSwipes = r.swipes }
        fittedFrom = key.clone()
        Timing.record(T_FIT, (System.nanoTime() - t0) / 1e6f, 1)
    }

    /** The collected data was erased: the parameters fitted from it go too. */
    @JvmStatic fun forgetPersonal() { personal = null; personalSwipes = 0; fittedFrom = null; pending = null; last = null; afterDelete = null; earlier = null; synchronized(waiting) { waiting.clear() }; forgetHints() }

    private fun current(): SwipeParams {
        val sv = Settings.getValues()
        return if (sv != null && sv.mVbTyping.swipePersonal) personal ?: defaults else defaults
    }
    private val defaults = params()

    // ---- hints: the words the user writes most, scored for every swipe whether or not the search finds them (SwipeDecoder.withHints; memory only)

    /** the most frequent words of the personal store, read at idle moments */
    @Volatile private var hints: List<String> = emptyList()
    @Volatile private var hintsReadMs = 0L
    /** counts the times words were forgotten: a list read before one of them is dropped, not used (the store is read and changed on different threads) */
    private var hintsAge = 0
    private val hintsLock = Any()
    private val readingHints = java.util.concurrent.atomic.AtomicBoolean(false)
    /** how many of them, and how often they are read at most */
    const val HINT_WORDS = 2000
    const val HINT_NEXT = 15
    private const val HINTS_MS = 60_000L

    private fun readHints() {
        val now = android.os.SystemClock.uptimeMillis()
        if (hintsReadMs != 0L && now - hintsReadMs < HINTS_MS || !readingHints.compareAndSet(false, true)) return
        hintsReadMs = maxOf(1L, now)
        val age = synchronized(hintsLock) { hintsAge }
        val job = Runnable {
            // and the words the user has put in the place of swipes: what the search missed once it may miss again
            try { val l = LinkedHashSet(dev.vibeboard.personal.VbPersonal.frequentWords(HINT_WORDS)); for (p in LearnedCorrections.swipePairs()) l += p.word.lowercase(Locale.ROOT); hintsReadForTest?.invoke(); synchronized(hintsLock) { if (l.isNotEmpty() && age == hintsAge) hints = l.toList() } } catch (_: Throwable) {} finally { readingHints.set(false) }
        }
        if (inlineForTest) job.run() else VbCollect.background(job).also { if (VbCollect.data() == null) readingHints.set(false) }
    }

    /** tests: runs between the reading of the words and their use */
    @JvmField var hintsReadForTest: (() -> Unit)? = null
    /** tests: how many hint words are held */
    @JvmStatic fun hintCountForTest() = hints.size

    /** Words were removed from the personal store: the list is read again. */
    @JvmStatic fun forgetHints() { synchronized(hintsLock) { hintsAge++; hints = emptyList(); hintsReadMs = 0L } }

    // ---- the last swipes, until their outcome is known (memory only: dropped at the outcome, never stored)

    private class Decoded(val trace: SwipeTrace, val geometry: KeyboardGeometry, val keyGeometry: KeyGeometry?, val params: SwipeParams, val words: List<String>,
                          /** the decoder's whole ranked list (memory only, for the final word's rank) and the swipe's row of numbers (null: not collected) */
                          val all: List<SwipeCandidate> = emptyList(), val row: IntArray? = null, val context: List<String> = emptyList(),
                          /** whether the taps' statistics were collected at the swipe, and the gate's ticket then: nothing is learned later from a swipe of a private field */
                          val collect: Boolean = false, val ticket: Int = -1,
                          /** what the learned corrections did ([Pairing]) and the numbers the mixture's learner needs ([Judged]); null: nothing may be learned */
                          val pairing: Pairing? = null, val judged: Judged? = null,
                          /** the words gate's ticket ([Keep.ticketWords]): what the swipe teaches the word stores lands only where the field's class learns words, and the field is still that one */
                          val wordTicket: Int = -1) {
        /** the form with capitals the user gave the swiped word with Shift ([LearnedCapitals.swipedForm]); null: none */
        @Volatile var capital: String? = null
        /** the swipe deleted right before this one, in whose place this one was made (at most [MAX_ATTEMPTS] in a row): perhaps meant for the word that stands in the end */
        @Volatile var earlier: Decoded? = null
        /** the last answer of [fits]: the same word is asked about several times */
        @Volatile var fitted: Pair<String, Boolean>? = null
    }
    /** the swipe came out as [top]; [placed]: a learned correction's word that was put in its place; [start]: at a sentence start */
    private class Pairing(val top: String, val placed: String?, val start: Boolean)
    /** the candidates a swipe is judged by, with the weights that are the default for them ([key] 0: without the model) */
    private class Judged(val key: Int, val w0: DoubleArray, val words: List<String>, val alts: List<SwipeAlt>)

    @Volatile private var last: Decoded? = null
    @Volatile private var pending: Decoded? = null
    /** the last finished swipe gave no word (InputLogicHandler then hands the previous strip to the commit: it must commit nothing) */
    @Volatile private var noResult = false
    @JvmStatic fun noResult(): Boolean = noResult
    /** which of the C_NO_RESULT_* counters the swipe in hand will count if it comes out empty */
    @Volatile private var why = C_NO_RESULT_NOT_READY

    /**
     * Whether the decoder can run for [keyboard] now: its lexicon is built and the layout has the 26 letters. Otherwise (the first swipes of a process before the lexicon exists,
     * a Cyrillic or Greek layout) a swipe used to come out empty and typed nothing at all; Suggest then hands it to the keyboard's own gesture library, as with the switch off.
     */
    @JvmStatic fun canDecode(keyboard: Keyboard): Boolean = (geometryForTest != null || geometryOf(keyboard) != null) && DecoderShadow.lexiconParts() != null

    /** A swipe goes to the keyboard's own gesture library ([canDecode] said no): what an earlier empty swipe left behind must not hold back its word. */
    @JvmStatic fun stockLibrary() {
        last = null
        noResult = false
        count(C_STOCK)
    }

    /**
     * The decoder cannot run and there is no gesture library either (a normal build has none): the native gesture policy then does not exist, and asking
     * it dereferences a null pointer and kills the keyboard. The swipe comes out empty and is counted as not ready.
     */
    @JvmStatic fun notReady(inputStyle: InputStyle): SuggestedWords {
        if (inputStyle == InputStyle.TAIL_BATCH) { last = null; noResult = true; countEmpty(C_NO_RESULT_NOT_READY) }
        return SuggestedWords.emptyInstance
    }

    /** tests: the wait in ms instead of [WAIT_MS] (-1: the default) */
    @Volatile @JvmField var waitMsForTest = -1L
    /** after a wait ran out, swipes do not wait again until this time (System.nanoTime): a lexicon that does not come must not stall every swipe */
    @Volatile private var noWaitUntil = 0L

    /**
     * Whether a swipe that ends now would wait for the lexicon (main thread: input is held meanwhile, see [TailHold]): swipe typing is on, the keyboard has no gesture library,
     * it is not a password field, there is no lexicon yet but one can still come, and the last wait did not run out a moment ago.
     */
    @JvmStatic fun wouldWait(): Boolean = try {
        val sv = Settings.getValues()
        sv != null && sv.mVbTyping.swipeTyping && !helium314.keyboard.latin.utils.JniUtils.sHaveGestureLib && !sv.mInputAttributes.mIsPasswordField
            && DecoderShadow.lexiconParts() == null && System.nanoTime() >= noWaitUntil && DecoderShadow.lexiconComing()
    } catch (_: Throwable) { false }

    /**
     * The end of a swipe found the decoder not ready (input handler thread): waits up to [WAIT_MS] for the lexicon and says whether the decoder can run now.
     * No wait on a layout without the 26 letters (it would not help), in a password field, or right after a wait ran out.
     */
    @JvmStatic fun awaitReady(keyboard: Keyboard): Boolean {
        if (!wouldWait()) return false
        if (geometryForTest == null && geometryOf(keyboard) == null) return false
        val ticket = Keep.ticket()   // the field the swipe ended in, taken before the wait and asked after it (below)
        val t0 = System.nanoTime()
        val got = DecoderShadow.awaitLexicon(if (waitMsForTest >= 0) waitMsForTest else WAIT_MS)
        // the wait lasts up to WAIT_MS (3 s), longer than the 2 s [Keep.lateMs] window that refuses a late timing entry after a private field: a swipe made in a private field
        // whose field was replaced by an ordinary one during the wait must leave nothing (its ticket is void then), whatever the clock says. Judged now, not at the swipe's start only
        val mine = Keep.allowed(ticket)
        if (mine) { count(C_WAITED); timing("swipe_wait", (System.nanoTime() - t0) / 1e6f) }
        if (!got) { if (mine) count(C_WAIT_TIMEOUT); noWaitUntil = System.nanoTime() + 30_000_000_000L }
        return got && canDecode(keyboard)
    }

    /** an event was held during a wait (counted by [TailHold]) */
    @JvmStatic fun countHeld() = count(C_WAIT_HELD)

    private fun countEmpty(reason: String) { count(C_NO_RESULT); count(reason) }

    /** The suggestions for a batch input (a gesture); empty for the updates during the gesture, a password field, or a trace that is not a swipe. */
    @JvmStatic fun suggestions(composer: WordComposer, ngramContext: NgramContext, keyboard: Keyboard, inputStyle: InputStyle, sequenceNumber: Int,
                               capsMode: CapsMode, locale: Locale, user: UserDict?): SuggestedWords {
        if (inputStyle != InputStyle.TAIL_BATCH) return SuggestedWords.emptyInstance
        val sv = Settings.getValues()
        last = null
        noResult = true
        if (sv.mInputAttributes.mIsPasswordField) return SuggestedWords.emptyInstance
        VbLearner.live = sv.mVbTyping.learnedWeights   // the learned decision weights act (switch, off by default), as Suggest sets it for typed words
        why = C_NO_RESULT_NOT_READY
        val d = try { decode(composer.inputPointers, ngramContext, keyboard, user) } catch (_: Throwable) { timing("swipe_failed", 0f); why = C_NO_RESULT_FAILED; null }
        if (d == null || d.words.isEmpty()) { countEmpty(why); return SuggestedWords.emptyInstance }
        val out = ArrayList<SuggestedWordInfo>(d.words.size)
        val raw = ArrayList<String>(d.words.size)
        // a word that was selected and is swiped over is not the answer again (HeliBoard's rejected batch suggestion: the second word comes first)
        val words = d.words.toMutableList()
        val rejected = composer.rejectedBatchModeSuggestion
        if (rejected != null && words.size > 1 && words[0].equals(rejected, ignoreCase = true)) words.add(1, words.removeAt(0))
        for (w in words) {
            if (user?.blocked(w) == true) continue   // a word the user removed from the strip stays out
            val shown = form(w, capsMode, locale, SwipeLanguage.autoI(sv.mVbTyping.autoIActive, locale), sv.mVbTyping.learnedCapitalsActive)
            if (out.any { it.word == shown }) continue
            out += SuggestedWordInfo(shown, "", SuggestedWordInfo.MAX_SCORE - out.size, SuggestedWordInfo.KIND_CORRECTION, Dictionary.DICTIONARY_USER_TYPED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
            raw += w
        }
        if (out.isEmpty()) { countEmpty(C_NO_RESULT_BLOCKED); return SuggestedWords.emptyInstance }
        noResult = false
        // the strip's words in strip order, for the outcome; the row's strip columns follow what is shown
        d.row?.let { r -> for (c in 0 until minOf(SwipeLog.CANDS, d.all.size)) r[SwipeLog.HEAD.size + c * SwipeLog.CAND.size + 4] = raw.indexOf(d.all[c].word) }
        d.row?.let { r -> r[SwipeLog.ix("committed")] = d.all.indexOfFirst { it.word == raw[0] } }
        last = Decoded(d.trace, d.geometry, d.keyGeometry, d.params, raw, d.all, d.row, d.context, d.collect, d.ticket, d.pairing, d.judged, d.wordTicket)
        return SuggestedWords(out, null, out[0], true, false, false, inputStyle, sequenceNumber)
    }

    /**
     * The word as it is committed: Shift (or caps lock) as HeliBoard applies it to gestures; otherwise the learned capital form if there is
     * one, the automatic I forms, else lower case (the lexicon is lower case).
     */
    @JvmStatic fun form(word: String, capsMode: CapsMode, locale: Locale, autoI: Boolean, learned: Boolean): String = when (capsMode) {
        CapsMode.MANUAL_LOCKED -> word.uppercase(locale)
        CapsMode.OFF -> (if (learned) LearnedCapitals.formFor(word) else null) ?: VbDecoderStrip.decoderWord(word, autoI)
        else -> StringUtils.capitalizeFirstCodePoint(VbDecoderStrip.decoderWord(word, autoI), locale)
    }

    private fun decode(p: InputPointers, ngramContext: NgramContext, keyboard: Keyboard, user: UserDict?): Decoded? {
        val n = p.pointerSize
        if (n < 2) { why = C_NO_RESULT_TRACE; return null }
        val kg = geometryForTest ?: geometryOf(keyboard) ?: return null
        val parts = DecoderShadow.lexiconParts() ?: return null
        val lexicon = parts.lexicon
        val uw = if (user != null) DecoderShadow.userWords(lexicon, user) else null
        val context = if (parts.asset != null) LiveDecoder.contextFrom(ngramContext.extractPrevWordsContextArray()) else emptyList()
        val pad = VbTouch.viewPadding()
        val xs = IntArray(n) { p.xCoordinates[it] - pad[0] }
        val ys = IntArray(n) { p.yCoordinates[it] - pad[1] }
        val ts = IntArray(n) { p.times[it] }
        val params = current()
        val foundAll = synchronized(lock) {
            var d = decoder
            // new parameters are picked up here, at the start of a swipe, never during one
            if (d == null || decLex !== lexicon || decGeom !== kg || decParams !== params) {
                d = SwipeDecoder(lexicon, kg, params); decoder = d; decLex = lexicon; decGeom = kg; decParams = params
            }
            if (d.userLex !== uw) d.userLex = uw
            var m = lm
            if (m == null || lmLex !== lexicon || lmAsset !== parts.asset) {
                // the tapped words' language model (LiveDecoder.newDecoder): the background with the user's own words on top; with the store switched off, not loaded or
                // not allowed here the scores are the background's exactly. An instance of its own (scratch state), used under [lock] only
                // the asset's probability of a lexicon word is floored at its unigram level less FloorLm.SWIPE_MARGIN: without it a word the asset has no counts for
                // ("lol", "omg", rarer words) lost to any ordinary word whenever the shape was a little ambiguous (docs/engine-decoder.md, section on the swipe floor)
                val base: LanguageModel = parts.asset?.let { FloorLm(AssetLm(it, lexicon, parts.chars), lexicon, null, FloorLm.SWIPE_MARGIN) } ?: UnigramLm(lexicon, parts.chars)
                val uni = UnigramLm(lexicon, parts.chars)
                m = PersonalLm(base, { w -> uni.lp(w) }, lexicon) { dev.vibeboard.personal.VbPersonal.modelForUse() }
                lm = m; lmLex = lexicon; lmAsset = parts.asset
            }
            // a word swipe that runs on to the space bar means the word, then the space: the way down to the bar is not part of the word (the commit adds the
            // space; SwipeEnds); if nothing decodes from what is left, the trace cut only at the bar
            val raw = SwipeTrace(xs, ys, ts)
            val atBar = SwipeEnds.trimSpace(raw, kg) ?: run { why = C_NO_RESULT_ENDS; return null }
            var trace = SwipeEnds.trimRunOn(raw, kg) ?: atBar
            val t0 = System.nanoTime()
            // the whole ranked list is kept in memory until the outcome (the final word's rank); the strip and the model see the best of it, as before
            val own = if (dev.vibeboard.personal.VbPersonal.modelForUse() == null) emptyList() else (m as PersonalLm).continuations(context, HINT_NEXT, knownOnly = true) + hints
            var all = d.decode(trace, context, m, ALL, own)
            if (all.isEmpty() && trace !== atBar) { trace = atBar; all = d.decode(trace, context, m, ALL, own) }
            timing(T_DECODE, (System.nanoTime() - t0) / 1e6f)
            decodesForTest++
            val trimmed = if (trace === raw) 0 else if (trace === atBar) 2 else 1
            Found(trace, all, if (geometryForTest != null) keyGeometryForTest else keyGeom, trimmed)
        }
        // the words the user removed from the strip are dropped before the best are taken: dropped from the best three they left a hole in the strip, and an empty swipe when all three were removed
        val found = if (user == null) foundAll else foundAll.all.filterNot { user.blocked(it.word) }.let { kept -> if (kept.size == foundAll.all.size) foundAll else Found(foundAll.trace, kept, foundAll.keyGeometry, foundAll.trimmed) }
        if (found.all.isEmpty()) why = when {
            foundAll.all.isNotEmpty() -> C_NO_RESULT_BLOCKED
            Resampled.of(foundAll.trace, kg.pitch, params.step, params.minPoints, params.maxPoints, params.minLength) == null -> C_NO_RESULT_TRACE
            else -> C_NO_RESULT_WORDS
        }
        // the model's re-ranking (SwipeModel): waits at most SwipeModel.WAIT_MS on this thread, never on the main thread; else the decoder's order
        // without an answer in time the decoder's order stands, or that of the learned weights (switch vb_learned_weights) once they moved
        val w0 = doubleArrayOf(1.0, 1 / params.alpha, 1 / params.alpha)
        val learned = VbLearner.liveSwipe(0, w0)
        val ordered = if (learned == null) found.all else found.all.sortedByDescending { SwipeLearner.score(alt(it, 0.0), learned) }
        val best = ordered.take(maxOf(SUGGESTIONS, SwipeMix.CANDIDATES))
        var ranked = SwipeModel.rerank(best, VbCollect.collecting())
        val info = SwipeModel.lastInfo
        val sv = Settings.getValues()
        val start = ngramContext.isBeginningOfSentenceContext
        // a learned correction: the word the user keeps putting in the place of this one, if it is among the swipe's candidates
        val top = ranked.firstOrNull()?.word
        var placed: String? = null
        if (top != null && sv != null) {
            val byWord = found.all.associateBy { it.word }
            val pair = LearnedCorrections.swipeLookup(top, start, sv.mVbTyping, byWord.keys)
            val c = pair?.let { byWord[it.pair.word] }
            if (pair != null && c != null && c.word != top) {
                if (pair.automatic) { ranked = listOf(c) + ranked.filter { it !== c }; placed = c.word; count(C_PAIR_AUTOMATIC) }
                else if (ranked.take(SUGGESTIONS).none { it === c }) { ranked = ranked.take(SUGGESTIONS - 1) + c + ranked.drop(SUGGESTIONS - 1).filter { it !== c }; count(C_PAIR_OFFERED) }
            }
        }
        ranked = ranked.take(SUGGESTIONS)
        val pairing = if (top != null && sv != null && LearnedCorrections.allowed(sv)) Pairing(top, placed, start) else null
        // the model's scores, aligned with the decoder's own order (it was asked about the same words, perhaps in another order)
        val asked = best.take(SwipeMix.CANDIDATES).map { it.word }
        val five = found.all.take(SwipeLearner.CANDS)
        val scores = info?.scores?.let { s -> DoubleArray(five.size) { i -> asked.indexOf(five[i].word).let { j -> if (j in s.indices) s[j] else Double.NaN } } }
        // judged by the words that were in the running: those the model was asked about, or the decoder's best and the one the learned weights preferred to them
        val answered = info?.scores?.takeIf { it.size == asked.size }
        val judged = if (Keep.ticket() < 0 || five.size < 2) null
            else if (answered != null) best.take(asked.size).let { l -> Judged(SwipeModel.learnerKey(), SwipeModel.defaults(), l.map { it.word }, l.mapIndexed { i, c -> alt(c, answered[i]) }) }
            else (if (ordered[0] in five) five else five + ordered[0]).let { l -> Judged(0, w0, l.map { it.word }, l.map { alt(it, 0.0) }) }
        val row = if (logging()) try {
            SwipeLog.row(VbCollect.dayNumber(), dev.vibeboard.collect.BuildMark.versionCode, found.all, found.all.size, ranked.map { it.word },
                info?.let { SwipeModel.Info(it.status, it.waitMs, scores) }, found.trace, kg, found.trimmed, SwipeLog.lastStart, dev.vibeboard.collect.VbPosture.deciding.ordinal,
                1.0 - dev.vibeboard.collect.VbPosture.posterior()[0], if (params === defaults) 0 else personalSwipes)
        } catch (_: Throwable) { null } else null
        SwipeLog.lastStart = null
        return Decoded(found.trace, kg, found.keyGeometry, params, ranked.map { it.word }, found.all, row, context, VbCollect.collectingTaps(), Keep.ticket(), pairing, judged, Keep.ticketWords())
    }

    private fun alt(c: SwipeCandidate, model: Double) = SwipeAlt(c.logLik, c.logLmBase, c.logLm - c.logLmBase, model)

    private class Found(val trace: SwipeTrace, val all: List<SwipeCandidate>, val keyGeometry: KeyGeometry?, val trimmed: Int)

    /** the swipe's row of numbers is made where the taps' statistics are collected (the same gate), and in tests */
    private fun logging(): Boolean = logForTest || VbCollect.collectingTaps()
    /** tests: rows are made without a collection runtime */
    @Volatile @JvmField var logForTest = false

    /** the most words of the decoder's ranked list kept for the final word's rank (the search shortlists at most 64) */
    const val ALL = 64

    /** Decode timings only where data is collected (numbers only, as for "suggest"): a swipe in a password, incognito or no-learning
     *  field, or with collection off, leaves no trace in the statistics, not even a count. */
    private fun timing(stage: String, ms: Float) { if (VbCollect.collecting()) Timing.record(stage, ms, 1) }

    /** tests: the collection's geometry that goes with [geometryForTest] */
    @Volatile @JvmField var keyGeometryForTest: KeyGeometry? = null

    private fun geometryOf(kb: Keyboard): KeyboardGeometry? = synchronized(lock) {
        if (kb === geomKb) return geom
        val k = VbTouch.geometryFor(kb)
        val g = k?.let { ShadowTouch.keyboardGeometry(it) }?.takeIf { ShadowTouch.usable(it) }
        geomKb = kb; geom = g; keyGeom = k
        return g
    }

    // ---- what became of a swiped word (InputLogic reports, main thread): counters, and the sums of a kept swipe

    @JvmStatic @JvmOverloads fun committed(capital: String? = null) {
        finishDeleted()
        pending = last?.also { it.capital = capital; it.earlier = earlier }
        last = null; earlier = null
        count(C_MADE); dev.vibeboard.collect.VbPosture.onSwipe()
        if (hints.isEmpty()) readHints()   // the first swipes after a start (the list is otherwise read when a field ends)
    }

    /** a swipe that was kept, for [word] (lower case as in the lexicon), until [WINDOW] more words were committed; [row] null: nothing to log (its row is written) */
    private class Waiting(val d: Decoded, val word: String, val slot: Int, var later: Int, val row: IntArray?) {
        /** the word was re-opened or deletion into it began: the next committed word says what became of it */
        var reopened = false
    }
    private val waiting = ArrayDeque<Waiting>()
    /** words committed after a kept swipe before it teaches (as the taps' labels wait, Collector.advanceWindow) */
    const val WINDOW = 2
    /** deleted swipes in a row that are held for the word typed or swiped in the end */
    const val MAX_ATTEMPTS = 3

    /**
     * The word stayed (slot 1) or the strip's second or third word replaced it: its swipe is kept, for that word, and waits for [WINDOW] more words before it
     * teaches anything. [recommitted]: the kept word is about to be committed again (a strip pick), which is no later word.
     */
    @JvmStatic @JvmOverloads fun kept(slot: Int, recommitted: Boolean = false) {
        count(keptCounter(slot))
        val d = pending ?: return
        pending = null
        val word = d.words.getOrNull(slot - 1)
        if (word == null) { d.row?.let { SwipeLog.outcome(it, SwipeLog.OUT_REPLACED, slot, -2, slot - 1); submit(it) }; return }
        synchronized(waiting) { waiting.addLast(Waiting(d, word, slot, if (recommitted) -1 else 0, d.row)) }
    }

    /** The swiped [text] was re-opened as the composing word, or the user began to delete into it: what is committed next says whether it stays (main thread). */
    @JvmStatic fun reopened(text: CharSequence?) {
        val w = text?.toString()?.trim()?.lowercase(Locale.ROOT)?.replace('\u2019', '\'') ?: return
        synchronized(waiting) { waiting.lastOrNull { it.word == w }?.reopened = true }
    }

    /** The window of [x] is over: the swipe taught its word (a re-opened one whose fate is unknown teaches nothing). */
    private fun settle(x: Waiting) {
        if (x.reopened) { x.row?.let { SwipeLog.outcome(it, SwipeLog.OUT_FIXED, 0, -2, -2); submit(it) }; return }
        x.row?.let { r ->
            SwipeLog.outcome(r, if (x.slot <= 1) SwipeLog.OUT_KEPT else SwipeLog.OUT_REPLACED, if (x.slot <= 1) 0 else x.slot, x.d.rankOf(x.word), x.slot - 1)
            submit(r)
        }
        if (x.slot > 0) { val seen = HashSet<String>(); learn(x.d, x.word); outcome(x.d, x.word, x.slot != 1, seen); teachAttempts(x.d.earlier, x.word, seen) }
        else {   // typed by taps after the swipe (and those before it) was deleted: evidence for the typed word wherever a trace fits it
            teachAttempts(x.d, x.word)
            if (Keep.allowedWords(x.d.wordTicket)) dev.vibeboard.personal.VbPersonal.onSwipeConfirmed(x.word)
        }
        if (x.slot == 1) x.d.capital?.let { if (Keep.allowedWords(x.d.wordTicket)) LearnedCapitals.swipeKept(it) }
    }

    /** [w] was committed in place of the kept word of [x], changed by hand: the trace was meant for [w] if the search had found it, else it teaches nothing. */
    private fun fixed(x: Waiting, w: String) {
        x.row?.let { SwipeLog.outcome(it, SwipeLog.OUT_FIXED, 0, x.d.rankOf(w), x.d.words.indexOf(w)); submit(it) }
        if (w == x.word) return
        val seen = HashSet<String>()
        if (x.slot > 0 || x.d.meant(w)) {
            if (x.d.fits(w)) learn(x.d, w)
            outcome(x.d, w, true, seen)
        }
        teachAttempts(x.d.earlier, w, seen)
    }

    /** [d] and the swipes deleted right before it ([Decoded.earlier]) */
    private fun attempts(d: Decoded?): Sequence<Decoded> = generateSequence(d) { it.earlier }
    /** Each of those swipes that was meant for [w], the word that stands in their place, teaches it. */
    private fun teachAttempts(d: Decoded?, w: String, seen: MutableSet<String> = HashSet()) { for (a in attempts(d)) if (a.meant(w)) { learn(a, w); outcome(a, w, true, seen) } }

    /**
     * What [d]'s swipe ended as, for the learned corrections and the mixture's learner ([byUser]: the user put it there); nothing from a private field, at the swipe or now.
     * [seen]: the words the attempts at one word came out as so far; several that came out as the same word are one correction (the user changed it once), though each trace teaches its shape.
     */
    private fun outcome(d: Decoded, word: String, byUser: Boolean, seen: MutableSet<String> = HashSet()) {
        // the learned corrections are words: their own gate (the field's class decides); the mixture's learner is general: Keep.allowed
        if (Keep.allowedWords(d.wordTicket)) d.pairing?.takeIf { seen.add(it.top) }?.let { p -> LearnedCorrections.swipeFinished(p.top, word, p.start, byUser && word != p.top && d.fits(word), if (p.placed != null && word == p.top) p.placed else null) }
        if (!Keep.allowed(d.ticket)) return
        d.judged?.let { j ->
            val y = j.words.indexOf(word); val acting = j.words.indexOf(d.words.getOrNull(0))
            if (y >= 0 && acting >= 0) VbLearner.onSwipe(j.key, j.w0, j.alts, y, acting, byUser && y != acting)
        }
    }

    private fun Decoded.rankOf(w: String) = all.indexOfFirst { it.word == w }
    /**
     * Whether the trace fits [w], a word that came in this swipe's place: its shape score is within [SwipeDecoder.EVIDENCE_MARGIN] of the best candidate's, whether or not the search found it or
     * any dictionary has it (a name). Otherwise the user changed their mind, and the trace says nothing about it.
     */
    private fun Decoded.fits(w: String): Boolean = fitted?.takeIf { it.first == w }?.second ?: fitsNow(w).also { fitted = w to it }
    private fun Decoded.fitsNow(w: String): Boolean = try {
        val best = all.maxOfOrNull { it.logLik }
        val shape = all.getOrNull(rankOf(w))?.logLik ?: if (best == null) null else shapeFor(w)
        best != null && shape != null && shape >= best - SwipeDecoder.EVIDENCE_MARGIN
    } catch (_: Throwable) { false }
    private fun Decoded.shapeFor(w: String): Double? {
        val k = SwipeKeys.pathKeys(w)?.takeIf { it.size >= 2 } ?: return null
        val r = Resampled.of(trace, geometry.pitch, params.step, params.minPoints, params.maxPoints, params.minLength) ?: return null
        return SwipeScorer(SwipeKeys(geometry, params), params).logLik(r, k)
    }
    /** whether this swipe, which was not kept, was meant for [w]: the trace fits it, and it is not the word that was rejected */
    private fun Decoded.meant(w: String) = w != words.getOrNull(0) && fits(w)

    /** The sums of [d]'s trace for [word]: the same gating as every other statistic, at the swipe and now; nothing is computed otherwise. */
    private fun learn(d: Decoded, word: String) {
        val g = d.keyGeometry ?: return
        if (!d.collect || !Keep.allowed(d.ticket) || !VbCollect.collectingTaps()) return
        val job = Runnable { SwipeSums.of(d.trace, word, d.geometry, defaults)?.let { if (Keep.allowed(d.ticket)) VbCollect.swipeKept(g, it, inlineForTest) } }
        if (inlineForTest) job.run() else VbCollect.background(job)
    }

    /** The waiting swipes are decided now, and the last one ([andLast]) counts as kept: the field ends or was emptied (a send), the keyboard hides. */
    private fun flush(andLast: Boolean) {
        if (andLast && pending != null) kept(1)
        val all = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
        for (x in all) settle(x)
        finishDeleted()
    }

    /**
     * The cursor was moved by something else than typing. [emptied]: the field lost its text (a send), the waiting swipes are decided. Otherwise the last swipe's fate is
     * unknown and it teaches nothing; those that wait for more words go on waiting, because the cursor may have gone to one of them ([reopened] comes right after this).
     */
    @JvmStatic fun cursorMoved(emptied: Boolean) {
        if (emptied) { flush(true); return }
        pending?.row?.let { submit(it) }; pending = null
        finishDeleted(); earlier = null
        // a word that had been re-opened and was left without a commit
        val left = synchronized(waiting) { waiting.filter { it.reopened }.also { waiting.removeAll(it) } }
        for (x in left) settle(x)
    }

    /** Backspace right after the swipe removed the word: it teaches nothing for that word; it waits for the word typed or swiped in its place, which it teaches if the trace fits it ([fits]) */
    @JvmStatic fun deleted() {
        finishDeleted()
        val d = pending
        pending = null
        if (d != null) { d.row?.let { SwipeLog.outcome(it, SwipeLog.OUT_DELETED, 0, -2, -2) }; attempts(d).elementAtOrNull(MAX_ATTEMPTS - 1)?.earlier = null; afterDelete = d }
        count(C_DELETED); count(keptCounter(0))
    }

    /** a deleted swipe whose row waits for the next word (memory only) */
    @Volatile private var afterDelete: Decoded? = null
    /** a deleted swipe whose candidates hold the word just swiped in its place, until that swipe's [committed] */
    @Volatile private var earlier: Decoded? = null

    /**
     * A word was committed (VbCollect.onCommit, main thread): if a swiped word was just deleted, this is what came in its place: typed by taps or
     * swiped again ([batch]), and the words kept before see one more word. Its rank among the deleted swipe's candidates goes into that swipe's row; if the search had not found it, whether it is in
     * the lexicons and its shape and language-model scores for that trace (computed off the main thread). The word itself is not kept.
     */
    @JvmStatic fun wordCommitted(word: String, batch: Boolean) {
        val w = word.trim().lowercase(Locale.ROOT).replace('\u2019', '\'')
        val isWord = w.isNotEmpty() && w.all { it.isLetter() || it == '\'' }
        val done = ArrayList<Waiting>()
        synchronized(waiting) {
            // a re-opened swiped word: committed as it was it goes on waiting; anything else is what it was changed into
            val x = waiting.lastOrNull { it.reopened }
            if (x != null && x.word == w) x.reopened = false
            else if (x != null) { waiting.remove(x); done += x }
            for (o in waiting) if (o !== x) o.later++
            while (waiting.isNotEmpty() && waiting.first().later >= WINDOW && !waiting.first().reopened) done += waiting.removeFirst()
        }
        for (x in done) if (x.reopened) fixed(x, w) else settle(x)
        afterDeleted(w, isWord, batch)
    }

    private fun afterDeleted(w: String, isWord: Boolean, batch: Boolean) {
        val d = afterDelete ?: return
        afterDelete = null
        if (batch) earlier = d   // judged by the word that stands in the end (settle)
        else if (isWord && attempts(d).any { it.meant(w) }) synchronized(waiting) { waiting.addLast(Waiting(d, w, 0, 0, null)) }
        val r = d.row ?: return
        if (!isWord) { submit(r); return }   // not a word (punctuation, digits): the row stays "deleted"
        val rank = d.rankOf(w)
        SwipeLog.outcome(r, if (batch) SwipeLog.OUT_RESWIPED else SwipeLog.OUT_RETYPED, 0, rank, d.words.indexOf(w))
        if (rank >= 0) { submit(r); return }
        val job = Runnable {
            try {
                val sc = scoreWord(d, w)
                SwipeLog.finalScores(r, sc.first, sc.second, sc.third)
            } catch (_: Throwable) {}
            submit(r)
        }
        if (inlineForTest) job.run() else VbCollect.background(job)
    }

    /** a deleted swipe's row that nothing came after (field ended, another swipe): stored as "deleted" */
    private fun finishDeleted() { afterDelete?.row?.let { submit(it) }; afterDelete = null }

    /** In the lexicons; the shape log-likelihood of [w] for the swipe's trace (null: no path); its language-model score in the swipe's context. */
    private fun scoreWord(d: Decoded, w: String): Triple<Boolean, Double?, Double?> = synchronized(lock) {
        val dec = decoder ?: return Triple(false, null, null)
        val inLex = dec.lex.indexOf(w) >= 0 || (dec.userLex?.indexOf(w) ?: -1) >= 0
        val shape = dec.shapeOf(d.trace, w)?.takeIf { it.isFinite() }
        // the background alone: a personal weight is relative to the other candidates, there are none here
        val lmScore = ((lm as? PersonalLm)?.base ?: lm)?.score(d.context, listOf(w))?.getOrNull(0)?.takeIf { it.isFinite() }
        Triple(inLex, shape, lmScore)
    }

    private fun submit(r: IntArray) { if (logForTest) rowsForTest.add(r.clone()) else try { VbCollect.swipeLogRow(r, inlineForTest) } catch (_: Throwable) {} }
    /** tests: the rows that would have been stored */
    @JvmField val rowsForTest = java.util.Collections.synchronizedList(ArrayList<IntArray>())

    /** A field's end or the keyboard hidden: nothing waits longer (before the collection's own field end, which closes the gate). */
    @JvmStatic fun fieldEnded() = flush(true)

    /** tests: every counter this object counted, in order */
    @JvmField val countsForTest = java.util.Collections.synchronizedList(ArrayList<String>())

    @Volatile @JvmField var trackCountsForTest = false

    private fun count(name: String) {
        if (trackCountsForTest) countsForTest.add(name)
        if (name.startsWith("swipe.kept") || name == C_DELETED) outcomesForTest.add(name)
        try { VbCollect.countOnly(name) } catch (_: Throwable) {}
    }

    fun reset() {
        synchronized(lock) { decoder = null; decLex = null; decGeom = null; decParams = null; lm = null; lmLex = null; lmAsset = null; geomKb = null; geom = null; keyGeom = null }
        last = null; pending = null; afterDelete = null; earlier = null; synchronized(waiting) { waiting.clear() }; rowsForTest.clear(); noWaitUntil = 0L; waitMsForTest = -1L
    }
}

/** Which typing rules of the swipe path depend on the language: the automatic "I" forms are English only (the typing path guards them the same way, Suggest). */
object SwipeLanguage {
    /** whether the automatic "I" applies to swiped words in [locale], given the setting [autoI] */
    @JvmStatic fun autoI(autoI: Boolean, locale: java.util.Locale): Boolean = autoI && locale.language == "en"
}
