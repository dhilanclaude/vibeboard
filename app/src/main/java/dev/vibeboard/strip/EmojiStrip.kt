// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.PunctuationSuggestions
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords

/**
 * Emoji in the suggestion strip (HeliBoard's setting "Suggest emojis"): when a word that is typed, or likely to be typed, has an emoji ([EmojiWords]), the emoji competes with the
 * words for the right slot of the strip, the third suggestion's, and is shown if it is worth more than the word there ([EmojiWeights]). There is never more than one.
 *
 * Only what is DRAWN changes: the list of suggestions, its order, the autocorrection and what Space inserts are the same with and without it, and the word whose slot the
 * emoji takes is the first one of the long-press panel. A tap on the emoji replaces the word being typed (and the words before it when they are one phrase with it: "birthday
 * cake"); after the word (a Space was typed, or a swiped word) it is inserted behind it.
 */
object EmojiStrip {
    /** [info]: the strip entry; [before]: how many characters in front of the word being typed a tap replaces too */
    class Shown(val info: SuggestedWordInfo, val before: Int)

    /** an emoji, how many characters in front of the word being typed belong to its phrase, and what it is worth in the strip */
    class Match(val emoji: String, val before: Int, val worth: Double)

    /** letters that are typed before a word that is only likely counts */
    private const val MIN_TYPED = 2
    private val wordsBefore = Regex("(?:[\\p{L}]+(?:['’][\\p{L}]+)* )+$")

    /**
     * The emoji that is worth most while [typed] is being typed. [center]: the word in the middle of the strip; [weights]: the numbers for it;
     * [textBefore]: the text in front of the word; [recent]: the position of an emoji among the recent ones (-1: not there). The chances of words with one emoji add up.
     */
    @JvmStatic fun whileTyping(typed: String, center: String?, weights: EmojiWeights.Word, textBefore: CharSequence, recent: (String) -> Int = { -1 }): Match? {
        val chance = LinkedHashMap<String, Double>()
        fun of(w: String, otherwise: Double) { chance.getOrPut(w.lowercase()) { weights.chance[w.lowercase()] ?: otherwise } }
        if (center != null) of(center, EmojiWeights.CENTER_CHANCE)
        of(typed, EmojiWeights.TYPED_CHANCE)
        if (typed.length >= MIN_TYPED) weights.chance.keys.forEach { of(it, 0.0) }
        val before = phraseStarts(textBefore)
        val worth = LinkedHashMap<String, Double>(); val phrase = HashMap<String, Int>()
        for ((w, p) in chance) {
            val (entry, length) = longest(before, w) ?: continue
            worth.merge(entry.emoji, p * EmojiWeights.value(entry.strength) * EmojiWeights.modelFactor(EmojiWeights.chanceAfter(textBefore.toString() + w))) { a, b -> a + b }
            phrase.merge(entry.emoji, length) { a, _ -> a }   // the most likely word's phrase: the middle one and the typed one come first
        }
        return best(worth.map { (e, v) -> Match(e, phrase.getValue(e), v * EmojiWeights.recentFactor(recent(e))) })
    }

    /** The emoji after a finished word: [textBefore] ends with it and one space; the longest phrase that has one. */
    @JvmStatic fun afterWord(textBefore: CharSequence, recent: (String) -> Int = { -1 }): Match? {
        val entry = phraseStarts(textBefore).firstNotNullOfOrNull { EmojiWords.lookup(it.trimEnd()) } ?: return null
        return best(listOf(Match(entry.emoji, 0, EmojiWeights.value(entry.strength) * EmojiWeights.modelFactor(EmojiWeights.chanceAfter(textBefore)) * EmojiWeights.recentFactor(recent(entry.emoji)))))
    }

    private fun best(all: List<Match>) = all.maxByOrNull { it.worth }?.takeIf { it.worth >= EmojiWeights.MIN_VALUE }

    private fun longest(before: List<String>, word: String): Pair<EmojiWords.Entry, Int>? {
        if (EmojiWords.endsPhrase(word.lowercase().replace('’', '\''))) for (p in before) EmojiWords.lookup(p + word)?.let { return it to p.length }
        return EmojiWords.lookup(word)?.let { it to 0 }
    }

    /** the last words of [text], each with the space after it, where only single spaces separate them and the cursor */
    private fun phraseStarts(text: CharSequence): List<String> {
        val run = wordsBefore.find(text.subSequence(maxOf(0, text.length - 64), text.length))?.value ?: return emptyList()
        val ws = run.dropLast(1).split(' ')
        return (minOf(EmojiWords.MAX_WORDS, ws.size) downTo 1).map { ws.takeLast(it).joinToString(" ", postfix = " ") }
    }

    /** what the word is worth that the strip shows in its right slot while [typed] is being typed (empty: the next word); 0: none there */
    @JvmStatic fun slotWorth(words: SuggestedWords, typed: String, weights: EmojiWeights.Word?): Double {
        val w = words.suggestedWordInfoList.drop(firstShown(words)).filterNot { it.isEmoji }.getOrNull(2)?.word?.lowercase() ?: return 0.0
        return if (words.isPrediction) EmojiWeights.NEXT_WORD else weights?.benefit(w, typed.lowercase()) ?: EmojiWeights.OTHER_WORD
    }

    /** position of each emoji among the panel's recent ones */
    private class Recents(val raw: String?, val at: Map<String, Int>)
    @Volatile private var recents = Recents(null, emptyMap())
    @JvmStatic fun recentPosition(prefs: android.content.SharedPreferences): (String) -> Int {
        val raw = prefs.getString(helium314.keyboard.latin.settings.Settings.PREF_RECENT_EMOJIS, null)
        if (raw != recents.raw) recents = Recents(raw, helium314.keyboard.keyboard.emoji.RecentEmojis.get().withIndex().associate { it.value to it.index })
        val at = recents.at
        return { at[it] ?: -1 }
    }

    /** whether an emoji may take a slot of [words]: typed words, swiped words and predictions; not the punctuation, the user's own start suggestions or an app's entries */
    @JvmStatic fun applies(words: SuggestedWords): Boolean = words !is PunctuationSuggestions && words !is dev.vibeboard.start.StartSuggestions
        && words.inputStyle != InputStyle.APPLICATION_SPECIFIED && words.inputStyle != InputStyle.UPDATE_BATCH
        && !(words.willAutoCorrect && words.suggestedWordInfoList.getOrNull(1)?.isEmoji == true) // a text replacement that Space inserts: it stays in the middle

    /** the index of the first entry that the strip shows: the typed word in front of the others is not shown */
    private fun firstShown(words: SuggestedWords) = if (words.inputStyle == InputStyle.TYPING || words.inputStyle == InputStyle.TAIL_BATCH) 1 else 0

    /** the word in the middle of the strip: what Space inserts, or the most likely next word */
    @JvmStatic fun center(words: SuggestedWords): String? = words.suggestedWordInfoList.getOrNull(firstShown(words).coerceAtLeast(if (words.willAutoCorrect) 1 else 0))
        ?.takeUnless { it.isEmoji }?.word

    /** [words] as the strip draws them: without emoji of their own, as at most one is shown, in its own slot (the typed word, first and hidden, stays) */
    @JvmStatic fun drawn(words: SuggestedWords): SuggestedWords {
        val first = firstShown(words)
        if (words.suggestedWordInfoList.drop(first).none { it.isEmoji }) return words
        val list = words.suggestedWordInfoList.filterIndexed { i, w -> i < first || !w.isEmoji }
        return SuggestedWords(list, words.rawSuggestions, words.typedWordInfo, words.typedWordValid, words.willAutoCorrect, words.isObsoleteSuggestions, words.inputStyle, words.sequenceNumber)
    }

    /** the emoji the user's own words give (a shortcut of the personal dictionary, a next word of the history), where the strip would show it: it comes before all others */
    @JvmStatic fun ownEmoji(words: SuggestedWords): SuggestedWordInfo? =
        words.suggestedWordInfoList.drop(firstShown(words)).take(3).firstOrNull { it.isEmoji && it.sourceDict.mDictType != Dictionary.TYPE_EMOJI }

    /** the first emoji an installed emoji dictionary gives, wherever it is in the list (for the languages without a list here) */
    @JvmStatic fun dictionaryEmoji(words: SuggestedWords): SuggestedWordInfo? = words.suggestedWordInfoList.firstOrNull { it.isEmoji && it.sourceDict.mDictType == Dictionary.TYPE_EMOJI }

    @JvmStatic fun entry(emoji: String): SuggestedWordInfo = SuggestedWordInfo(emoji, "", 0, SuggestedWordInfo.KIND_SHORTCUT, Dictionary.DICTIONARY_HARDCODED,
        SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
}
