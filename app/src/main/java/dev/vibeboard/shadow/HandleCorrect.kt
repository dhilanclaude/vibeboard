// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.CaseUtil
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.DecoderParams
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.personal.VbPersonal
import kotlin.math.ln
import kotlin.math.pow

/**
 * Handles the user has typed before (dev.vibeboard.typing.Handles: a username typed after "@"; kept by the personal store as their own class,
 * PersonalModel.forEachHandle, known from the second use or a restore). A handle being typed is corrected only toward those, never toward words:
 *
 * - Correction: the taps of a handle typed right after the "@" are decoded against the known handles alone, with the same touch model, moves and decision
 *   machinery as words ([Decoder]): a known handle's prior is its share of the known handles' use, the typed string's is [P_NEW] (a new handle, no character
 *   model: any spelling of a new handle is as likely as another), and the margin is [MARGIN]. So the typed string wins unless the touch model itself reads the
 *   taps as a known handle (a tap that landed across the border of the key it meant); a handle kept even once before is never corrected.
 * - Completions: known handles that begin with what was typed of the handle so far (most used first), then the decoder's near matches.
 *
 * Works whichever corrector acts (Suggest asks it for handles only, before the keyboard's own corrector and the decoder, which leave handles alone).
 */
object HandleCorrect {
    /** prior share of a handle never typed before among the handles typed after "@" */
    const val P_NEW = 0.05
    /** nats of the decoder's score (lm + alpha x touch) a known handle needs over the typed string */
    const val MARGIN = 1.5
    const val MAX_COMPLETIONS = 3

    class Result(val correction: String?, val completions: List<String>)

    private class Known(val stamp: Long, val all: List<Pair<String, Int>>, val lex: Lexicon?)
    /** the known tokens of each kind ('@' handles, '#' hashtags): never mixed */
    private val knownByKind = java.util.concurrent.ConcurrentHashMap<Char, Known>()

    /** the known handles, most used first, and a trie of those made of letters only (cached by the store's change count) */
    private fun knownHandles(kind: Char, m: PersonalModel? = VbPersonal.modelForUse()): Known? {
        if (m == null) return null
        val stamp = m.changeCount()
        knownByKind[kind]?.takeIf { it.stamp == stamp }?.let { return it }
        val all = ArrayList<Pair<String, Int>>()
        m.forEachHandle(kind) { h, f -> all += h to f }
        val letters = all.filter { (h, _) -> h.length >= 2 && h.all { it in 'a'..'z' } }
        // the stored frequency is 100 + 10 log2(1 + count): back to a count
        val lex = if (letters.isEmpty()) null else Lexicon(letters.map { it.first }.toTypedArray(),
            LongArray(letters.size) { 2.0.pow((letters[it].second - 100) / 10.0).toLong().coerceAtLeast(1L) }, unkMass = P_NEW)
        return Known(stamp, all.sortedByDescending { it.second }, lex).also { knownByKind[kind] = it }
    }

    /** the language model of a handle: a known handle's share (with 1 - [P_NEW]), [P_NEW] for any other string */
    private class HandleLm(private val lex: Lexicon) : LanguageModel {
        override val name = "handles"
        override fun score(context: List<String>, candidates: List<String>) =
            DoubleArray(candidates.size) { val i = lex.indexOf(candidates[it]); if (i >= 0) lex.lp[i] else ln(P_NEW) }
    }

    /** the decode of the composing handle [typed] against the known handles of [lex], or null (no taps for exactly this word, no live touch model) */
    private fun decode(lex: Lexicon, typed: String): DecodeResult? {
        val taps = VbCollect.composingTapsWhy(typed).first ?: return null
        if (taps.size != typed.length || taps.isEmpty()) return null
        val g = taps[0].geometry
        if (taps.any { it.geometry.profile != g.profile }) return null
        val st = DecoderShadow.liveState(g) ?: return null
        val xs = DoubleArray(taps.size) { taps[it].x.toDouble() }; val ys = DoubleArray(taps.size) { taps[it].y.toDouble() }
        val p = DecoderParams(alpha = LiveDecoder.ALPHA, margin = MARGIN, apostropheMargin = MARGIN, beam = LiveDecoder.BEAM, moves = st.touch.moves, allowHiddenSpace = false)
        return Decoder(lex, st.touch.model, HandleLm(lex), p).decode(xs, ys, emptyList(), null, typed.lowercase())
    }

    /**
     * Suggest, for the composing word [typed] of a handle: [prefix] is what was typed of the username before this word ("" right after the "@"; see
     * WordComposer.getVbHandlePrefix), [correct] whether a correction may be made (autocorrection on, a fresh word). Null when nothing is known.
     */
    @JvmStatic fun suggest(typed: String, prefix: String, correct: Boolean): Result? = suggest(typed, prefix, correct, '@')

    /** The same for a token of [kind] ('@' or '#'): only tokens of that kind are known to it. */
    @JvmStatic fun suggest(typed: String, prefix: String, correct: Boolean, kind: Char): Result? = try {
        val k = knownHandles(kind)
        if (k == null || k.all.isEmpty() || typed.isEmpty()) null else {
            val t = typed.lowercase(); val full = prefix.lowercase() + t
            val comp = LinkedHashSet<String>()
            for ((h, _) in k.all) if (h.length > full.length && h.startsWith(full)) comp += h.substring(prefix.length)
            var correction: String? = null
            if (prefix.isEmpty() && k.lex != null && t.length >= 2 && t.all { it in 'a'..'z' }) {
                val r = decode(k.lex, typed)
                if (r != null) {
                    if (correct && r.output != r.literal && VbPersonal.handleUses(kind, t) == 0) correction = r.output
                    for (h in r.ranked) if (!h.isLiteral && h.text != r.literal && h.text != correction) comp += h.text
                }
            }
            Result(correction?.let { CaseUtil.apply(typed, it) }, comp.filter { it != correction }.take(MAX_COMPLETIONS).map { CaseUtil.apply(typed, it) })
        }
    } catch (_: Throwable) { null }


    /** the known tokens of [kind] (the word after the sign, or "~" addresses) that begin with [prefix], most used first; the store fades old counts, so a recent use counts more */
    @JvmStatic fun learned(kind: Char, prefix: String, max: Int): List<String> = try {
        val k = knownHandles(kind)
        val p = prefix.lowercase()
        if (k == null) emptyList() else k.all.asSequence().map { it.first }.filter { it.length > p.length && it.startsWith(p) }.take(max).toList()
    } catch (_: Throwable) { emptyList() }

    private fun bare(a: String): String = a.substringAfter("://", a).removePrefix("www.")

    /** the addresses the strip offered last (InputLogic replaces the whole typed token, not only the composing word, when one of them is picked) */
    @Volatile @JvmField var offeredAddresses: Set<String> = emptySet()

    /**
     * The known addresses that complete [run] (the token typed so far, the composing word included): the run is a prefix of the address, or of the address
     * without its scheme and "www." when the run has none. Most used first. Nothing for a run shorter than 3 characters after the scheme.
     */
    @JvmStatic fun addressCompletions(run: String, max: Int): List<String> = try {
        val k = knownHandles(PersonalModel.ADDRESS_PREFIX[0])
        val r = run.lowercase(); val rb = bare(r)
        if (k == null || rb.length < 3) emptyList()
        else k.all.asSequence().map { it.first }.filter { !it.contains('@') && it.length > run.length && (it.lowercase().startsWith(r) || bare(it.lowercase()).startsWith(rb)) }.take(max).toList()
    } catch (_: Throwable) { emptyList() }

    /**
     * The known e-mail addresses that begin with [run] (the token typed so far, the composing word included), most used first: from the first character in an
     * e-mail field ([emailField]), from the third elsewhere. Nothing with "Learn e-mail addresses" off.
     */
    @JvmStatic fun emailCompletions(run: String, emailField: Boolean, max: Int): List<String> = try {
        val k = knownHandles(PersonalModel.ADDRESS_PREFIX[0], VbPersonal.modelForEmails())
        val r = run.lowercase()
        if (k == null || r.length < (if (emailField) 1 else 3)) emptyList()
        else k.all.asSequence().map { it.first }.filter { it.length > r.length && it.startsWith(r) && it.contains('@') }.take(max).toList()
    } catch (_: Throwable) { emptyList() }

    /** tests: forget the cached handles */
    fun resetForTest() { knownByKind.clear() }
}
