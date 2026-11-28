// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.settings.oldDefaults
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
        Keep.resetForTest(); Keep.lateMs = 0L   // the gate is open, and timing entries right after a private field are kept in these tests
        ShadowInputMethodService.reset()
        vbMessages.clear(); vbDelayedMessages.clear()
        latinIME.prefs().edit { clear(); oldDefaults() }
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

    /** One key press: the tap the touch hook would create (at an offset from the key center in P), then the event. */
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


    // ---- the current typing behavior: word memory, automatic spaces, held Backspace

    private val text get() = ShadowInputMethodService.text
    private fun taps() = data.stats.hists.entries.filter { it.key.name == "duration_ms" }.sumOf { it.value.sum() }

    /** the info of [word] in the strip the keyboard shows now (the remembered one after a resume), or a plain one */
    private fun stripInfo(word: String): SuggestedWordInfo =
        inputLogic().mSuggestedWords.suggestedWordInfoList.firstOrNull { it.word == word }
            ?: SuggestedWordInfo(word, "", 0, 0, Dictionary.PhonyDictionary("null"), 0, 0)

    private fun backspaceIntoWord() = functional(KeyCode.DELETE, tapKey = Keys.BACKSPACE)

    private fun autocorrectedAndResumed(typed: String, corrected: String) {
        for (c in typed) press(c)
        autocorrect(corrected, typed)
        press(' ')
        assertEquals("$corrected ", text)
        backspaceIntoWord()                                     // no revert any more: it deletes the space and resumes the word
        assertEquals(corrected, text)
        assertEquals(0L, counter(Counter.AC_UNDONE))
    }

    @Test fun tappingTheTypedStringOfAResumedAutocorrectionIsAnUndoneAutocorrectionWithGoldLabels() {
        autocorrectedAndResumed("hrllo", "hello")
        latinIME.pickSuggestionManually(stripInfo("hrllo")); handleMessages()
        assertEquals("hrllo ", text)                            // and the space came with it
        VbCollect.keyboardHidden()
        assertEquals(1L, counter(Counter.AC_FIRED)); assertEquals(1L, counter(Counter.AC_UNDONE))
        assertEquals(5, letters(Tier.GOLD)); assertEquals(0, letters(Tier.AUTO)); assertEquals(0, letters(Tier.PICK))
        assertEquals(0, data.stats.confusion.size)
        assertEquals(0L, counter(Counter.AC_FIXED_RETYPE))
    }

    @Test fun spaceOnAResumedAutocorrectionKeepsTheStatisticsConsistentWithTheText() {
        autocorrectedAndResumed("hrllo", "hello")
        press(' ')
        VbCollect.keyboardHidden()
        assertEquals(1L, counter(Counter.AC_FIRED))              // never a second autocorrection
        if (text == "hello ") { // the autocorrection stands
            assertEquals(5, letters(Tier.AUTO)); assertEquals(0L, counter(Counter.AC_UNDONE)); assertEquals(1L, counter(Counter.wordClass(AlignClass.SUB1)))
        } else { // Space commits the typed string of the remembered word (the typing package decides): that is an undone autocorrection
            assertEquals("hrllo ", text)
            assertEquals(5, letters(Tier.GOLD)); assertEquals(0, letters(Tier.AUTO)); assertEquals(1L, counter(Counter.AC_UNDONE)); assertEquals(0L, counter(Counter.AC_FIXED_RETYPE))
        }
    }

    @Test fun aResumedAutocorrectionReplacedByAnotherCandidateFollowsTheRetypeRules() {
        autocorrectedAndResumed("gat", "hat")
        latinIME.pickSuggestionManually(stripInfo("fat")); handleMessages()
        assertEquals("fat ", text)
        VbCollect.keyboardHidden()
        assertEquals(3, letters(Tier.GOLD)); assertEquals(1L, counter(Counter.AC_FIXED_RETYPE)); assertEquals(0L, counter(Counter.AC_UNDONE))
    }

    @Test fun aTypedWordResumedAndReplacedFromTheRememberedStripIsAGoldFix() {
        for (c in "wrod") press(c)
        suggest("wrod", "word")
        press(' ')
        assertEquals("wrod ", text)
        backspaceIntoWord()
        assertEquals("wrod", text)
        latinIME.pickSuggestionManually(stripInfo("word")); handleMessages()
        assertEquals("word ", text)
        VbCollect.keyboardHidden()
        assertEquals(4, letters(Tier.GOLD)); assertEquals(0, letters(Tier.PICK)); assertEquals(0, letters(Tier.PLAIN))
        assertEquals(1L, counter(Counter.wordClass(AlignClass.TRANSPOSITION_CROSS)))
    }

    @Test fun theAutomaticSpaceAfterAPickIsNotATapAndDoesNotDisturbTheNextWord() {
        for (c in "hel") press(c)
        latinIME.pickSuggestionManually(suggest("hel", "hello")[1]); handleMessages()
        assertEquals("hello ", text)                            // a real space at once
        assertEquals(3L, taps())                                // only the three taps
        for (c in "wo") press(c)
        press(' ')
        assertEquals("hello wo ", text)
        VbCollect.keyboardHidden()
        assertEquals(3, letters(Tier.PICK)); assertEquals(2, letters(Tier.PLAIN))
        assertEquals(6L, taps())                                // 3 + 2 letters + the typed space
        assertEquals(1, data.stats.cells.keys.count { it.target == Keys.SPACE })
        assertEquals(5L, counter(Counter.CHARS))
    }

    @Test fun aMarkAfterAWordGetsItsSpaceAtOnceWithoutATapAndTheNextWordIsUndisturbed() {
        for (c in "hello") press(c)
        press(',')
        assertEquals("hello, ", text)
        for (c in "wor") press(c)
        press(' ')
        VbCollect.keyboardHidden()
        assertEquals(10L, taps())                               // hello , wor space: nothing for the automatic space
        assertEquals(8, letters(Tier.PLAIN))
        assertEquals(1, data.stats.cells.keys.count { it.target == Keys.COMMA }); assertEquals(1, data.stats.cells.keys.count { it.target == Keys.SPACE })
    }

    @Test fun aMarkThatReplacesTheAutomaticSpaceOfAPickCreatesNoExtraTap() {
        for (c in "hel") press(c)
        latinIME.pickSuggestionManually(suggest("hel", "hello")[1]); handleMessages()
        assertEquals("hello ", text)
        press('.')
        assertTrue(text.startsWith("hello."), text)
        for (c in "ok") press(c)
        press(' ')
        VbCollect.keyboardHidden()
        assertEquals(3, letters(Tier.PICK)); assertEquals(2, letters(Tier.PLAIN))
        assertEquals(3L + 1 + 2 + 1, taps())                    // hel . ok space: nothing for the automatic spaces
    }

    @Test fun heldBackspaceInvalidatesTheWordsItDeletesAndOnlyThose() {
        for (w in listOf("alpha", "beta", "gamma")) typeWord(w)
        assertEquals("alpha beta gamma ", text)
        held(1)                                                 // one word step: "gamma "
        assertEquals("alpha beta ", text)
        inputLogic().onBackspaceReleased(Settings.getValues())
        VbCollect.keyboardHidden()
        assertEquals(9, letters(Tier.PLAIN))                    // alpha and beta; gamma's text is gone
        assertEquals(1L, counter(Counter.WORDS_EDITED))
    }

    @Test fun heldBackspaceOverSeveralPendingWordsInvalidatesAllOfThemAndCountsNothingTwice() {
        for (w in listOf("alpha", "beta", "gamma", "delta")) typeWord(w)
        held(2)                                                 // "delta ", "gamma "
        assertEquals("alpha beta ", text)
        inputLogic().onBackspaceReleased(Settings.getValues())
        VbCollect.keyboardHidden()
        assertEquals(9, letters(Tier.PLAIN))
        assertEquals(2L, counter(Counter.WORDS_EDITED))
        assertEquals(4L, counter(Counter.wordClass(AlignClass.EXACT)) + counter(Counter.WORDS_EDITED))
    }

    @Test fun heldBackspaceThroughAResumedWordDropsItAndLeavesTheOlderWordValid() {
        typeWord("alpha"); typeWord("beta")
        backspaceIntoWord()                                     // the space goes, "beta" is composing again
        assertEquals("alpha beta", text)
        held(1)                                                 // the first repeat deletes the word under the cursor: "beta" (vibeboard: no character phase)
        assertEquals("alpha ", text)
        inputLogic().onBackspaceReleased(Settings.getValues())
        VbCollect.keyboardHidden()
        assertEquals(5, letters(Tier.PLAIN)); assertEquals(1L, counter(Counter.WORDS_EDITED))
    }

    @Test fun aHeldBackspaceStepOverPunctuationChargesNoLettersAndTheNextWordStepChargesItsOwn() {
        typeWord("alpha"); typeWord("beta")
        press('.')
        assertEquals("alpha beta. ", text)
        held(1)                                                 // " ." goes as one unit, no letters
        assertEquals("alpha beta", text)
        held(1)                                                 // "beta"
        assertEquals("alpha ", text)
        inputLogic().onBackspaceReleased(Settings.getValues())
        VbCollect.keyboardHidden()
        assertEquals(5, letters(Tier.PLAIN)); assertEquals(1L, counter(Counter.WORDS_EDITED))
    }

    @Test fun anOlderWordResumedOnReleaseIsLabelledOnce() {
        typeWord("alpha"); typeWord("beta")
        held(1)                                                 // "beta " is deleted
        assertEquals("alpha ", text)
        backspaceIntoWord()                                     // the space goes: "alpha" is composing again
        assertEquals("alpha", text)
        press(' ')
        VbCollect.keyboardHidden()
        assertEquals(5, letters(Tier.PLAIN)); assertEquals(1L, counter(Counter.WORDS_EDITED))
        assertEquals(1L, counter(Counter.wordClass(AlignClass.EXACT)))
    }

    /** [steps] key repeats of a held Backspace, with time passing between them (word steps are paced) */
    private fun held(steps: Int) {
        repeat(steps) {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(200))
            t += 200
            latinIME.onEvent(Event.createSoftwareKeypressEvent(Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, -1, -1, true))
            handleMessages()
        }
    }

    @Test fun aDigitSlipCorrectedByTheTypingPackageIsLabelledWithTheLetterItWasAimedAt() {
        // digits compose as part of words and digit slips are corrected (the typing package's defaults, set explicitly)
        latinIME.prefs().edit { putBoolean("vb_digits_in_words", true); putBoolean("vb_fix_digit_slips", true) }
        newField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)
        for (c in "5he") press(c)
        autocorrect("the", "5he")                              // what the forced correction of DigitSlips hands to the commit
        press(' ')
        assertEquals("the ", text)
        VbCollect.keyboardHidden()
        assertEquals(1L, counter(Counter.AC_FIRED))
        assertEquals(0L, counter(Counter.WORDS_UNTRACKED))
        assertEquals(3, letters(Tier.AUTO))
        val t = data.stats.cells.entries.single { it.key.target == 't'.code }
        assertEquals(Tier.AUTO, t.key.tier)
        assertEquals(1.0, t.value.n)
        assertTrue(t.value.v[TouchCell.SDY] < -1.0, "one row above the t: ${t.value.v[TouchCell.SDY]}") // the 5 key's center is one row above
        assertEquals(1, data.stats.confusion.entries.count { it.key.target == 't'.code && it.key.pressed == '5'.code })
        assertTrue(data.stats.sample.any { it.pressed == '5'.code && it.target == 't'.code })
    }

    @Test fun wordsWithDigitsTypedAsTheyAreAreTrackedAndPlain() {
        for (w in listOf("h2o", "2023", "abc123")) typeWord(w)
        VbCollect.keyboardHidden()
        assertEquals(3L, counter(Counter.wordClass(AlignClass.EXACT)))
        assertEquals(0L, counter(Counter.WORDS_UNTRACKED))
        assertEquals(4.0, data.stats.cells.filter { it.key.target == '2'.code && it.key.tier == Tier.PLAIN }.values.sumOf { it.n })    // h2o: 1, 2023: 2, abc123: 1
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
        assertEquals(0L, counter(Counter.skipped(FieldClass.INCOGNITO)), "a private field: nothing kept, not even a count")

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

    /** the input starts timed as keyboard_start / keyboard_show: a text field's, never a private field's and never one that is no text field (the launcher between two apps) */
    @Test fun noInputStartOfAPrivateFieldOrOfNoTextFieldIsTimed() {
        newField(InputType.TYPE_CLASS_TEXT)
        fun ei(type: Int, options: Int = 0) = EditorInfo().apply { inputType = type; imeOptions = options; packageName = "some.app" }
        VbCollect.timeFieldStart("t_text", 1f, ei(InputType.TYPE_CLASS_TEXT))
        VbCollect.timeFieldStart("t_nosuggestions", 1f, ei(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        VbCollect.timeFieldStart("t_nolearning", 1f, ei(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        VbCollect.timeFieldStart("t_launcher", 1f, ei(InputType.TYPE_NULL))
        assertTrue(data.timing.stages.containsKey("t_text"))
        assertTrue(!data.timing.stages.containsKey("t_nosuggestions") && !data.timing.stages.containsKey("t_nolearning"), "private fields")
        assertTrue(!data.timing.stages.containsKey("t_launcher"), "no text field")
    }

    @Test fun touchSwitchOffStoresNothing() {
        latinIME.prefs().edit { putBoolean(CollectPrefs.TOUCH, false) }
        newField(InputType.TYPE_CLASS_TEXT)
        typeWord("hello")
        VbCollect.keyboardHidden()
        assertTrue(data.stats.cells.isEmpty() && data.stats.hists.isEmpty())
    }

    // ---- missed spaces (a tap on a letter key at the place of a space) and spaces typed for a letter

    private fun spaceCells(tier: Tier) = data.stats.cells.filter { it.key.target == Keys.SPACE && it.key.tier == tier }.values.sumOf { it.n + it.far }.toInt()

    @Test fun aMissedSpaceCorrectedByTheKeyboardIsLabelledAsASpace() {
        for (c in "hellobworld") press(c)
        autocorrect("hello world", "hellobworld")
        press(' ')
        assertEquals("hello world ", text)
        VbCollect.keyboardHidden()
        assertEquals(1L, counter(Counter.MISSED_SPACE))
        assertEquals(1, spaceCells(Tier.AUTO))
        assertEquals(1, data.stats.confusion.entries.count { it.key.tier == Tier.AUTO && it.key.target == Keys.SPACE && it.key.pressed == 'b'.code })
        assertEquals(10, letters(Tier.AUTO))
    }

    @Test fun aMissedSpaceThatTheUserFixedWhileTypingIsGold() {
        for (c in "hellob") press(c)
        functional(KeyCode.DELETE, tapKey = Keys.BACKSPACE)       // the b was meant to be the space
        press(' ')
        for (c in "world") press(c)
        press(' ')
        assertEquals("hello world ", text)
        VbCollect.keyboardHidden()
        assertEquals(1L, counter(Counter.MISSED_SPACE))
        assertEquals(1, spaceCells(Tier.GOLD))
        assertEquals(10, letters(Tier.PLAIN))
    }

    @Test fun aSpaceTypedForALetterAndDeletedAtOnceIsLabelledWithTheLetter() {
        press('c'); press('a')
        press(' ', dxP = 2f)                                      // on the bar right under n: the n was meant
        backspaceIntoWord()
        assertEquals("ca", text)
        press('n'); press(' ')
        assertEquals("can ", text)
        VbCollect.keyboardHidden()
        assertEquals(1L, counter(Counter.SPACE_FOR_LETTER))
        assertEquals(1, data.stats.confusion.entries.count { it.key.tier == Tier.GOLD && it.key.target == 'n'.code && it.key.pressed == Keys.SPACE })
        assertEquals(0L, counter(Counter.MISSED_SPACE))
    }

    @Test fun aSpaceInTheMiddleOfTheBarDeletedAndReplacedByALetterIsNotRelabelled() {
        press('c'); press('a')
        press(' ')                                                // the middle of the bar: far from every letter
        backspaceIntoWord()
        press('n'); press(' ')
        VbCollect.keyboardHidden()
        assertEquals(0L, counter(Counter.SPACE_FOR_LETTER)); assertEquals(0L, counter(Counter.MISSED_SPACE))
    }
}
