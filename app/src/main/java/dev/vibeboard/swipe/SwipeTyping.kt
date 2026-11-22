// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.AssetLm
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.UnigramLm
import dev.vibeboard.engine.swipe.SwipeDecoder
import dev.vibeboard.engine.swipe.SwipeParams
import dev.vibeboard.engine.swipe.SwipeTrace
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.ShadowTouch
import dev.vibeboard.shadow.UserDict
import dev.vibeboard.typing.LearnedCapitals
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
 * one (vbCommitSwipe). Privacy: the trace lives only for the duration of the call; what is recorded is counters and the decode time.
 */
object SwipeTyping {
    const val BEAM = 400
    const val SUGGESTIONS = 3

    // counters (numbers only)
    const val C_MADE = "swipe.made"
    const val C_NO_RESULT = "swipe.no_result"
    const val C_DELETED = "swipe.deleted"
    fun keptCounter(slot: Int) = when (slot) { 1 -> "swipe.kept.first"; 2 -> "swipe.kept.second"; 3 -> "swipe.kept.third"; else -> "swipe.kept.none" }
    const val T_DECODE = "swipe_decode"

    private val lock = Any()
    private var decoder: SwipeDecoder? = null
    private var decLex: Lexicon? = null
    private var decGeom: KeyboardGeometry? = null
    private var lm: LanguageModel? = null
    private var lmLex: Lexicon? = null
    private var lmAsset: NgramAsset? = null
    private var geomKb: Keyboard? = null
    private var geom: KeyboardGeometry? = null

    /** tests: the geometry to decode with (the test keyboard has no keys) */
    @Volatile @JvmField var geometryForTest: KeyboardGeometry? = null
    /** tests: what happened to each swiped word (the counter names, in order) */
    @JvmField val outcomesForTest = java.util.Collections.synchronizedList(ArrayList<String>())
    @Volatile @JvmField var decodesForTest = 0

    fun params() = SwipeParams().also { it.beam = BEAM }

    /** The suggestions for a batch input (a gesture); empty for the updates during the gesture, a password field, or a trace that is not a swipe. */
    @JvmStatic fun suggestions(composer: WordComposer, ngramContext: NgramContext, keyboard: Keyboard, inputStyle: InputStyle, sequenceNumber: Int,
                               capsMode: CapsMode, locale: Locale, user: UserDict?): SuggestedWords {
        if (inputStyle != InputStyle.TAIL_BATCH) return SuggestedWords.emptyInstance
        val sv = Settings.getValues()
        if (sv.mInputAttributes.mIsPasswordField) return SuggestedWords.emptyInstance
        val words = try { decode(composer.inputPointers, ngramContext, keyboard, user) } catch (_: Throwable) { Timing.record("swipe_failed", 0f, 1); null }
        if (words.isNullOrEmpty()) { count(C_NO_RESULT); return SuggestedWords.emptyInstance }
        val out = ArrayList<SuggestedWordInfo>(words.size)
        for (w in words) {
            val shown = form(w, capsMode, locale, sv.mVbTyping.autoIActive, sv.mVbTyping.learnedCapitalsActive)
            if (out.any { it.word == shown }) continue
            out += SuggestedWordInfo(shown, "", SuggestedWordInfo.MAX_SCORE - out.size, SuggestedWordInfo.KIND_CORRECTION, Dictionary.DICTIONARY_USER_TYPED,
                SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        }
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

    private fun decode(p: InputPointers, ngramContext: NgramContext, keyboard: Keyboard, user: UserDict?): List<String>? {
        val n = p.pointerSize
        if (n < 2) return null
        val kg = geometryForTest ?: geometryOf(keyboard) ?: return null
        val parts = DecoderShadow.lexiconParts() ?: return null
        val lexicon = parts.lexicon
        val uw = if (user != null) DecoderShadow.userWords(lexicon, user) else null
        val context = if (parts.asset != null) LiveDecoder.contextFrom(ngramContext.extractPrevWordsContextArray()) else emptyList()
        val pad = VbTouch.viewPadding()
        val xs = IntArray(n) { p.xCoordinates[it] - pad[0] }
        val ys = IntArray(n) { p.yCoordinates[it] - pad[1] }
        val ts = IntArray(n) { p.times[it] }
        return synchronized(lock) {
            var d = decoder
            if (d == null || decLex !== lexicon || decGeom !== kg) {
                d = SwipeDecoder(lexicon, kg, params()); decoder = d; decLex = lexicon; decGeom = kg
            }
            if (d.userLex !== uw) d.userLex = uw
            var m = lm
            if (m == null || lmLex !== lexicon || lmAsset !== parts.asset) {
                m = parts.asset?.let { AssetLm(it, lexicon, parts.chars) } ?: UnigramLm(lexicon, parts.chars)
                lm = m; lmLex = lexicon; lmAsset = parts.asset
            }
            val t0 = System.nanoTime()
            val r = d.decode(SwipeTrace(xs, ys, ts), context, m, SUGGESTIONS)
            Timing.record(T_DECODE, (System.nanoTime() - t0) / 1e6f, 1)
            decodesForTest++
            r.map { it.word }
        }
    }

    private fun geometryOf(kb: Keyboard): KeyboardGeometry? = synchronized(lock) {
        if (kb === geomKb) return geom
        val g = VbTouch.geometryFor(kb)?.let { ShadowTouch.keyboardGeometry(it) }?.takeIf { ShadowTouch.usable(it) }
        geomKb = kb; geom = g
        return g
    }

    // ---- what became of a swiped word (InputLogic reports; counters only)

    @JvmStatic fun committed() = count(C_MADE)
    /** the word stayed (slot 1) or the strip's second or third word replaced it */
    @JvmStatic fun kept(slot: Int) = count(keptCounter(slot))
    /** Backspace right after the swipe removed the word */
    @JvmStatic fun deleted() { count(C_DELETED); count(keptCounter(0)) }

    private fun count(name: String) {
        if (name != C_MADE && name != C_NO_RESULT) outcomesForTest.add(name)
        try { VbCollect.countOnly(name) } catch (_: Throwable) {}
    }


    fun reset() { synchronized(lock) { decoder = null; decLex = null; decGeom = null; lm = null; lmLex = null; lmAsset = null; geomKb = null; geom = null } }
}
