// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.settings.oldDefaults
import android.os.Message
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.Keys
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.TuningEvent
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val inputLogicTestFile = Class.forName("helium314.keyboard.latin.InputLogicTestKt")
@Suppress("UNCHECKED_CAST")
private fun shadowQueue(name: String) = inputLogicTestFile.getDeclaredField(name).apply { isAccessible = true }.get(null) as MutableList<Message>
private val vbMessages get() = shadowQueue("messages")
private val vbDelayedMessages get() = shadowQueue("delayedMessages")

/**
 * The shadow decoder through the real InputLogic (fake input connection), with synthetic touch coordinates handed to the collection where
 * PointerTracker hands over a tap: events carry the decoder's numbers, the final-word index is right after an undo and after a retype, and
 * with the setting off nothing runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    ShadowKeyboardSwitcher::class,
    helium314.keyboard.latin.ShadowHandler::class,
    ShadowFacilitator2::class,
])
class DecoderInputLogicTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val data get() = assertNotNull(VbCollect.data())
    private var t = 100_000L

    private val lexicon = Lexicon.of("the" to 100000L, "hello" to 5000L, "help" to 4000L, "hell" to 800L, "cat" to 3000L, "hat" to 2000L, "that" to 6000L, "and" to 90000L)

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        vbMessages.clear(); vbDelayedMessages.clear()
        latinIME.prefs().edit { clear(); oldDefaults() }
        data.clear()
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true
        DecoderShadow.installLexiconForTest(lexicon)
        newField()
    }

    @AfterTest fun after() { DecoderShadow.inlineForTest = false; DecoderShadow.reset() }

    private fun newField() {
        val inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        ShadowInputMethodService.currentInputType = inputType
        ShadowInputMethodService.text = ""
        ShadowInputMethodService.selectionStart = 0; ShadowInputMethodService.selectionEnd = 0
        ShadowInputMethodService.composingStart = -1; ShadowInputMethodService.composingEnd = -1
        val ei = EditorInfo(); ei.inputType = inputType
        latinIME.mHandler.onStartInput(ei, false)
        latinIME.mHandler.onStartInputView(ei, false)
        handleMessages()
    }

    private fun handleMessages() {
        while (vbMessages.isNotEmpty() || vbDelayedMessages.isNotEmpty()) {
            val m = if (vbMessages.isNotEmpty()) vbMessages.removeAt(0) else vbDelayedMessages.removeAt(0)
            if (m.what != 2 && m.callback == null) latinIME.mHandler.handleMessage(m)
        }
    }

    private fun press(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(ch.code))
        handleMessages()
    }

    private fun backspace() {
        t += 180
        VbCollect.onTap(TestKb.tap(Keys.BACKSPACE, t))
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, -1, -1, false))
        handleMessages()
    }

    private fun inputLogic() = LatinIME::class.java.getDeclaredField("mInputLogic").apply { isAccessible = true }.get(latinIME) as helium314.keyboard.latin.inputlogic.InputLogic

    /** what InputLogic does when suggestions are computed: the suggestion list is set, the tuning event opens, the glue remembers it */
    private fun suggestions(typed: String, vararg others: String, auto: Boolean = false) {
        val dict = Dictionary.PhonyDictionary("null")
        val infos = (listOf(typed) + others).map { SuggestedWordInfo(it, "", 0, 0, dict, 0, 0) }
        val sw = if (auto) SuggestedWords(ArrayList(infos), null, infos[0], false, true, false, InputStyle.NONE, 0)
                 else SuggestedWords(ArrayList(infos), null, infos[0], false, false, false, InputStyle.NONE, 0)
        inputLogic().setSuggestedWords(sw)
        val id = VbCollect.onSuggestions(sw, typed, 0.5f)
        dev.vibeboard.glue.LlmGlue.onSuggestions(id, sw, typed)
    }
    private fun autocorrect(suggestion: String, typed: String) = suggestions(typed, suggestion, auto = true)

    private fun events(): List<TuningEvent> = data.tuning.ring.toList()

    /** which candidate string index the event's decoder says equals the final word, and the string of it: the rows carry no strings, so rows are identified by their flags */
    @Test fun aTypedWordCarriesTheDecoderNumbers() {
        for (c in "hello") press(c)
        suggestions("hello", "help", "hell")
        press(' ')
        VbCollect.keyboardHidden()
        val e = events().last { it.decoder != null }
        val d = e.decoder!!
        assertTrue(d.candidates.size in 2..6)
        assertEquals(1, d.candidates.count { it.isLiteral })
        assertEquals(lexicon.size, d.lexiconSize); assertTrue(!d.personal); assertEquals(5, d.taps)
        assertTrue(d.ms >= 0f)
        val fin = d.candidates[d.finalIndex]                      // the final word is "hello"
        assertTrue(fin.equalsTyped && fin.equalsCommitted && fin.isLiteral)
        assertEquals(1, d.committedIsFinal); assertEquals(1, d.finalIsTyped)
        assertTrue(d.candidates.all { it.touchLl.isFinite() && it.uniLp.isFinite() && it.letters >= 1 })
    }

    @Test fun anAutocorrectionTheUserRevertedHasTheTypedStringAsItsFinalWord() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true) }
        for (c in "hrllo") press(c)
        autocorrect("hello", "hrllo")
        press(' ')
        assertEquals("hello ", ShadowInputMethodService.text)
        backspace()                                                // revert: the typed word is composing again
        assertEquals("hrllo", ShadowInputMethodService.text)
        press(' ')                                                 // keeps what was typed
        VbCollect.keyboardHidden()
        val d = events().first { it.decoder != null }.decoder!!
        assertEquals(0, d.committedIsFinal, "HeliBoard's commit was not the final word")
        assertEquals(1, d.finalIsTyped)
        val fin = d.candidates[d.finalIndex]
        assertTrue(fin.isLiteral && fin.equalsTyped && !fin.equalsCommitted)
        assertTrue(d.candidates.any { it.equalsCommitted && !it.isLiteral }, "the decoder also had HeliBoard's word among its candidates")
    }

    @Test fun anAutocorrectionTheUserKeptIsTheFinalWord() {
        for (c in "hrllo") press(c)
        autocorrect("hello", "hrllo")
        press(' ')
        VbCollect.keyboardHidden()
        val d = events().first { it.decoder != null }.decoder!!
        assertEquals(1, d.committedIsFinal); assertEquals(0, d.finalIsTyped)
        val fin = d.candidates[d.finalIndex]
        assertTrue(fin.equalsCommitted && !fin.isLiteral)
    }

    @Test fun aWordRetypedAfterDeletingItHasTheNewWordAsFinal() {
        for (c in "cst") press(c)
        suggestions("cst", "cat")
        press(' ')
        backspace()                                               // deletes the space, re-opens the word
        backspace(); backspace()                                  // t, s
        for (c in "at") press(c)                                  // "cat" with the right keys
        press(' ')
        VbCollect.keyboardHidden()
        val e = events().filter { it.decoder != null }.first().decoder!!      // the event of the word as first typed: "cst"
        assertEquals(0, e.committedIsFinal); assertEquals(0, e.finalIsTyped)
        assertTrue(e.finalIndex >= 0, "the final word cat is among the decoder's candidates")
        val fin = e.candidates[e.finalIndex]
        assertTrue(!fin.isLiteral && !fin.equalsTyped && !fin.equalsCommitted)
    }

    @Test fun withTheSettingOffNothingRuns() {
        // the missing-space repair (default on) decodes with the same lexicon: off too, for nothing to run
        latinIME.prefs().edit { putBoolean(DecoderShadow.PREF, false); putBoolean(dev.vibeboard.shadow.SpaceRepair.PREF, false); putBoolean(dev.vibeboard.shadow.StrayJoin.PREF, false) }
        newField()                                                // the setting is read when a field starts
        assertEquals(0, DecoderShadow.lexiconSize)
        for (c in "hello") press(c)
        suggestions("hello", "help", "hell")
        press(' ')
        VbCollect.keyboardHidden()
        assertTrue(events().isNotEmpty())
        assertTrue(events().all { it.decoder == null })
        assertEquals(0L, data.timing.stages["decoder_shadow"]?.count ?: 0L)
    }

    @Test fun aWordWhoseTapsDoNotSpellTheTextIsNotDecoded() {
        // letters typed without taps (a popup key, a pasted word, a gesture): nothing to decode
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource('c'.code)); handleMessages()
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource('a'.code)); handleMessages()
        suggestions("ca", "cat")
        press(' ')
        VbCollect.keyboardHidden()
        assertTrue(events().all { it.decoder == null })
        assertTrue((data.timing.stages["decoder_skipped_taps"]?.count ?: 0L) >= 1L)
    }
}
