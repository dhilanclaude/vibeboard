// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.typing.TextReplacements
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.FakeDictionary.shortcut
import helium314.keyboard.latin.FakeDictionary.whitelisted
import helium314.keyboard.latin.FakeDictionary.word

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.KeyboardParams






import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.InputPointers
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.Locale
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Suggest-level tests for the Vibeboard typing rules 2, 3, 4 and 6: what the strip shows and what Space would commit
 * (index 1 of the list when [SuggestedWords.willAutoCorrect]) come out of the same SuggestedWords.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowBinaryDictionaryUtils::class,
    VbShadowFacilitator::class,
])
class VbSuggestTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val suggest get() = latinIME.mInputLogic.mSuggest

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
    }

    @BeforeTest fun reset() {
        FakeDictionary.reset()
        TextReplacements.clear()
        latinIME.prefs().edit { clear(); putBoolean(dev.vibeboard.typing.VbTypingSettings.PREF_SWIPE_TYPING, false) } // swipe typing is on by default for fresh installs; these tests use the stock glide path
        startField(InputType.TYPE_CLASS_TEXT)
        enableAutocorrect()
    }

    // ---------- rule 3: no unrequested capitals ----------

    @Test fun `word typed in lowercase stays lowercase and is valid, never corrected by case alone`() {
        setVb(bestInMiddle = false)
        FakeDictionary.defaultTyping = listOf(word("Paris", 1500000), word("Parish", 600000), word("Pairs", 500000))
        val sw = suggested("paris")
        assertEquals(listOf("paris", "parish", "pairs"), sw.words)
        assertFalse(sw.willAutoCorrect)
        assertTrue(sw.typedWordValid)

        // current behavior without the switch: "Paris" is the autocorrection
        setVb(keepLowercase = false, bestInMiddle = false)
        val stock = suggested("paris")
        assertEquals(listOf("paris", "Paris", "paris", "Parish", "Pairs"), stock.words)
        assertTrue(stock.willAutoCorrect)
    }

    @Test fun `dictionary words that are capitalised are shown in lowercase`() {
        setVb(bestInMiddle = false)
        listOf(
            "monday" to listOf(word("Monday")),
            "nasa" to listOf(word("NASA")),
            "iphone" to listOf(word("iPhone"), word("iPhones", 600000)),
            "english" to listOf(word("English"), word("Englishman", 600000)),
        ).forEach { (typed, results) ->
            FakeDictionary.defaultTyping = results
            val sw = suggested(typed)
            assertTrue(sw.words.none { w -> w.any { it.isUpperCase() } }, "$typed: ${sw.words}")
            assertEquals(typed, sw.words.first())
            assertFalse(sw.willAutoCorrect, typed)
            assertTrue(sw.typedWordValid, typed)
        }
        FakeDictionary.defaultTyping = listOf(word("iPhone"), word("iPhones", 600000))
        assertEquals(listOf("iphone", "iphones"), suggested("iphone").words)
    }

    @Test fun `autocorrection and every suggestion are lowercase`() {
        setVb(bestInMiddle = false)
        FakeDictionary.defaultTyping = listOf(word("Monday", 700000), word("Money", 500000), word("Mondays", 400000))
        val sw = suggested("monady")
        assertTrue(sw.willAutoCorrect)
        assertEquals(listOf("monady", "monday", "monady", "money", "mondays"), sw.words)

        setVb(keepLowercase = false, bestInMiddle = false)
        assertEquals(listOf("monady", "Monday", "monady", "Money", "Mondays"), suggested("monady").words)
    }

    @Test fun `typed capitals give the normal behaviour`() {
        FakeDictionary.defaultTyping = listOf(word("Monday", 700000), word("Money", 500000), word("McDonald's", 400000))
        listOf("Monady", "MONADY", "McDonalds", "mcDonalds", "iPhone").forEach { typed ->
            setVb(keepLowercase = true, bestInMiddle = false)
            val on = suggested(typed)
            setVb(keepLowercase = false, bestInMiddle = false)
            val off = suggested(typed)
            assertEquals(off.words, on.words, typed)
            assertEquals(off.willAutoCorrect, on.willAutoCorrect, typed)
        }
        setVb(bestInMiddle = false)
        assertTrue("Monday" in suggested("Monady").words) // shift on the first letter
        assertTrue("MONDAY" in suggested("MONADY").words) // caps lock
        assertTrue("McDonald's" in suggested("McDonalds").words) // capital in the middle
    }

    @Test fun `Shift state of the keyboard counts as a requested capital`() {
        FakeDictionary.defaultTyping = listOf(word("Monday", 700000), word("Money", 500000))
        setVb(bestInMiddle = false)
        // Shift tapped before the first letter: the manually shifted keyboard capitalizes the suggestions as usual
        val sw = suggested("m", capsMode = CapsMode.MANUAL)
        setVb(keepLowercase = false, bestInMiddle = false)
        assertEquals(suggested("m", capsMode = CapsMode.MANUAL).words, sw.words)
        assertTrue(sw.words.any { it == "Monday" })
    }

    @Test fun `next word predictions are lowercase except I forms`() {
        FakeDictionary.nextWord = listOf(word("Paris", 300), word("I", 290), word("I'm", 280), word("Monday", 250), word("I'll", 240))
        setVb()
        val sw = suggested("")
        assertEquals(listOf("paris", "I", "I'm", "monday", "I'll"), sw.words)

        // automatic capitalization (sentence start) and Shift are requested capitals: normal behavior
        assertEquals(listOf("Paris", "I", "I'm", "Monday", "I'll"), suggested("", capsMode = CapsMode.AUTO).words)
        assertEquals(listOf("Paris", "I", "I'm", "Monday", "I'll"), suggested("", capsMode = CapsMode.MANUAL).words)

        setVb(keepLowercase = false)
        assertEquals(listOf("Paris", "I", "I'm", "Monday", "I'll"), suggested("").words)
    }

    @Test fun `glide typing suggestions are lowercase unless shifted`() {
        FakeDictionary.glide = listOf(word("Paris", 100), word("Pairs", 90), word("I'm", 80))
        setVb()
        assertEquals(listOf("paris", "pairs", "I'm"), suggested("", gesture = true).words)
        assertEquals(listOf("Paris", "Pairs", "I'm"), suggested("", gesture = true, capsMode = CapsMode.MANUAL).words)
        setVb(keepLowercase = false)
        assertEquals(listOf("Paris", "Pairs", "I'm"), suggested("", gesture = true).words)
    }

    // ---------- rule 2: automatic I ----------

    @Test fun `i and its contractions are autocorrected to the capital form`() {
        setVb(bestInMiddle = false)
        listOf("i" to "I", "i'm" to "I'm", "i'll" to "I'll", "i've" to "I've", "i'd" to "I'd", "i’m" to "I’m").forEach { (typed, corrected) ->
            FakeDictionary.defaultTyping = emptyList() // even without any help from the dictionary
            val sw = suggested(typed)
            assertTrue(sw.willAutoCorrect, typed)
            assertEquals(listOf(typed, corrected, typed), sw.words, typed)
            assertEquals(corrected, sw.getInfo(SuggestedWords.INDEX_OF_AUTO_CORRECTION).word)

            FakeDictionary.defaultTyping = listOf(word(corrected, 1500000), word("it", 600000))
            val sw2 = suggested(typed)
            assertTrue(sw2.willAutoCorrect, typed)
            assertEquals(listOf(typed, corrected, typed, "it"), sw2.words, typed)
        }
    }

    @Test fun `automatic I does not need the autocorrection setting and works with every other switch`() {
        FakeDictionary.defaultTyping = emptyList()
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CORRECTION, false) }
        listOf(true, false).forEach { keepLowercase ->
            setVb(keepLowercase = keepLowercase, bestInMiddle = false)
            val sw = suggested("i'm")
            assertTrue(sw.willAutoCorrect, "keepLowercase=$keepLowercase")
            assertEquals("I'm", sw.getInfo(1).word)
        }
        // other words are not corrected without the autocorrection setting
        FakeDictionary.defaultTyping = listOf(word("hello", 700000))
        assertFalse(suggested("henlo").willAutoCorrect)
    }

    @Test fun `ill, im, ive and id typed without apostrophe get the dictionary's I form with a capital I`() {
        listOf(true, false).forEach { keepLowercase ->
            setVb(keepLowercase = keepLowercase, bestInMiddle = false)
            listOf(
                "ill" to listOf(word("ill", 1500000), whitelisted("I'll")),
                "id" to listOf(word("id", 1500000), whitelisted("I'd")),
                "im" to listOf(whitelisted("I'm"), word("in", 600000)),
                "ive" to listOf(whitelisted("I've")),
            ).forEach { (typed, results) ->
                FakeDictionary.defaultTyping = results
                val sw = suggested(typed)
                assertTrue(sw.willAutoCorrect, "$typed keepLowercase=$keepLowercase")
                assertEquals(typed, sw.words[0])
                assertEquals("I'" + (if (typed == "ill") "ll" else if (typed == "id") "d" else if (typed == "im") "m" else "ve"), sw.getInfo(1).word)
                assertEquals(typed, sw.getInfo(2).word) // typed word stays reachable next to it
            }
        }
        // with automatic I off and rule 3 on there is no capital I to keep
        setVb(autoI = false, bestInMiddle = false)
        FakeDictionary.defaultTyping = listOf(word("ill", 1500000), whitelisted("I'll"))
        assertEquals("i'll", suggested("ill").getInfo(1).word)
        // stock
        setVb(autoI = false, keepLowercase = false, bestInMiddle = false)
        assertEquals("I'll", suggested("ill").getInfo(1).word)
    }

    @Test fun `I forms keep their capital only while automatic I is on`() {
        FakeDictionary.defaultTyping = listOf(whitelisted("I'm"))
        setVb(autoI = false, bestInMiddle = false)
        assertEquals("i'm", suggested("im").getInfo(1).word)
        setVb(autoI = true, bestInMiddle = false)
        assertEquals("I'm", suggested("im").getInfo(1).word)
    }

    @Test fun `typed capital I is left alone`() {
        setVb(bestInMiddle = false)
        FakeDictionary.defaultTyping = emptyList()
        listOf("I", "I'm", "I'LL", "Im").forEach { typed ->
            assertFalse(suggested(typed).willAutoCorrect, typed)
        }
    }

    @Test fun `no automatic I outside English or in URL, email and password fields`() {
        setVb(bestInMiddle = false)
        FakeDictionary.defaultTyping = emptyList()
        FakeDictionary.locale = Locale("pl")
        assertFalse(suggested("i").willAutoCorrect)
        FakeDictionary.locale = Locale.ENGLISH
        assertTrue(suggested("i").willAutoCorrect)
        listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        ).forEach {
            startField(it)
            assertFalse(suggested("i").willAutoCorrect, "inputType $it")
            assertFalse(suggested("i'm").willAutoCorrect, "inputType $it")
        }
    }

    @Test fun `automatic I switched off gives the dictionary's behaviour`() {
        setVb(autoI = false, keepLowercase = false, bestInMiddle = false)
        FakeDictionary.defaultTyping = emptyList()
        assertFalse(suggested("i").willAutoCorrect)
        assertEquals(listOf("i"), suggested("i").words)
    }

    // ---------- rule 6: text replacements ----------

    @Test fun `shortcut is the autocorrection exactly as written and typed word is next to it`() {
        TextReplacements.publish("en", mapOf("omw" to "On my way, see you in 5 Minutes!"))
        setVb(bestInMiddle = false)
        FakeDictionary.defaultTyping = emptyList()
        suggested("omw").let {
            assertTrue(it.willAutoCorrect)
            assertEquals(listOf("omw", "On my way, see you in 5 Minutes!", "omw"), it.words)
        }
        // the native suggestion for the same text is reused, other words follow
        FakeDictionary.defaultTyping = listOf(shortcut("On my way, see you in 5 Minutes!"), word("owl", 600000))
        suggested("omw").let {
            assertTrue(it.willAutoCorrect)
            assertEquals(listOf("omw", "On my way, see you in 5 Minutes!", "omw", "owl"), it.words)
        }
        // shifted or capitalized trigger: the expansion is still exactly as written
        FakeDictionary.defaultTyping = emptyList()
        assertEquals("On my way, see you in 5 Minutes!", suggested("Omw").getInfo(1).word)
        assertEquals("On my way, see you in 5 Minutes!", suggested("OMW").getInfo(1).word)
        // not a shortcut
        assertFalse(suggested("omwx").willAutoCorrect)
    }

    @Test fun `shortcut works when autocorrection is off and is not lowercased`() {
        TextReplacements.publish("en", mapOf("ge" to "Good Evening"))
        FakeDictionary.defaultTyping = listOf(shortcut("Good Evening"))
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CORRECTION, false) }
        setVb(bestInMiddle = false)
        suggested("ge").let {
            assertTrue(it.willAutoCorrect)
            assertEquals("Good Evening", it.getInfo(1).word)
        }
    }

    @Test fun `native shortcut suggestions are exempt from lowercasing`() {
        FakeDictionary.defaultTyping = listOf(shortcut("Good Evening"), word("game", 600000))
        setVb(bestInMiddle = false)
        assertTrue("Good Evening" in suggested("gd").words)
    }

    @Test fun `shortcuts switched off`() {
        TextReplacements.publish("en", mapOf("omw" to "On my way"))
        FakeDictionary.defaultTyping = emptyList()
        setVb(expandShortcuts = false, bestInMiddle = false)
        assertFalse(suggested("omw").willAutoCorrect)
        assertEquals(listOf("omw"), suggested("omw").words)
    }

    @Test fun `no shortcut expansion in a password or URL field`() {
        TextReplacements.publish("en", mapOf("omw" to "On my way"))
        FakeDictionary.defaultTyping = emptyList()
        startField(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        assertFalse(suggested("omw").willAutoCorrect)
    }

    // ---------- rule 4: arrangement of the strip ----------

    @Test fun `typed word is in the middle without autocorrection, correction in the middle and typed word left with one`() {
        setVb() // bestInMiddle on
        // valid word typed: it is what Space inserts
        FakeDictionary.defaultTyping = listOf(word("hello", 1500000), word("hell", 600000), word("help", 500000))
        assertEquals(listOf("hell", "hello", "help"), strip(suggested("hello")))
        // unknown word, no autocorrection: typed word still in the middle
        FakeDictionary.defaultTyping = listOf(word("hello", 10000), word("hell", 9000))
        suggested("henlo").let {
            assertFalse(it.willAutoCorrect)
            assertEquals(listOf("hello", "henlo", "hell"), strip(it))
        }
        // pending autocorrection: correction in the middle, typed word left, rest fills right
        FakeDictionary.defaultTyping = listOf(word("hello", 650000), word("hell", 620000), word("hem", 100000))
        suggested("henlo").let {
            assertTrue(it.willAutoCorrect)
            assertEquals(listOf("henlo", "hello", "hell"), strip(it))
        }
        // nothing typed: best prediction in the middle
        FakeDictionary.nextWord = listOf(word("the", 300), word("to", 280), word("and", 250))
        assertEquals(listOf("to", "the", "and"), strip(suggested("")))
    }

    @Test fun `stock arrangement without the switch shows the best suggestion in the middle`() {
        setVb(bestInMiddle = false)
        FakeDictionary.defaultTyping = listOf(word("hello", 1500000), word("hell", 600000), word("help", 500000))
        assertEquals(listOf("help", "hell", null), strip(suggested("hello")))
        // HeliBoard's own option has the same effect as the Vibeboard switch
        latinIME.prefs().edit { putBoolean(Settings.PREF_CENTER_SUGGESTION_TEXT_TO_ENTER, true) }
        assertEquals(listOf("hell", "hello", "help"), strip(suggested("hello")))
    }

    // ---------- helpers ----------

    private val SuggestedWords.words get() = suggestedWordInfoList.map { it.word }

    private fun setVb(autoI: Boolean = true, keepLowercase: Boolean = true, bestInMiddle: Boolean = true, expandShortcuts: Boolean = true) {
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_AUTO_I, autoI)
            putBoolean(VbTypingSettings.PREF_KEEP_LOWERCASE, keepLowercase)
            putBoolean(VbTypingSettings.PREF_BEST_IN_MIDDLE, bestInMiddle)
            putBoolean(VbTypingSettings.PREF_EXPAND_SHORTCUTS, expandShortcuts)
        }
    }

    /** makes the settings values describe an input field of this type (the keyboard would do this when a field gets focus) */
    private fun startField(inputType: Int) {
        val editorInfo = EditorInfo().apply { this.inputType = inputType }
        Settings.getInstance().loadSettings(latinIME, Locale.ENGLISH, InputAttributes(editorInfo, false, latinIME.packageName))
    }

    private fun enableAutocorrect() {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_AUTO_CORRECTION, true)
            putFloat(Settings.PREF_AUTO_CORRECT_CONFIDENCE, 0.9f)
            putBoolean(Settings.PREF_MORE_AUTO_CORRECTION, true)
        }
        suggest.setAutoCorrectionThreshold(Settings.getValues().mAutoCorrectionThreshold)
    }

    private fun suggested(typedWord: String, gesture: Boolean = false, capsMode: CapsMode = CapsMode.OFF): SuggestedWords {
        suggest.setAutoCorrectionThreshold(Settings.getValues().mAutoCorrectionThreshold)
        val wc = WordComposer()
        if (gesture) wc.setBatchInputPointers(InputPointers(1))
        StringUtils.toCodePointArray(typedWord).forEach {
            val e = Event.createEventForCodePointFromAlreadyTypedText(it, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE)
            wc.applyProcessedEvent(wc.processEvent(e))
        }
        if (gesture) wc.setCapitalizedModeAtStartComposingTime(capsMode)
        wc.adviseCapitalizedModeBeforeFetchingSuggestions(capsMode)
        val params = KeyboardParams()
        params.GRID_HEIGHT = 1
        params.GRID_WIDTH = 1
        params.mId = KeyboardLayoutSet.getFakeKeyboardId(when (capsMode) {
            CapsMode.MANUAL_LOCKED -> KeyboardElement.ALPHABET_SHIFT_LOCKED
            CapsMode.MANUAL -> KeyboardElement.ALPHABET_MANUAL_SHIFTED
            CapsMode.AUTO -> KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
            else -> KeyboardElement.ALPHABET
        })
        suggest.clearNextWordSuggestionsCache()
        return suggest.getSuggestedWords(wc, null, NgramContext.EMPTY_PREV_WORDS_INFO, Keyboard(params),
            Settings.getValues().mSettingsValuesForSuggestion, Settings.getValues().mAutoCorrectEnabled, InputStyle.TYPING, 0)
    }

    /** the words in the three slots of the suggestion strip, left to right, exactly as the strip layout assigns them */
    private fun strip(sw: SuggestedWords): List<String?> {
        val omitTypedWord = Class.forName("helium314.keyboard.latin.suggestions.SuggestionStripLayoutHelper")
            .getDeclaredMethod("shouldOmitTypedWord", InputStyle::class.java, Boolean::class.java, Boolean::class.java)
            .apply { isAccessible = true }
            .invoke(null, sw.inputStyle, false, true) as Boolean
        val position = Class.forName("helium314.keyboard.latin.suggestions.SuggestionStripLayoutHelper").getDeclaredMethod("getPositionInSuggestionStrip",
            Int::class.java, Boolean::class.java, Boolean::class.java, Int::class.java, Int::class.java)
            .apply { isAccessible = true }
        val slots = arrayOfNulls<String>(3)
        sw.suggestedWordInfoList.forEachIndexed { index, info ->
            val pos = position.invoke(null, index, sw.willAutoCorrect, omitTypedWord, 1, 0) as Int
            if (pos in 0..2 && slots[pos] == null) slots[pos] = info.word
        }
        return slots.toList()
    }
}
