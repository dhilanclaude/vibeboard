// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import android.content.Context
import helium314.keyboard.latin.NgramContext
import helium314.keyboard.latin.common.ComposedData
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.makedict.ProbabilityInfo
import helium314.keyboard.latin.makedict.WeightedString
import helium314.keyboard.latin.makedict.WordProperty
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import java.util.Locale

/**
 * [EmojiSearch] as an emoji dictionary ([Dictionary.TYPE_EMOJI]), for the places that read a downloaded one: emoji search, inline emoji search and the emoji
 * descriptions ([helium314.keyboard.latin.dictionary.DictionaryFactory.createEmojiDictionaryCollection]). Its suggestions are emoji for the typed word, its word
 * property of an emoji has the emoji's name as the shortcut target (as the downloaded dictionaries do).
 */
class EmojiSearchDictionary(context: Context, locale: Locale) : Dictionary(TYPE_EMOJI, locale) {
    private val app = context.applicationContext
    init { EmojiSearch.preload(app) }

    override fun getSuggestions(
        composedData: ComposedData, ngramContext: NgramContext, proximityInfoHandle: Long,
        settingsValuesForSuggestion: SettingsValuesForSuggestion, sessionId: Int, weightForLocale: Float,
        inOutWeightOfLangModelVsSpatialModel: FloatArray,
    ): ArrayList<SuggestedWordInfo>? {
        val index = EmojiSearch.index(app) ?: return null
        return EmojiSearch.search(index, composedData.mTypedWord, LIMIT).mapTo(ArrayList()) { (e, score) ->
            SuggestedWordInfo(e, "", score, SuggestedWordInfo.KIND_CORRECTION, this, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        }
    }

    override fun isInDictionary(word: String): Boolean = EmojiSearch.index(app)?.let { EmojiSearch.isTerm(it, word) } == true

    override fun getWordProperty(word: String, isBeginningOfSentence: Boolean): WordProperty? {
        val name = EmojiSearch.index(app)?.let { EmojiSearch.name(it, word) } ?: return null
        return WordProperty(word, ProbabilityInfo(0), arrayListOf(WeightedString(name, 0)), null, true, false)
    }

    companion object {
        /** emoji returned per word (the callers keep the best few dozen) */
        const val LIMIT = 60
    }
}
