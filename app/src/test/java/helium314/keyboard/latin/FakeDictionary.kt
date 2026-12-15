// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.typing.TextReplacements
import dev.vibeboard.typing.VbTypingSettings

import helium314.keyboard.keyboard.Keyboard



import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWordInfo.Companion.KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION
import helium314.keyboard.latin.suggestions.SuggestedWordInfo.Companion.KIND_SHORTCUT
import helium314.keyboard.latin.suggestions.SuggestedWordInfo.Companion.KIND_WHITELIST
import helium314.keyboard.latin.suggestions.SuggestionResults
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.Locale

/** What the fake dictionary facilitator answers; tests fill it in and reset it before each test. */
object FakeDictionary {
    var locale: Locale = Locale.ENGLISH

    /** suggestions by typed word (lower case key); [defaultTyping] if the word is not in the map */
    val typing = HashMap<String, List<SuggestedWordInfo>>()
    var defaultTyping: List<SuggestedWordInfo> = emptyList()
    var nextWord: List<SuggestedWordInfo> = emptyList()
    var glide: List<SuggestedWordInfo> = emptyList()

    /** words the dictionaries know (lower case) and their frequency, for isValidSpellingWord and getFrequency */
    val valid = HashMap<String, Int>()

    /** words the user's own dictionaries (history, personal, contacts) show, lower case, with their stored frequency; [userAsks] counts the lookups the keyboard code made */
    val user = HashMap<String, Int>()
    /** words the user removed from the strip (blacklisted), lower case */
    val blocked = HashSet<String>()
    var userAsks = 0
    var userReads = 0
    /** how many times the gesture (batch) path asked the dictionaries: the native gesture policy sits behind it */
    var glideAsks = 0

    fun reset() {
        locale = Locale.ENGLISH
        typing.clear()
        defaultTyping = emptyList()
        nextWord = emptyList()
        glide = emptyList()
        valid.clear()
        user.clear(); blocked.clear(); userAsks = 0; userReads = 0; glideAsks = 0
    }

    // typical scores: IntMax for whitelisted, 1.5M for exact match, 600k for close match
    fun word(word: String, score: Int = 1500000, kind: Int = KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION) =
        SuggestedWordInfo(word, "", score, kind, VbTestDict(locale), 0, 0)

    fun whitelisted(word: String) = SuggestedWordInfo(word, "", Int.MAX_VALUE, KIND_WHITELIST, VbTestDict(locale), 0, 0)

    fun shortcut(word: String, score: Int = 1000000) = SuggestedWordInfo(word, "", score, KIND_SHORTCUT, VbTestDict(locale), 0, 0)

    fun results(words: List<SuggestedWordInfo>) =
        SuggestionResults(18, NgramContext.EMPTY_PREV_WORDS_INFO, false).apply { addAll(words) }
}

private class VbTestDict(locale: Locale) : Dictionary(TYPE_MAIN, locale) {
    override fun getSuggestions(
        composedData: ComposedData?, ngramContext: NgramContext?, proximityInfoHandle: Long,
        settingsValuesForSuggestion: SettingsValuesForSuggestion?, sessionId: Int, weightForLocale: Float,
        inOutWeightOfLangModelVsSpatialModel: FloatArray?
    ): ArrayList<SuggestedWordInfo> = ArrayList()

    override fun isInDictionary(word: String?): Boolean = false
}

@Implements(DictionaryFacilitatorImpl::class)
class VbShadowFacilitator {
    @Implementation
    fun getCurrentLocale(): Locale = FakeDictionary.locale
    @Implementation
    fun getMainLocale(): Locale = FakeDictionary.locale
    @Implementation
    fun hasAtLeastOneInitializedMainDictionary() = true // otherwise no autocorrect
    @Implementation
    fun isValidSpellingWord(word: String) = FakeDictionary.valid.containsKey(word.lowercase())
    @Implementation
    fun isMainDictionaryWord(word: String) = FakeDictionary.valid.containsKey(word)
    @Implementation
    fun getFrequency(word: String): Int = FakeDictionary.valid[word.lowercase()] ?: -1
    @Implementation
    fun getUserFrequency(word: String, blockOffensive: Boolean): Int { FakeDictionary.userAsks++; return FakeDictionary.user[word.lowercase()] ?: -1 }
    @Implementation
    fun isBlockedWord(word: String): Boolean = FakeDictionary.blocked.contains(word.lowercase())
    @Implementation
    fun forEachUserWord(blockOffensive: Boolean, sink: DictionaryFacilitator.UserWordSink) { FakeDictionary.userReads++; FakeDictionary.user.forEach { (w, f) -> sink.word(w, f) } }
    @Implementation
    fun getSuggestionResults(composedData: ComposedData, ngramContext: NgramContext, keyboard: Keyboard,
                             settingsValuesForSuggestion: SettingsValuesForSuggestion, sessionId: Int, inputStyle: InputStyle
    ): SuggestionResults = FakeDictionary.results(when {
        composedData.mIsBatchMode -> { FakeDictionary.glideAsks++; FakeDictionary.glide }
        composedData.mTypedWord.isEmpty() -> FakeDictionary.nextWord
        else -> FakeDictionary.typing[composedData.mTypedWord.lowercase()] ?: FakeDictionary.defaultTyping
    })

    @Implementation
    fun addToUserHistory(suggestion: String, wasAutoCapitalized: Boolean, ngramContext: NgramContext,
                         timeStampInSeconds: Long, blockPotentiallyOffensive: Boolean) {
        learnedWords.add(suggestion)
    }

    /** what the real facilitator does for a restored word: the history dictionary has it as a valid word at once (frequency about 111) */
    @Implementation
    fun learnRestoredWord(word: String, wasAutoCapitalized: Boolean, ngramContext: NgramContext,
                          timeStampInSeconds: Long, blockPotentiallyOffensive: Boolean) {
        restoredWords.add(word)
        val w = word.lowercase()
        restoredBefore[word] = Triple(FakeDictionary.user[w], FakeDictionary.valid[w], FakeDictionary.typing[w])
        FakeDictionary.user[word.lowercase()] = 111
        FakeDictionary.valid[word.lowercase()] = 111
        // and the keyboard's own suggestions then list the typed word first, which is why the stock corrector leaves a valid word alone
        FakeDictionary.typing[word.lowercase()] = listOf(FakeDictionary.word(word, 20000000)) + (FakeDictionary.typing[word.lowercase()] ?: emptyList()).filter { it.word != word }
    }

    /** what the real facilitator does when a restored word is deleted right away: the entry the restore made goes (here: the fake's state from before the restore) */
    @Implementation
    fun takeBackRestoredWord(word: String) {
        takenBackWords.add(word)
        val (u, v, t) = restoredBefore.remove(word) ?: return
        val w = word.lowercase()
        if (u == null) FakeDictionary.user.remove(w) else FakeDictionary.user[w] = u
        if (v == null) FakeDictionary.valid.remove(w) else FakeDictionary.valid[w] = v
        if (t == null) FakeDictionary.typing.remove(w) else FakeDictionary.typing[w] = t
    }

    companion object {
        val learnedWords = ArrayList<String>()
        val restoredWords = ArrayList<String>()
        val takenBackWords = ArrayList<String>()
        private val restoredBefore = HashMap<String, Triple<Int?, Int?, List<SuggestedWordInfo>?>>()
    }
}
