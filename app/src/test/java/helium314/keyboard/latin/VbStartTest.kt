// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.start.StartSuggestions
import dev.vibeboard.start.VbStart
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the suggestion strip holds for an empty text box (the start suggestions or a hint), and picking one. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbStartTest : VbInputHarness() {
    private val hint get() = latinIME.getString(R.string.vb_start_hint)
    private val isStart get() = suggestedWords is StartSuggestions

    private fun configure(left: String = "", middle: String = "", right: String = "") = latinIME.prefs().edit {
        putString(Settings.PREF_VB_START_SUGGESTION_PREFIX + 1, left)
        putString(Settings.PREF_VB_START_SUGGESTION_PREFIX + 2, middle)
        putString(Settings.PREF_VB_START_SUGGESTION_PREFIX + 3, right)
    }

    // ---- pure logic ----

    @Test fun appliesOnlyForAnEmptyFieldWithSuggestionsOn() {
        assertTrue(VbStart.applies(enabled = true, suggestionsEnabled = true, password = false, emptyField = true))
        assertFalse(VbStart.applies(false, true, false, true))
        assertFalse(VbStart.applies(true, false, false, true))
        assertFalse(VbStart.applies(true, true, true, true))
        assertFalse(VbStart.applies(true, true, false, false))
    }

    @Test fun contentOrderAndBlanks() {
        // the strip shows entry 0 in the middle, 1 left, 2 right
        val all = VbStart.build(listOf("left", "mid", "right"), "hint")
        assertEquals(listOf("mid", "left", "right"), all.suggestedWordInfoList.map { it.word })
        assertFalse(all.isHint)
        assertFalse(all.isObsoleteSuggestions)
        val onlyRight = VbStart.build(listOf("", "", "right"), "hint")
        assertEquals(listOf("", "", "right"), onlyRight.suggestedWordInfoList.map { it.word })
        val none = VbStart.build(listOf("", " ", ""), "hint")
        assertEquals(listOf("hint"), none.suggestedWordInfoList.map { it.word })
        assertTrue(none.isHint)
        assertTrue(none.isObsoleteSuggestions) // drawn subdued
    }

    // ---- in the keyboard ----

    @Test fun unconfiguredEmptyFieldShowsNoHint() {
        setText("")
        assertFalse(isStart)   // generation 2 era: the hint ("Tap to choose words...") is not shown; the keyboard's predictions or the stock strip stand
        assertTrue(strip.none { it == hint })
    }

    @Test fun configuredEmptyFieldShowsTheThreeSuggestions() {
        configure("Hello", "Thanks!", "On my way")
        setText("")
        assertTrue(isStart)
        assertEquals(listOf("Thanks!", "Hello", "On my way"), strip) // middle, left, right
        configure(middle = "Thanks!")
        setText("")
        assertEquals(listOf("Thanks!", "", ""), strip)
    }

    @Test fun featureOffGivesStockBehaviour() {
        configure("Hello", "Thanks!", "On my way")
        latinIME.prefs().edit { putBoolean(Settings.PREF_VB_START_ENABLED, false) }
        setText("")
        assertFalse(isStart)
        assertTrue(strip.none { it == hint || it == "Hello" })
    }

    @Test fun notInPasswordFields() {
        configure("Hello", "Thanks!", "On my way")
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertFalse(isStart)
    }

    @Test fun notWhereSuggestionsAreOff() {
        configure("Hello", "Thanks!", "On my way")
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_SUGGESTIONS, false) }
        setText("")
        assertFalse(isStart)
    }

    @Test fun onlyForACompletelyEmptyField() {
        configure("Hello", "Thanks!", "On my way")
        setText("hi")
        assertFalse(isStart)
        setText("hi there")
        setCursorPosition(0) // nothing before the cursor, but text after it
        assertFalse(isStart)
        setText("")
        assertTrue(isStart)
        type("a") // composing a word: normal behavior
        assertFalse(isStart)
    }

    @Test fun aTappedSuggestionIsInsertedAsWritten() {
        configure("im Heading OUT", "Thanks!", "On my way")
        setText("")
        pick("im Heading OUT")
        assertEquals("im Heading OUT ", text) // no lower-casing, no autocorrection, then the usual space
        assertFalse(isStart) // the field is no longer empty
        setText("")
        pick("Thanks!")
        assertEquals("Thanks! ", text)
        setText("")
        pick("On my way")
        assertEquals("On my way ", text)
    }

    @Test fun tappingTheHintInsertsNothing() {
        // the hint is no longer shown by the keyboard; a StartSuggestions hint that is picked (an older strip object) still inserts nothing
        setText("")
        val h = VbStart.build(listOf("", "", ""), hint)
        assertTrue(h.isHint)
        assertFalse(VbStart.handlePick(latinIME, null, h.suggestedWordInfoList[0]))
        assertEquals("", text)
    }

    @Test fun tappingABlankSlotInsertsNothing() {
        configure(middle = "Thanks!")
        setText("")
        val blank = suggestedWords.suggestedWordInfoList[1]
        assertTrue(VbStart.handlePick(latinIME, suggestedWords, blank))
        assertEquals("", text)
    }

    @Test fun otherSuggestionsAreNotOurs() {
        setText("")
        val normal = SuggestedWords(emptyList(), null, null, false, false, false, InputStyle.NONE, 0)
        assertFalse(VbStart.handlePick(latinIME, normal, VbStart.build(listOf("a", "b", "c"), "h").suggestedWordInfoList[0]))
    }
}
