// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import dev.vibeboard.engine.decode.CompletionRank
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.WordChance
import kotlin.math.pow

/**
 * What an emoji is weighed against ([EmojiStrip]): the expected benefit, as between completions and corrections for the right slot ([CompletionRank]): the chance that a word is
 * the one meant times the keystrokes its entry saves. The decoder's shares of the word being typed come from the suggestion thread; memory only, for the one word, dropped with
 * the field.
 */
object EmojiWeights {
    /** [chance]: how likely each (lower-case) word is the one meant ([WordChance]); [shares]: the decoder's share of each correction alternative */
    class Word(val chance: Map<String, Double>, val shares: Map<String, Double>) {
        /** what the entry [word] saves when [typed] has been typed, null: not known */
        fun benefit(word: String, typed: String): Double? = when {
            chance.isNotEmpty() && word.startsWith(typed) -> (chance[word] ?: 0.0) * (word.length - typed.length)
            else -> shares[word]?.let { it * CompletionRank.MISS_COST }
        }
    }

    private class Decided(val typed: String, val shares: Map<String, Double>)
    @Volatile private var decided: Decided? = null

    /** the correction alternatives of [typed] with the decoder's share for each */
    @JvmStatic fun decided(typed: String, alternatives: List<String>, shares: List<Double>) {
        decided = Decided(typed, alternatives.withIndex().mapNotNull { (i, a) -> shares.getOrNull(i)?.let { a.lowercase() to it } }.toMap())
    }

    /** the sums of the lexicon in memory; made on a thread of their own, until then the words have no chances */
    @Volatile private var sums: WordChance? = null
    private val making = java.util.concurrent.atomic.AtomicBoolean(false)
    /** tests: make them at once */
    @Volatile var inlineForTest = false

    private fun sumsOf(lexicon: Lexicon): WordChance? {
        sums?.let { if (it.lex === lexicon) return it }
        if (inlineForTest) return WordChance(lexicon).also { sums = it }
        if (making.compareAndSet(false, true)) Thread({ try { sums = WordChance(lexicon) } catch (_: Throwable) { } finally { making.set(false) } }, "emoji-sums").apply { priority = Thread.MIN_PRIORITY }.start()
        return null
    }

    /** the numbers for [typed] when [center] is the word in the middle of the strip, the one that Space inserts */
    @JvmStatic fun of(typed: String, center: String?, lexicon: Lexicon?): Word {
        val from = (center ?: typed).lowercase().replace('’', '\'')
        return Word(if (lexicon == null || from.length < MIN_PREFIX) emptyMap() else sumsOf(lexicon)?.of(from) ?: emptyMap(), decided?.takeIf { it.typed == typed }?.shares ?: emptyMap())
    }

    /** the lexicon is no longer used (the switch went off): its sums go */
    @JvmStatic fun free() { sums = null }
    /** a shorter beginning says nothing about the word */
    private const val MIN_PREFIX = 2

    @JvmStatic fun forget() { decided = null; afterWord = null; afterText = null }

    // ---- how likely an emoji is at this point, by the language model

    /** whether the strip can use it ([EmojiStrip] on, English): the answers the model gives anyway are then read for it */
    @Volatile @JvmField var modelWanted = false

    /** the end of a text (lower case, without the space at its end) and how likely an emoji comes next; the newest answer only */
    private class Next(val at: Map<String, Double>)
    @Volatile private var afterWord: Next? = null
    @Volatile private var afterText: Next? = null
    private const val TAIL = 40
    private fun tail(text: CharSequence) = text.subSequence(maxOf(0, text.length - TAIL - 8), text.length).toString().trimEnd().lowercase().takeLast(TAIL)

    /** model worker: the cascade's answer about [strings] after [context], with the word-end odds [e] of each ([dev.vibeboard.glue.LlmGlue.END_ODDS] per string, -1 where unknown) */
    fun afterStrings(context: String, strings: List<String>, e: FloatArray) {
        val n = dev.vibeboard.glue.LlmGlue.END_ODDS
        val m = HashMap<String, Double>()
        for ((i, s) in strings.withIndex()) {
            val p = e.getOrNull(n * i + n - 1) ?: continue
            if (p >= 0f) m[tail(context.trimEnd() + (if (context.isBlank()) "" else " ") + s)] = p.toDouble()
        }
        if (m.isNotEmpty()) afterWord = Next(m)
    }

    /** model worker: a next-word prediction read [text] */
    fun afterText(text: String, p: Double) { if (p >= 0) afterText = Next(mapOf(tail(text) to p)) }

    /** how likely an emoji comes after [text], null if the model has not said */
    fun chanceAfter(text: CharSequence): Double? { val t = tail(text); return afterText?.at?.get(t) ?: afterWord?.at?.get(t) }

    /**
     * What the model's chance [p] of an emoji does to the worth of one. On public tweets the odds that an emoji follows a word grow with p to the power 0.5 to 0.65 where the list
     * has an emoji (docs/engine-decoder.md, section 143); [USUAL] is p at an ordinary one of those places. Which emoji the models do not know: that is the list's.
     */
    fun modelFactor(p: Double?): Double = if (p == null) 1.0 else (p.coerceAtLeast(1e-12) / USUAL).pow(POWER).coerceIn(1 / MODEL_RANGE_DOWN, MODEL_RANGE_UP)
    private const val USUAL = 6e-5
    private const val POWER = 0.6
    private const val MODEL_RANGE_DOWN = 8.0
    private const val MODEL_RANGE_UP = 4.0

    /** keystrokes that an emoji of this strength saves on average when its word is the one meant: how often one wants it, times finding it in the emoji panel; one more strength is twice that */
    fun value(strength: Double): Double = (UNIT * 2.0.pow(strength)).coerceAtMost(MAX_VALUE)
    private const val UNIT = 0.05
    private const val MAX_VALUE = 3.0

    /** an emoji worth less than this is not shown, even where the slot is free */
    const val MIN_VALUE = 0.25

    /** what an entry of the strip is worth that has no number of its own: another word of the keyboard's dictionary, the third next word (a chance of about one in twenty, five letters) */
    const val OTHER_WORD = 0.15
    const val NEXT_WORD = 0.25

    /** the chance of the word in the middle, and of the typed string next to it, where the lexicon has no word that begins so (slang, names) or is not in memory */
    const val CENTER_CHANCE = 0.7
    const val TYPED_CHANCE = 0.2

    /** the strength of an emoji that an installed emoji dictionary has for the word (languages without a list here) */
    const val DICTIONARY_STRENGTH = 2.6

    /** the emoji the user has used lately weigh more: the first [RECENT] of the panel's recent ones twice, the others one and a half times */
    const val RECENT = 20
    fun recentFactor(position: Int) = if (position < 0) 1.0 else if (position < RECENT) 2.0 else 1.5
}
