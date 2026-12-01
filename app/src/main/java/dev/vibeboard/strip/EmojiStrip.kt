// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.PunctuationSuggestions
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords

/**
 * "Emoji for what you type" (setting `vb_emoji_suggestions`): when the word typed, or about to be typed, has an emoji ([EmojiWords]), the emoji takes the right slot of the
 * suggestion strip, the third suggestion's; there is never more than one emoji in the strip.
 *
 * Only what is DRAWN changes: the list of suggestions, its order, the autocorrection and what Space inserts are the same with and without it, and the word whose slot the
 * emoji takes is the first one of the long-press panel. A tap on the emoji replaces the word being typed (and the words before it when they are one phrase with it: "birthday
 * cake"); after the word (a Space was typed, or a swiped word) it is inserted behind it.
 */
object EmojiStrip {
    const val PREF = "vb_emoji_suggestions"
    const val DEFAULT = true

    /** [info]: the strip entry; [before]: how many characters in front of the word being typed a tap replaces too */
    class Shown(val info: SuggestedWordInfo, val before: Int)

    /** an emoji and how many characters in front of the word being typed belong to its phrase */
    class Match(val emoji: String, val before: Int)

    /** letters that are typed before a word that is only offered counts as about to be typed */
    private const val MIN_TYPED = 2
    private val wordsBefore = Regex("(?:[\\p{L}]+(?:['’][\\p{L}]+)* )+$")

    /**
     * The emoji for a word being typed. [typed]: as typed; [center]: what Space inserts; [offered]: the other words in the strip; [textBefore]: the text in front of
     * the word. What Space inserts comes first, then what was typed, then the completions of it; the longest phrase first.
     */
    @JvmStatic fun whileTyping(typed: String, center: String?, offered: List<String>, textBefore: CharSequence): Match? {
        val candidates = LinkedHashSet<String>()
        if (center != null) candidates += center
        candidates += typed
        if (typed.length >= MIN_TYPED) offered.filterTo(candidates) { it.length > typed.length && it.startsWith(typed, ignoreCase = true) }
        val before = phraseStarts(textBefore)
        for (c in candidates) longest(before, c)?.let { return it }
        return null
    }

    /** The emoji after a finished word: [textBefore] ends with it and one space; or for the word that comes next most likely ([next]). */
    @JvmStatic fun afterWord(textBefore: CharSequence, next: String?): Match? {
        val words = phraseStarts(textBefore)
        for (p in words) EmojiWords.lookup(p.trimEnd())?.let { return Match(it, 0) }
        return next?.let { n -> longest(words, n) }?.let { Match(it.emoji, 0) }
    }

    private fun longest(before: List<String>, word: String): Match? {
        for (p in before) if (p.isNotEmpty()) EmojiWords.lookup(p + word)?.let { return Match(it, p.length) }
        return EmojiWords.lookup(word)?.let { Match(it, 0) }
    }

    /** the last words of [text], each with the space after it, where only single spaces separate them and the cursor */
    private fun phraseStarts(text: CharSequence): List<String> {
        val run = wordsBefore.find(text.subSequence(maxOf(0, text.length - 64), text.length))?.value ?: return emptyList()
        val ws = run.dropLast(1).split(' ')
        return (minOf(EmojiWords.MAX_WORDS - 1, ws.size) downTo 1).map { ws.takeLast(it).joinToString(" ", postfix = " ") }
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

    /** the words to the left and right of it */
    @JvmStatic fun others(words: SuggestedWords): List<String> = words.suggestedWordInfoList.drop(firstShown(words)).filterNot { it.isEmoji }.take(3).map { it.word }

    /** [words] as the strip draws them: without emoji of their own, as at most one is shown, in its own slot (the typed word, first and hidden, stays) */
    @JvmStatic fun drawn(words: SuggestedWords): SuggestedWords {
        val first = firstShown(words)
        if (words.suggestedWordInfoList.drop(first).none { it.isEmoji }) return words
        val list = words.suggestedWordInfoList.filterIndexed { i, w -> i < first || !w.isEmoji }
        return SuggestedWords(list, words.rawSuggestions, words.typedWordInfo, words.typedWordValid, words.willAutoCorrect, words.isObsoleteSuggestions, words.inputStyle, words.sequenceNumber)
    }

    /**
     * The first emoji among the entries of [words] that the strip would show (an emoji dictionary and the user's history have some): it is the one when no word has one.
     * [anywhere]: also further down, for the languages without a list here, where an installed emoji dictionary has the emoji of the word typed.
     */
    @JvmStatic fun ownEmoji(words: SuggestedWords, anywhere: Boolean): SuggestedWordInfo? {
        val shown = words.suggestedWordInfoList.drop(firstShown(words))
        return (if (anywhere) shown else shown.take(3)).firstOrNull { it.isEmoji }
    }

    /** an emoji the user's own history predicts comes before the one of a word */
    @JvmStatic fun learned(info: SuggestedWordInfo?) = info != null && info.sourceDict.mDictType == Dictionary.TYPE_USER_HISTORY

    @JvmStatic fun entry(emoji: String): SuggestedWordInfo = SuggestedWordInfo(emoji, "", 0, SuggestedWordInfo.KIND_SHORTCUT, Dictionary.DICTIONARY_HARDCODED,
        SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
}
