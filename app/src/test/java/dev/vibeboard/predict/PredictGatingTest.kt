// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.settings.oldDefaults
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
import kotlin.test.assertTrue
import dev.vibeboard.collect.PredSlot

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
    private var modelReadyCalls = 0
    private var lows = 0
    private var textReads = 0

    private val env = object : PredictEnv {
        override fun nowMs() = 0L
        override fun postMain(r: Runnable) {}
        override fun modelReady(): Boolean { modelReadyCalls++; return true }
        override fun predictor(lead: String, capitalize: Boolean): Predictor {
            val lex = Lexicon.of("lol" to 5L, "ok" to 3L)
            return Predictor(PredictIndex(lex, IntArray(2) { 1 }), object : LanguageModel { override val name = "f"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) }, null, PredictConfig())
        }
        override fun submit(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { requests++ }
        override fun shadowSampled() = true
        override fun submitLow(text: String, gather: (List<TokenScore>) -> List<String>, done: (LlmOutcome<PredictResult>) -> Unit) { lows++ }
    }
    private val sink = object : PredictSink {
        override fun attachPred(eventId: Long, pred: PredEvent) = true
        override fun attachCtx(eventId: Long, ctx: ModelCtx) = true
        override fun tapPred(slot: Int) = true
        override fun timing(stage: String, ms: Float, n: Int) {}
    }

    @BeforeTest fun setUp() {
        ShadowInputMethodService.reset()
        latinIME.prefs().edit { clear(); oldDefaults() }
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

    /** a field start asks for start suggestions (table, store) only: the model is not asked, and not even preloaded (modelReady loads an unloaded model) */
    @Test fun aFieldStartNeverTouchesTheModel() {
        modelReadyCalls = 0
        field(InputType.TYPE_CLASS_TEXT)
        assertEquals(0, modelReadyCalls); assertEquals(0, requests)
    }

    @Test fun switchOffMeansTodaysStripNothingIsAskedOrRead() {
        field(InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(LlmPrefs.PREDICTIONS, false); putBoolean(dev.vibeboard.typing.VbTypingSettings.PREF_PERSONAL_PREDICTIONS, false) }
        strip()
        assertEquals(0, requests); assertEquals(0, textReads); assertEquals(0, lows)   // vb_llm_predictions off: no prediction request, no shadow comparison
        // the model off, the personal predictions on: the text is read for them, the model is never asked
        latinIME.prefs().edit { putBoolean(dev.vibeboard.typing.VbTypingSettings.PREF_PERSONAL_PREDICTIONS, true) }
        strip()
        assertEquals(0, requests); assertEquals(0, lows)
        latinIME.prefs().edit { putBoolean(LlmPrefs.PREDICTIONS, true) }
        strip()
        assertEquals(1, requests)
    }

    @Test fun passwordFieldsNeverAskTheModelOrReadTheText() {
        field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        strip()
        assertEquals(0, requests); assertEquals(0, textReads)
    }

    @Test fun incognitoModeAsksTheModelLikeAnOrdinaryField() {   // a private field: shown, nothing kept (dev.vibeboard.collect.Keep)
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        field(InputType.TYPE_CLASS_TEXT)
        strip()
        assertEquals(1, requests)
    }


    // no-personalized-learning fields (IME_FLAG_NO_PERSONALIZED_LEARNING) are class 2 of the log, excluded by the next test; the Robolectric editor shadow does not carry imeOptions into InputAttributes
    @Test fun fieldClassesWhereTheMachineryIsOffAreExcludedHereAndPrivateOnesAreNot() {
        field(InputType.TYPE_CLASS_TEXT)
        for (cls in listOf(1, 4, 5, 6, 7, 8)) { VbPredict.fieldClassForTest = { cls }; strip() }   // password, e-mail, URI, own app, locked, unknown
        assertEquals(0, requests)
        for (cls in listOf(2, 3, 0)) { VbPredict.fieldClassForTest = { cls }; strip() }           // no-learning, incognito (nothing kept there), normal
        assertEquals(3, requests)
    }

    @Test fun suggestionsTurnedOffInTheFieldMeansNoPredictionsWithTheOverrideOff() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, false) }
        field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        strip()
        assertEquals(0, requests)
    }

    @Test fun anOverriddenFieldShowsPredictions() {
        field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        VbPredict.fieldClassForTest = { 2 }; strip()
        assertEquals(1, requests)
        VbPredict.fieldClassForTest = { 1 }; strip()
        assertEquals(1, requests, "not as a password field")
    }

    private fun predictions(vararg w: String): SuggestedWords {
        val dict = Dictionary.PhonyDictionary("null")
        return SuggestedWords(ArrayList(w.map { SuggestedWordInfo(it, "", 10, SuggestedWordInfo.KIND_PREDICTION, dict, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE) }),
            null, null, false, false, false, InputStyle.PREDICTION, SuggestedWords.NOT_A_SEQUENCE_NUMBER)
    }

    @Test fun withTheSuggestionLogOffAWordStillGetsItsNumberButNoRecord() {
        // the log is off by default since generation 1; the model glue and the decoder follow words that have a number, so the number stays and only the record goes
        field(InputType.TYPE_CLASS_TEXT)
        latinIME.prefs().edit { putBoolean(dev.vibeboard.collect.CollectPrefs.TUNING, false) }
        dev.vibeboard.collect.VbCollect.refreshConfig(latinIME)
        val tuning = dev.vibeboard.collect.VbCollect.data()!!.tuning
        val before = tuning.ring.size()
        val id = dev.vibeboard.collect.VbCollect.onSuggestions(predictions("lol", "ok"), "", 1f)
        assertTrue(id != 0L, "the word has a number")
        assertEquals(id, dev.vibeboard.collect.VbCollect.currentEventId())
        assertEquals(before, tuning.ring.size(), "nothing is recorded")
    }

    @Test fun aPredictionEventIsKeptEvenWhenTheUserTypesOnWithoutPickingAndRecordsTheTappedSlotWhenTheyPick() {
        field(InputType.TYPE_CLASS_TEXT)
        val tuning = dev.vibeboard.collect.VbCollect.data()!!.tuning
        val before = tuning.ring.size()
        // predictions shown, the model's record attached, then the next suggestions (a letter typed): the first event is finished, not discarded
        val id1 = dev.vibeboard.collect.VbCollect.onSuggestions(predictions("lol", "ok"), "", 1f)
        assertTrue(id1 != 0L)
        dev.vibeboard.collect.VbCollect.attachPred(id1, PredEvent(3, 300f, listOf(null, PredSlot(1, null), null)))
        val id2 = dev.vibeboard.collect.VbCollect.onSuggestions(predictions("lol", "ok"), "", 1f)
        assertEquals(before + 1, tuning.ring.size())
        assertEquals(3, tuning.ring.toList().last().pred!!.arrival)
        // the second set of predictions: a slot is tapped
        dev.vibeboard.collect.VbCollect.attachPred(id2, PredEvent(1, 60f, listOf(PredSlot(2, -1f), PredSlot(2, 0f), PredSlot(1, -2f))))
        assertTrue(dev.vibeboard.collect.VbCollect.tapPred(2))
        dev.vibeboard.collect.VbCollect.onSuggestions(predictions("a"), "h", 1f)
        assertEquals(2, tuning.ring.toList().last().pred!!.tappedSlot)
        // an event without a record is dropped as before
        val id3 = dev.vibeboard.collect.VbCollect.onSuggestions(predictions("x"), "", 1f)
        dev.vibeboard.collect.VbCollect.onSuggestions(predictions("y"), "", 1f)
        assertEquals(before + 2, tuning.ring.size())
        assertTrue(id3 != 0L)
    }
}
