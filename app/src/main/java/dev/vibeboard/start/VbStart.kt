// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.start

import android.content.Context
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.settings.SettingsDestination

/**
 * The strip content of an empty text box: the user's three start suggestions (nothing is shown when none are set: the keyboard's own predictions and the stock strip stand). Entry 0 of the
 * list is shown in the middle, 1 left and 2 right (see SuggestionStripLayoutHelper.getPositionInSuggestionStrip).
 */
class StartSuggestions(infos: List<SuggestedWordInfo>, val isHint: Boolean) : SuggestedWords(
    infos, null, null, false, false, isHint /* obsolete: shown subdued */, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER
)

object VbStart {
    /** the text of entry i of the strip order (middle, left, right) for the stored suggestions (left, middle, right) */
    private val stripOrder = intArrayOf(1, 0, 2)

    /** whether the start suggestions (or the hint) apply to a field in this state */
    fun applies(enabled: Boolean, suggestionsEnabled: Boolean, password: Boolean, emptyField: Boolean) =
        enabled && suggestionsEnabled && !password && emptyField

    /** Start suggestions for the stored [texts] (left, middle, right), or the single [hint] entry if none is set. */
    fun build(texts: List<String>, hint: String): StartSuggestions {
        if (texts.none { it.isNotBlank() }) return StartSuggestions(listOf(info(hint)), true)
        return StartSuggestions(stripOrder.map { info(texts.getOrElse(it) { "" }) }, false)
    }

    private fun info(word: String) = SuggestedWordInfo(
        word, "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_PREDICTION, Dictionary.DICTIONARY_USER_TYPED,
        SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE
    )

    private fun isEmptyField(conn: RichInputConnection): Boolean {
        // the first checks use the connection's cache, only an apparently empty field asks the editor for the text after the cursor
        if (conn.codePointBeforeCursor != Constants.NOT_A_CODE || conn.hasSelection()) return false
        return !conn.hasTextAfterCursor()
    }

    /**
     * Called for every set of words the strip is about to show: [words] unchanged, or the start suggestions if the
     * field is empty. Never throws.
     */
    @JvmStatic
    fun apply(ime: LatinIME, words: SuggestedWords, sv: SettingsValues, conn: RichInputConnection): SuggestedWords {
        try {
            if (words is StartSuggestions || words is dev.vibeboard.predict.PredictedWords || !sv.mVbStart.enabled || words.inputStyle == InputStyle.APPLICATION_SPECIFIED) return words
            // no suggestions set: no hint. The hint ("Tap to choose words...") took the strip of an empty field wherever the keyboard's own predictions did not come (a field emptied
            // by the app, a slow editor), and a newcomer cannot tell what it is for; the feature is found under Settings, Start suggestions, and by the search
            if (!sv.mVbStart.configured) return words
            if (!applies(sv.mVbStart.enabled, sv.mSuggestionsEnabled, sv.mInputAttributes.mIsPasswordField, isEmptyField(conn))) return words
            return build(sv.mVbStart.suggestions, ime.getString(R.string.vb_start_hint))
        } catch (_: Throwable) {
            return words
        }
    }

    /** A strip entry was tapped; true if it was one of ours (and has been handled). */
    @JvmStatic
    fun handlePick(ime: LatinIME, words: SuggestedWords?, info: SuggestedWordInfo): Boolean {
        if (words !is StartSuggestions || words.suggestedWordInfoList.none { it === info }) return false // identity: only entries of the strip
        if (words.isHint) openSettings(ime)
        else if (info.word.isNotBlank()) ime.onTextInput(info.word + " ") // as written, no autocorrection; then the usual space
        return true
    }

    /** Long press on a strip entry: opens the settings for start suggestions; true if the entry was one of ours. */
    @JvmStatic
    fun onLongClick(context: Context, words: SuggestedWords): Boolean {
        if (words !is StartSuggestions) return false
        openSettings(context)
        return true
    }

    private fun openSettings(context: Context) {
        (context as? LatinIME)?.vbLaunchSettings(SettingsDestination.StartSuggestions)
    }
}
