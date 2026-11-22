// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.ModelCtx
import dev.vibeboard.collect.PredEvent
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.glue.TextSource
import dev.vibeboard.llm.LlmOutcome
import dev.vibeboard.llm.LlmPrefs
import dev.vibeboard.llm.PredictResult
import dev.vibeboard.llm.TokenScore
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.InputStyle
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.ShadowFacilitator2
import helium314.keyboard.latin.ShadowKeyboardSwitcher
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The keyboard-level gates of the predictions with the real settings of a started input view (the hook in InputLogic calls VbPredict.onStripShown with
 * exactly these arguments): the preference, password, incognito and no-learning fields, the log's excluded field classes. The model is a fake and the
 * request only counts: a gate that works means the model is never asked and the text is never read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class, ShadowInputMethodService::class, ShadowKeyboardSwitcher::class,
    helium314.keyboard.latin.ShadowHandler::class, ShadowFacilitator2::class])
class PredictGatingTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private var requests = 0
    private var textReads = 0

    private val env = object : PredictEnv {
        override fun nowMs() = 0L
        override fun postMain(r: Runnable) {}
        override fun modelReady() = true
        override fun predictor(lead: String, capitalize: Boolean): Predictor {
            val lex = Lexicon.of("lol" to 5L, "ok" to 3L)
            return Predictor(PredictIndex(lex, IntArray(2) { 1 }), object : LanguageModel { override val name = "f"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) }, null, PredictConfig())
        }
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { requests++ }
    }
    private val sink = object : PredictSink {
        override fun attachPred(eventId: Long, pred: PredEvent) = true
        override fun attachCtx(eventId: Long, ctx: ModelCtx) = true
        override fun tapPred(slot: Int) = true
        override fun timing(stage: String, ms: Float, n: Int) {}
    }

    @BeforeTest fun setUp() {
        ShadowInputMethodService.reset()
        latinIME.prefs().edit { clear() }
        VbPredict.setControllerForTest(PredictController(env, sink))
        VbPredict.fieldClassForTest = { 0 }
        VbPredict.init(latinIME)
        requests = 0; textReads = 0
    }

    @AfterTest fun tearDown() { VbPredict.setControllerForTest(null); VbPredict.fieldClassForTest = null }

    private fun field(inputType: Int, imeOptions: Int = 0) {
        ShadowInputMethodService.currentInputType = inputType
        ShadowInputMethodService.text = ""
        val ei = EditorInfo(); ei.inputType = inputType; ei.imeOptions = imeOptions
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)
    }

    private fun strip() {
        val dict = Dictionary.PhonyDictionary("null")
        val info = SuggestedWordInfo("lol", "", 10, SuggestedWordInfo.KIND_PREDICTION, dict, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
        val shown = SuggestedWords(arrayListOf(info), null, null, false, false, false, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
        VbPredict.onStripShown(Settings.getValues(), shown, false, TextSource { textReads++; "That was funny " }, null, { true }, { })
    }

    @Test fun aNormalFieldAsksTheModelOnce() {
        field(InputType.TYPE_CLASS_TEXT)
        strip()
        assertEquals(1, requests)
    }

    @Test fun switchOffMeansTodaysStripNothingIsAskedOrRead() {
        field(InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(LlmPrefs.PREDICTIONS, false) }
        strip()
        assertEquals(0, requests); assertEquals(0, textReads)
        latinIME.prefs().edit { putBoolean(LlmPrefs.PREDICTIONS, true) }
        strip()
        assertEquals(1, requests)
    }

    @Test fun passwordFieldsNeverAskTheModelOrReadTheText() {
        field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        strip()
        assertEquals(0, requests); assertEquals(0, textReads)
    }

    @Test fun incognitoModeNeverAsksTheModelOrReadsTheText() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        field(InputType.TYPE_CLASS_TEXT)
        strip()
        assertEquals(0, requests); assertEquals(0, textReads)
    }


    // no-personalised-learning fields (IME_FLAG_NO_PERSONALIZED_LEARNING) are class 2 of the log, excluded by the next test; the Robolectric editor shadow does not carry imeOptions into InputAttributes
    @Test fun fieldClassesTheLogsExcludeAreExcludedHere() {
        field(InputType.TYPE_CLASS_TEXT)
        for (cls in listOf(1, 2, 3, 4, 5, 6, 7, 8)) { VbPredict.fieldClassForTest = { cls }; strip() }
        assertEquals(0, requests)
        VbPredict.fieldClassForTest = { 0 }; strip()
        assertEquals(1, requests)
    }

    @Test fun suggestionsTurnedOffInTheFieldMeansNoPredictions() {
        field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        strip()
        assertEquals(0, requests)
    }
}
