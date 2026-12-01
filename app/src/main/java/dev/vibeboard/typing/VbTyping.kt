// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.latin.CapsMode
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestionResults
import java.util.Locale

/**
 * Pure logic behind the Vibeboard typing features. Suggest calls into this, so that the suggestion strip and the
 * word that is committed always come out of the same SuggestedWords.
 */
object VbTyping {
    private val I_SUFFIXES = setOf("", "'m", "'ll", "'ve", "'d")

    /** "I", "I'm", "I'll", "I've", "I'd" for a (lowercase) i, i'm, i'll, i've, i'd, with the typed apostrophe; null for any other word */
    fun automaticIForm(word: String): String? {
        if (word.isEmpty() || word[0] != 'i') return null
        val suffix = word.substring(1)
        return if (suffix.replace('’', '\'') in I_SUFFIXES) "I$suffix" else null
    }

    /**
     * Whether suggestions for [typedWord] have to be lower-cased: the user typed no capital, and Shift, caps lock or
     * automatic capitalization are not active for this word (a typed capital always means the normal behavior).
     */
    fun mustKeepLowercase(typedWord: String, capsMode: CapsMode) = when (capsMode) {
        CapsMode.OFF -> typedWord.none { it.isUpperCase() }
        // Shift or an automatic capital at the word start: the capital is the shift state's, not a word the user spelled with a capital; the words are
        // chosen and ranked in lower case as without Shift, and the shift state only sets their case at the end ([applyShiftCase])
        CapsMode.MANUAL, CapsMode.AUTO -> typedWord.drop(1).none { it.isUpperCase() }
        else -> false
    }

    /**
     * [word] in the case of the shift state [mode]: Caps Lock (manual or automatic) all capitals; Shift or an automatic capital the first letter, unless
     * the word has a capital after its first letter (a learned or mixed form such as "iPhone", "LLMs" keeps its form); off: unchanged.
     */
    fun shiftCase(word: String, mode: CapsMode, locale: Locale): String = when (mode) {
        CapsMode.MANUAL_LOCKED, CapsMode.AUTO_LOCKED -> word.uppercase(locale)
        CapsMode.MANUAL, CapsMode.AUTO -> if (word.isEmpty() || word.drop(1).any { it.isUpperCase() }) word
            else word.substring(0, 1).uppercase(locale) + word.substring(1)
        else -> word
    }

    /**
     * Every strip entry from index [from] on in the case of the shift state [mode] ([shiftCase]), whatever source added it (the keyboard's words, the
     * decoder's, learned corrections and forms, splits, completions), so that Shift and Caps Lock change the case of what the strip shows and not which words it
     * shows; shortcut expansions and app-defined entries stay exactly as written. Exact duplicates that the case makes are removed (the first is kept).
     */
    fun applyShiftCase(suggestions: MutableList<SuggestedWordInfo>, mode: CapsMode, locale: Locale, from: Int = 1, asIs: Collection<String> = emptyList()) {
        if (mode == CapsMode.OFF) return
        val seen = HashSet<String>()
        var i = from
        while (i < suggestions.size) {
            val info = suggestions[i]
            val keep = info.isKindOf(SuggestedWordInfo.KIND_SHORTCUT) || info.isKindOf(SuggestedWordInfo.KIND_APP_DEFINED) || info.word in asIs
            val w = if (keep) info.word else shiftCase(info.word, mode, locale)
            if (!seen.add(w)) { suggestions.removeAt(i); continue }
            if (w != info.word) suggestions[i] = info.copy(word = w)
            i++
        }
    }

    /**
     * Whether the TEXT asks for a capital where the next word goes (a sentence, line or field start with automatic capitalization on): [autoCapsState] is
     * InputLogic.getCurrentAutoCapsState (a TextUtils.CAP_MODE_* value, 0 = no), which reads the text and the setting, never the keyboard's shift state. The
     * predictions (which words, in which order, from which index) depend on this and not on Shift.
     */
    @JvmStatic fun textAsksCapital(autoCapsState: Int): Boolean = autoCapsState != 0

    /**
     * Next-word predictions (index 0 shown) in the case of the shift state [mode] ([applyShiftCase]): Shift the first letter, Caps Lock (manual or automatic)
     * all capitals, whatever source the words come from; the same words in the same order as without Shift.
     */
    @JvmStatic fun predictionsInCase(words: helium314.keyboard.latin.suggestions.SuggestedWords, mode: CapsMode, locale: Locale): helium314.keyboard.latin.suggestions.SuggestedWords {
        if (mode == CapsMode.OFF) return words
        val list = ArrayList(words.suggestedWordInfoList)
        applyShiftCase(list, mode, locale, 0)
        return helium314.keyboard.latin.suggestions.SuggestedWords(list, words.rawSuggestions, words.typedWordInfo, words.typedWordValid, words.willAutoCorrect,
            words.isObsoleteSuggestions, words.inputStyle, words.sequenceNumber)
    }

    /**
     * The suggestions [words] of a finished word [inEditor] in the case of the shift state [mode], where nothing computes them anew (a word re-opened from the word
     * memory, a swiped word): laid out like those of a typed word, the word as it stands first (not shown), the word in its new case in the middle, the others after
     * it. [autoCorrect]: Space is to insert the new case. [asIs]: entries that keep their form, as e-mail addresses do. Without Shift or Caps Lock: [words].
     */
    @JvmStatic @JvmOverloads fun wordInCase(words: SuggestedWords, inEditor: String, mode: CapsMode, locale: Locale, autoCorrect: Boolean, asIs: Collection<String> = emptyList()): SuggestedWords {
        if (mode != CapsMode.MANUAL && mode != CapsMode.MANUAL_LOCKED) return words
        val info = words.suggestedWordInfoList.firstOrNull { it.word == inEditor } ?: words.typedWordInfo?.takeIf { it.word == inEditor } ?: return words
        val cased = shiftCase(inEditor, mode, locale)
        val list = arrayListOf(info, info.copy(word = cased))
        words.suggestedWordInfoList.filterTo(list) { it.word != inEditor }
        applyShiftCase(list, mode, locale, 1, asIs + list.map { it.word }.filter { AddressRule.isEmailEntry(it) })
        return SuggestedWords(list, words.rawSuggestions, info, words.typedWordValid, autoCorrect && cased != inEditor, false, InputStyle.TYPING, words.sequenceNumber)
    }

    /** whether [shown] is [word] as [wordInCase] may show it */
    @JvmStatic fun isCaseOf(shown: String, word: String, locale: Locale): Boolean =
        shown == word || shown == shiftCase(word, CapsMode.MANUAL, locale) || shown == shiftCase(word, CapsMode.MANUAL_LOCKED, locale)

    /** whether [word] has a capital after its first character */
    @JvmStatic fun capitalInside(word: String): Boolean = word.drop(1).any { it.isUpperCase() }

    /**
     * Whether Shift or Caps Lock now is a press after the last letter of [typed]: the letter is no capital. (Caps Lock on while the word is typed is the case the word is typed in.)
     */
    @JvmStatic fun shiftAfterWord(typed: String): Boolean = typed.lastOrNull { it.isLetter() }?.isUpperCase() == false

    /**
     * [info] without capitals, except for the I forms if [keepIForms] (automatic I is on); shortcut expansions are
     * exactly what the user wrote.
     */
    fun lowercase(info: SuggestedWordInfo, defaultLocale: Locale, keepIForms: Boolean, keepMixed: Boolean = false): SuggestedWordInfo {
        if (info.isKindOf(SuggestedWordInfo.KIND_SHORTCUT) || info.isKindOf(SuggestedWordInfo.KIND_APP_DEFINED)) return info
        val word = info.word
        if (word.none { it.isUpperCase() }) return info
        // under Shift: a written form with a capital after its first letter (McDonald's, iPhone, NASA) keeps it; the shift state only adds the first capital
        if (keepMixed && word.drop(1).any { it.isUpperCase() }) return info
        val lowered = (if (keepIForms) automaticIForm(word.lowercase(Locale.ROOT)) else null)
            ?: word.lowercase(info.sourceDict.mLocale ?: defaultLocale)
        return if (lowered == word) info else info.copy(word = lowered)
    }

    fun lowercase(words: MutableList<SuggestedWordInfo>, defaultLocale: Locale, keepIForms: Boolean) {
        for (i in words.indices) words[i] = lowercase(words[i], defaultLocale, keepIForms)
    }

    fun lowercase(results: SuggestionResults, defaultLocale: Locale, keepIForms: Boolean, keepMixed: Boolean = false): SuggestionResults {
        val lowered = SuggestionResults(results.capacity, results.ngramContext, results.firstSuggestionExceedsConfidenceThreshold)
        results.forEach { lowered.add(lowercase(it, defaultLocale, keepIForms, keepMixed)) }
        return lowered
    }

    /**
     * Puts the learned capital form (see [LearnedCapitals]) on the lower-case words of the finished [suggestions], so what the strip
     * shows and what is committed come out in the user's form. The typed word itself ([typedWord], also where it is offered again
     * next to an autocorrection) stays as typed: that is what one tap restores. Ranking and autocorrection decisions are made before,
     * on lower-case words.
     */
    fun showLearnedForms(suggestions: MutableList<SuggestedWordInfo>, typedWord: String) {
        for (i in suggestions.indices) {
            val info = suggestions[i]
            if (info.isKindOf(SuggestedWordInfo.KIND_SHORTCUT)
                || info.isKindOf(SuggestedWordInfo.KIND_APP_DEFINED) || info.word == typedWord) continue
            val form = (LearnedCapitals.formFor(info.word) ?: LearnedCapitals.compoundFormFor(info.word))?.takeIf { it != info.word && info.word.none { c -> c.isUpperCase() } } ?: continue
            suggestions[i] = info.copy(word = form)
        }
    }

    /** the correction that has to be committed for [typedWord] whatever the dictionary says, or null */
    fun forcedCorrection(typedWord: String, settings: VbTypingSettings, isEnglish: Boolean, capsOff: Boolean = true): SuggestedWordInfo? {
        if (settings.expandShortcutsActive) {
            val expansion = TextReplacements.expansionFor(typedWord)
            if (expansion != null && expansion != typedWord)
                return SuggestedWordInfo(expansion, "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_SHORTCUT,
                    Dictionary.DICTIONARY_USER_SHORTCUT, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        }
        if (settings.autoIActive && isEnglish) {
            val iForm = automaticIForm(typedWord)
            if (iForm != null)
                return SuggestedWordInfo(iForm, "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_CORRECTION,
                    Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        }
        // a word typed in lower case that the user has learned to capitalize (see LearnedCapitals)
        val learned = if (capsOff) settings.learnedFormFor(typedWord) else null
        if (learned != null)
            return SuggestedWordInfo(learned, "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_CORRECTION,
                Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        return null
    }

    /**
     * Arranges [suggestions] (index 0 is the typed word, which the strip does not show) so that [forced] is the
     * autocorrection (index 1, middle of the strip) and the typed word is next to it (index 2).
     * An existing suggestion for the same word is reused.
     */
    fun putAutoCorrection(suggestions: MutableList<SuggestedWordInfo>, forced: SuggestedWordInfo, typedWord: SuggestedWordInfo) {
        if (suggestions.isEmpty()) return
        val existing = suggestions.firstOrNull { it.word == forced.word && !it.isKindOf(SuggestedWordInfo.KIND_TYPED) }
        val head = suggestions[0]
        val rest = suggestions.drop(1).filter { it.word != forced.word && it.word != typedWord.word }
        suggestions.clear()
        suggestions.add(head)
        suggestions.add(existing ?: forced)
        suggestions.add(typedWord)
        suggestions.addAll(rest)
    }
}

/** The strip arrangements of the word decoder's decision (see dev.vibeboard.shadow.LiveDecoder). */
object VbDecoderStrip {
    /** The decoder's word as it is committed: the automatic I forms, if that is on (a decoder word is lower case, apart from what the caps mode asked for). */
    fun decoderWord(word: String, autoI: Boolean): String =
        if (autoI) word.split(" ").joinToString(" ") { VbTyping.automaticIForm(it.lowercase()) ?: it } else word

    /** The decoder keeps the typed string: it is the middle suggestion (what Space inserts); the keyboard's own words follow, a correction it would have made among them. */
    fun putKeptLiteral(suggestions: MutableList<SuggestedWordInfo>, typedWord: SuggestedWordInfo) {
        if (suggestions.isEmpty()) return
        val head = suggestions[0]
        val rest = suggestions.drop(1).filter { it.word != typedWord.word }
        suggestions.clear()
        suggestions.add(head)
        suggestions.add(typedWord)
        suggestions.addAll(rest)
    }

    /** The decoder's next words go ahead of the keyboard's, from index [from] on, unless they are in the list already (whatever the case). */
    fun putAlternatives(suggestions: MutableList<SuggestedWordInfo>, words: List<String>, from: Int) {
        var at = from.coerceAtMost(suggestions.size)
        for ((i, w) in words.withIndex()) {
            if (suggestions.any { it.word.equals(w, ignoreCase = true) }) continue
            suggestions.add(at++, SuggestedWordInfo(w, "", SuggestedWordInfo.MAX_SCORE - 1 - i, SuggestedWordInfo.KIND_CORRECTION,
                Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE))
        }
    }


    /** [word] offered at index [at] (a learned capital form that is not applied: LearnedCapitals.offeredFor), unless the list has it in exactly this form */
    fun putOffer(suggestions: MutableList<SuggestedWordInfo>, word: String, at: Int) {
        if (suggestions.isEmpty() || suggestions.drop(1).any { it.word == word }) return
        suggestions.add(at.coerceIn(1, suggestions.size), SuggestedWordInfo(word, "", SuggestedWordInfo.MAX_SCORE - 1, SuggestedWordInfo.KIND_CORRECTION,
            Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE))
    }

    /** [words] at index [from] on, in order; an entry already in the list later (whatever the case) is moved there instead of being skipped (compound completions) */
    fun putFirst(suggestions: MutableList<SuggestedWordInfo>, words: List<String>, from: Int) {
        var at = from.coerceIn(1, maxOf(1, suggestions.size))
        for ((i, w) in words.withIndex()) {
            if (suggestions.take(at).drop(1).any { it.word.equals(w, ignoreCase = true) }) continue
            val j = (at until suggestions.size).firstOrNull { suggestions[it].word.equals(w, ignoreCase = true) && !suggestions[it].isKindOf(SuggestedWordInfo.KIND_TYPED) }
            val info = if (j != null) suggestions.removeAt(j) else SuggestedWordInfo(w, "", SuggestedWordInfo.MAX_SCORE - 1 - i, SuggestedWordInfo.KIND_CORRECTION,
                Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
            suggestions.add(at.coerceAtMost(suggestions.size), info); at++
        }
    }
    fun correction(word: String) = SuggestedWordInfo(word, "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_CORRECTION,
        Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
}
