// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.os.Message
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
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
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// A second shadow of android.os.Handler next to HeliBoard's ShadowHandler makes the Handler instances that the sandbox caches
// (the main dispatcher of the coroutines, for one) deliver to the other test's shadow and hangs Application.onCreate of the next
// test class in the same JVM. So this test uses HeliBoard's ShadowHandler and reads the queues it fills.
private val inputLogicTestFile = Class.forName("helium314.keyboard.latin.InputLogicTestKt")
@Suppress("UNCHECKED_CAST")
private fun shadowQueue(name: String) = inputLogicTestFile.getDeclaredField(name).apply { isAccessible = true }.get(null) as MutableList<Message>
private val vbMessages get() = shadowQueue("messages")
private val vbDelayedMessages get() = shadowQueue("delayedMessages")

/**
 * Types words through the real InputLogic (fake input connection) with synthetic touch coordinates handed to the
 * collection exactly where PointerTracker hands over a tap, and checks the statistics that come out.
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
class CollectInputLogicTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val data get() = assertNotNull(VbCollect.data())
    private val week get() = IsoWeek.of(today())
    private var t = 100_000L

    private fun today() = (System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())) / 86_400_000L
    private fun counter(name: String) = data.stats.counter(week, name)
    private fun letters(tier: Tier? = null) = data.stats.cells.filter { Keys.isLetter(it.key.target) && (tier == null || it.key.tier == tier) }.values.sumOf { it.n + it.far }.toInt()

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        vbMessages.clear(); vbDelayedMessages.clear()
        latinIME.prefs().edit { clear() }
        data.clear()
        newField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
    }

    private fun newField(inputType: Int) {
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
            if (m.what != 2 && m.callback == null) latinIME.mHandler.handleMessage(m) // 2 = update suggestion strip (500 ms timeout)
        }
    }

    /** One key press: the tap the touch hook would create (at an offset from the key centre in P), then the event. */
    private fun press(ch: Char, dxP: Float = 0f, dyP: Float = 0f, gapMs: Long = 180) {
        t += gapMs
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(ch.code))
        handleMessages()
    }

    private fun functional(code: Int, dxP: Float = 0f, tapKey: Int? = null) {
        t += 180
        if (tapKey != null) VbCollect.onTap(TestKb.tap(tapKey, t, dxP))
        latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, code, 0, -1, -1, false))
        handleMessages()
    }

    private fun typeWord(word: String, dxP: Float = 0f) { for (c in word) press(c, dxP); press(' ') }

    private fun autocorrect(suggestion: String, typed: String) {
        val dict = Dictionary.PhonyDictionary("null")
        val info = SuggestedWordInfo(suggestion, "", 0, 0, dict, 0, 0)
        val typedInfo = SuggestedWordInfo(typed, "", 0, 0, dict, 0, 0)
        val sw = SuggestedWords(ArrayList(listOf(typedInfo, info)), null, typedInfo, false, true, false, InputStyle.NONE, 0)
        val f = LatinIME::class.java.getDeclaredField("mInputLogic").apply { isAccessible = true }
        (f.get(latinIME) as helium314.keyboard.latin.inputlogic.InputLogic).setSuggestedWords(sw)
    }

    private fun inputLogic() = LatinIME::class.java.getDeclaredField("mInputLogic").apply { isAccessible = true }.get(latinIME) as helium314.keyboard.latin.inputlogic.InputLogic

    private fun suggest(typed: String, vararg others: String): List<SuggestedWordInfo> {
        val dict = Dictionary.PhonyDictionary("null")
        val infos = (listOf(typed) + others).map { SuggestedWordInfo(it, "", 0, 0, dict, 0, 0) }
        val sw = SuggestedWords(ArrayList(infos), null, infos[0], false, false, false, InputStyle.NONE, 0)
        val f = LatinIME::class.java.getDeclaredField("mInputLogic").apply { isAccessible = true }
        (f.get(latinIME) as helium314.keyboard.latin.inputlogic.InputLogic).setSuggestedWords(sw)
        return infos
    }

    @Test fun pickedCompletionIsPickTierAndCountsSlotAndLetters() {
        for (c in "hel") press(c)
        val infos = suggest("hel", "hello", "help")
        latinIME.pickSuggestionManually(infos[2])
        handleMessages()
        assertEquals("help ", ShadowInputMethodService.text) // vibeboard: the pick inserts a space (not a key tap, so it is not counted)
        VbCollect.keyboardHidden()
        assertEquals(3, letters(Tier.PICK))
        assertEquals(1L, counter(Counter.pickSlot(2))); assertEquals(1L, counter(Counter.pickLetters(3)))
    }

    @Test fun pickedCorrectionOfTheWholeWordIsGold() {
        for (c in "hrllo") press(c)
        val infos = suggest("hrllo", "hello")
        latinIME.pickSuggestionManually(infos[1])
        handleMessages()
        assertEquals("hello ", ShadowInputMethodService.text) // vibeboard: automatic space after the pick
        VbCollect.keyboardHidden()
        assertEquals(5, letters(Tier.GOLD))
        assertEquals(1, data.stats.confusion.entries.count { it.key.target == 'e'.code && it.key.pressed == 'r'.code && it.key.tier == Tier.GOLD })
    }

    @Test fun predictionPickWithNothingComposingOnlyCounts() {
        typeWord("hello")
        val infos = suggest("", "world")
        latinIME.pickSuggestionManually(infos[1])
        handleMessages()
        assertEquals(1L, counter(Counter.PICK_PREDICTION))
        VbCollect.keyboardHidden()
        assertEquals(5, letters())
    }

    @Test fun aPopupLetterMakesTheWordUntracked() {
        for (c in "caf") press(c)
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource('é'.code)) // a long-press popup letter: no tap record
        handleMessages()
        press(' ')
        VbCollect.keyboardHidden()
        assertEquals(0, letters())
        assertEquals(1L, counter(Counter.WORDS_UNTRACKED))
    }

    @Test fun theLastWordBeforeTheKeyboardHidesIsKept() {
        typeWord("hello")
        for (c in "wor") press(c)
        VbCollect.keyboardHidden()                // the word is still composing
        assertEquals(5, letters())
        // input ends: HeliBoard commits the composing word (LatinIME does exactly these two calls; the rest of onFinishInputView
        // would leave the shared KeyboardSwitcher in a state that breaks tests that run later in the same JVM)
        inputLogic().finishInput()
        VbCollect.fieldEnded()
        assertEquals(8, letters(Tier.PLAIN))
    }

    @Test fun plainWordsBecomeStatisticsAfterTwoFurtherWordsWithTheRightOffsets() {
        for (w in listOf("hello", "world", "again")) typeWord(w, dxP = 0.1f)
        assertEquals("hello world again ", ShadowInputMethodService.text)
        assertEquals(5, letters(Tier.PLAIN)) // only "hello" is final
        val l = data.stats.cells.entries.filter { it.key.target == 'l'.code }.sumOf { it.value.n }
        assertEquals(2.0, l)
        val sumDx = data.stats.cells.filter { Keys.isLetter(it.key.target) }.values.sumOf { it.v[TouchCell.SDX] }
        assertTrue(abs(sumDx - 0.5) < 1e-3, "sum dx $sumDx") // 5 taps at +0.1 P
        VbCollect.keyboardHidden()
        assertEquals(15, letters(Tier.PLAIN))
        assertEquals(3L, counter(Counter.wordClass(AlignClass.EXACT)))
        assertEquals(15L, counter(Counter.CHARS))
    }

    @Test fun autocorrectedWordIsAutoAndRevertingItGivesGoldLabels() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, true) } // vibeboard: HeliBoard default, this test reverts
        for (c in "hrllo") press(c)
        autocorrect("hello", "hrllo")
        press(' ')
        assertEquals("hello ", ShadowInputMethodService.text)
        assertEquals(1L, counter(Counter.AC_FIRED))
        functional(KeyCode.DELETE, tapKey = Keys.BACKSPACE)           // revert
        assertEquals("hrllo", ShadowInputMethodService.text)
        assertEquals(1L, counter(Counter.AC_UNDONE))
        press(' ')                                                  // keeps what was typed
        VbCollect.keyboardHidden()
        assertEquals(5, letters(Tier.GOLD)); assertEquals(0, letters(Tier.AUTO))
        assertEquals(0, data.stats.confusion.size) // gold labels come from the typed keys
    }

    @Test fun autocorrectKeptGivesAutoLabelsAndConfusion() {
        for (c in "hrllo") press(c)
        autocorrect("hello", "hrllo")
        press(' ')
        VbCollect.keyboardHidden()
        assertEquals(5, letters(Tier.AUTO))
        assertEquals(1, data.stats.confusion.entries.count { it.key.target == 'e'.code && it.key.pressed == 'r'.code })
    }

    @Test fun midWordFixByBackspaceIsGold() {
        press('w'); press('p')
        functional(KeyCode.DELETE, tapKey = Keys.BACKSPACE)
        for (c in "ord") press(c)
        press(' ')
        assertEquals("word ", ShadowInputMethodService.text)
        VbCollect.keyboardHidden()
        assertEquals(1L, counter(Counter.MIDWORD_FIX))
        assertEquals(1, data.stats.cells.keys.count { it.tier == Tier.GOLD && it.target == 'o'.code })
        assertEquals(4, letters(Tier.PLAIN))
        assertEquals(1L, counter(Counter.BACKSPACES))
    }

    @Test fun fixRetypeAfterBackspacingIntoACommittedWord() {
        for (c in "wrod") press(c)
        press(' ')
        functional(KeyCode.DELETE, tapKey = Keys.BACKSPACE)      // deletes the space, re-opens the word
        for (i in 0 until 3) functional(KeyCode.DELETE, tapKey = Keys.BACKSPACE)   // d, o, r
        for (c in "ord") press(c)
        press(' ')
        assertEquals("word ", ShadowInputMethodService.text)
        VbCollect.keyboardHidden()
        assertEquals(4, letters(Tier.GOLD)); assertEquals(0, letters(Tier.PLAIN))
    }

    @Test fun incognitoAndEmailAndPasswordFieldsCollectNothing() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        newField(InputType.TYPE_CLASS_TEXT)
        typeWord("hello"); typeWord("world")
        VbCollect.keyboardHidden()
        assertTrue(data.stats.cells.isEmpty() && data.stats.hists.isEmpty() && data.stats.race.isEmpty() && data.stats.sample.isEmpty())
        assertEquals(2L, counter(Counter.skipped(FieldClass.INCOGNITO)))

        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        newField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        typeWord("hello")
        newField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        typeWord("hello")
        newField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        typeWord("hello")
        VbCollect.keyboardHidden()
        assertTrue(data.stats.cells.isEmpty() && data.stats.hists.isEmpty() && data.stats.sample.isEmpty())
        assertEquals(0, data.tuning.ring.size())
    }

    @Test fun collectionResumesInANormalFieldAndKeyboardStartIsTimed() {
        newField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        typeWord("secret")
        newField(InputType.TYPE_CLASS_TEXT)
        typeWord("hello")
        VbCollect.keyboardHidden()
        assertEquals(5, letters())
        assertTrue(data.timing.stages.containsKey("keyboard_start"))
    }

    @Test fun touchSwitchOffStoresNothing() {
        latinIME.prefs().edit { putBoolean(CollectPrefs.TOUCH, false) }
        newField(InputType.TYPE_CLASS_TEXT)
        typeWord("hello")
        VbCollect.keyboardHidden()
        assertTrue(data.stats.cells.isEmpty() && data.stats.hists.isEmpty())
    }
}
