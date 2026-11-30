// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.start

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class SlideOpensPopupTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @BeforeTest fun resetPrefs() = latinIME.prefs().edit { clear() }

    // ---- the pure decision logic ----

    private fun allowed(code: Int = 'e'.code, enabled: Boolean = true, letters: Boolean = true, popups: Boolean = true,
                        modifier: Boolean = false, noPanel: Boolean = false) =
        SlideOpensPopup.allowed(enabled, letters, code, popups, modifier, noPanel)

    @Test fun movementThreshold() {
        val w = 100
        assertEquals(0.5f, SlideOpensPopup.THRESHOLD)
        assertFalse(SlideOpensPopup.movedFarEnough(0, 0, w))
        assertFalse(SlideOpensPopup.movedFarEnough(20, 10, w)) // tap jitter, fast typing roll
        assertFalse(SlideOpensPopup.movedFarEnough(50, 0, w)) // exactly half a key is not more than half
        assertTrue(SlideOpensPopup.movedFarEnough(51, 0, w))
        assertTrue(SlideOpensPopup.movedFarEnough(-60, 0, w)) // any direction
        assertTrue(SlideOpensPopup.movedFarEnough(0, 60, w))
        assertTrue(SlideOpensPopup.movedFarEnough(40, 40, w)) // diagonal: 56.6
        assertFalse(SlideOpensPopup.movedFarEnough(35, 35, w)) // 49.5
        assertTrue(SlideOpensPopup.movedFarEnough(30, 0, 50)) // scales with the key width
    }

    @Test fun keysAndSettings() {
        assertTrue(allowed())
        assertTrue(allowed(code = '.'.code))
        assertTrue(allowed(code = '1'.code))
        // settings
        assertFalse(allowed(enabled = false))
        assertFalse(allowed(letters = false)) // letters excluded on their own
        assertTrue(allowed(code = '.'.code, letters = false)) // other keys still work
        assertFalse(allowed(code = '.'.code, enabled = false, letters = true))
        // keys without popups, with the auto popup, or modifiers
        assertFalse(allowed(popups = false))
        assertFalse(allowed(noPanel = true))
        assertFalse(allowed(modifier = true))
        // keys with swipes or page switching
        for (code in listOf(Constants.CODE_SPACE, KeyCode.DELETE, KeyCode.SHIFT, KeyCode.CAPS_LOCK, KeyCode.SYMBOL_ALPHA,
            KeyCode.SYMBOL, KeyCode.ALPHA, KeyCode.LANGUAGE_SWITCH, KeyCode.NUMPAD, KeyCode.DPAD))
            assertFalse(allowed(code = code), "code $code")
    }

    @Test fun defaultsAreOn() {
        assertTrue(Defaults.PREF_VB_SLIDE_POPUP)
        assertTrue(Defaults.PREF_VB_SLIDE_POPUP_LETTERS)
        assertEquals("vb_slide_opens_popup", Settings.PREF_VB_SLIDE_POPUP)
        assertEquals("vb_slide_opens_popup_letters", Settings.PREF_VB_SLIDE_POPUP_LETTERS)
        val s = Settings.getValues().mVbStart
        assertTrue(s.slideOpensPopup)
        assertTrue(s.slideOpensPopupLetters)
    }

    // ---- on the real keys of the shipped English layout ----

    private fun subtype(): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"en_US\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale("en_US").setLanguageTag("en-US")
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    private fun keyboard(element: KeyboardElement): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any?) =
            KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo())
        set("subtype", RichInputMethodSubtype.get(subtype()))
        set("keyboardWidth", 1000)
        set("keyboardHeight", 600)
        set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        return builder.build()
    }

    private fun Keyboard.key(code: Int): Key = assertNotNull(sortedKeys.firstOrNull { it.code == code }, "key $code")
    private fun Keyboard.eligible(code: Int, free: Boolean = true) = SlideOpensPopup.eligible(key(code), this, free)

    @Test fun realKeys() {
        latinIME.prefs().edit { putString(Settings.PREF_VB_NUMBER_KEYS, "super") } // the number keys have popups in this value of the number key setting only
        val kb = keyboard(KeyboardElement.ALPHABET)
        assertTrue(kb.eligible('.'.code)) // the period key: its menu holds "?" and "!"
        assertTrue(kb.eligible('e'.code))
        assertTrue(kb.eligible('1'.code))
        assertFalse(kb.eligible(' '.code))
        assertFalse(kb.eligible(KeyCode.DELETE))
        assertFalse(kb.eligible(KeyCode.SHIFT))
        assertFalse(kb.eligible(KeyCode.SYMBOL_ALPHA))
        assertFalse(kb.eligible('.'.code, free = false)) // swipe / gesture typing input mode active
        assertEquals(listOf("?", "!"), kb.key('.'.code).popupKeys!!.map { it.mLabel })
        // letters can be excluded separately
        latinIME.prefs().edit { putBoolean(Settings.PREF_VB_SLIDE_POPUP_LETTERS, false) }
        assertFalse(kb.eligible('e'.code))
        assertTrue(kb.eligible('.'.code))
        assertTrue(kb.eligible('1'.code))
        // and everything at once
        latinIME.prefs().edit { putBoolean(Settings.PREF_VB_SLIDE_POPUP, false) }
        assertFalse(kb.eligible('.'.code))
        assertFalse(kb.eligible('1'.code))
    }

    @Test fun nothingWithoutPopupsOrOnAKeyboardWithoutKey() {
        val kb = keyboard(KeyboardElement.ALPHABET)
        assertFalse(SlideOpensPopup.eligible(null, kb, true))
        assertFalse(SlideOpensPopup.eligible(kb.key('e'.code), null, true))
    }

    // ---- the distance setting (vb_slide_opens_popup_distance, percent of the key's width) ----

    @Test fun distanceSettingDefaultsToTheOldThreshold() {
        assertEquals(50, Defaults.PREF_VB_SLIDE_POPUP_DISTANCE)
        assertEquals(SlideOpensPopup.THRESHOLD, SlideOpensPopup.DEFAULT_PERCENT / 100f)
        assertEquals("vb_slide_opens_popup_distance", Settings.PREF_VB_SLIDE_POPUP_DISTANCE)
        assertEquals(50, Settings.getValues().mVbStart.slideOpensPopupPercent)
        // the default distance gives exactly the old decisions
        for (d in listOf(0, 20, 49, 50, 51, 60, 100))
            assertEquals(SlideOpensPopup.movedFarEnough(d, 0, 100), SlideOpensPopup.movedFarEnough(d, 0, 100, 50), "d=$d")
    }

    @Test fun distanceSettingMovesTheCutoff() {
        assertFalse(SlideOpensPopup.movedFarEnough(25, 0, 100, 25))
        assertTrue(SlideOpensPopup.movedFarEnough(26, 0, 100, 25))
        assertFalse(SlideOpensPopup.movedFarEnough(70, 0, 100, 75))
        assertTrue(SlideOpensPopup.movedFarEnough(76, 0, 100, 75))
        assertTrue(SlideOpensPopup.movedFarEnough(0, -60, 100, 50)) // any direction
        assertFalse(SlideOpensPopup.movedFarEnough(100, 0, 100, 100))
        assertTrue(SlideOpensPopup.movedFarEnough(101, 0, 100, 100))
        // outside the slider's range the nearest end is used
        assertTrue(SlideOpensPopup.movedFarEnough(26, 0, 100, 10))
        assertFalse(SlideOpensPopup.movedFarEnough(24, 0, 100, 10))
        assertFalse(SlideOpensPopup.movedFarEnough(100, 0, 100, 300))
        assertTrue(SlideOpensPopup.movedFarEnough(101, 0, 100, 300))
        // the distance scales with the key's width
        assertTrue(SlideOpensPopup.movedFarEnough(16, 0, 50, 25))
        assertFalse(SlideOpensPopup.movedFarEnough(12, 0, 50, 25))
    }

    @Test fun distanceIsReadFromThePreferenceAndKeptInItsRange() {
        latinIME.prefs().edit { putInt(Settings.PREF_VB_SLIDE_POPUP_DISTANCE, 30) }
        assertEquals(30, Settings.getValues().mVbStart.slideOpensPopupPercent)
        latinIME.prefs().edit { putInt(Settings.PREF_VB_SLIDE_POPUP_DISTANCE, 5) }
        assertEquals(SlideOpensPopup.MIN_PERCENT, Settings.getValues().mVbStart.slideOpensPopupPercent)
        latinIME.prefs().edit { putInt(Settings.PREF_VB_SLIDE_POPUP_DISTANCE, 400) }
        assertEquals(SlideOpensPopup.MAX_PERCENT, Settings.getValues().mVbStart.slideOpensPopupPercent)
    }

    @Test fun switchOffMakesEveryKeyIneligibleWhateverTheDistance() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_VB_SLIDE_POPUP, false); putInt(Settings.PREF_VB_SLIDE_POPUP_DISTANCE, 25) }
        val kb = keyboard(KeyboardElement.ALPHABET)
        assertFalse(kb.eligible('.'.code))
        assertFalse(kb.eligible('e'.code))
    }
}
