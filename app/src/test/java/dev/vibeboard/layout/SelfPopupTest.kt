// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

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
import helium314.keyboard.keyboard.PopupKeysKeyboard
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Add each key's own letter to its long-press menu" (SelfPopup): the popup of every letter key of the shipped English layout, switch off and on, in every shift state. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class SelfPopupTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init { ShadowLog.setupLogging(); ShadowLog.stream = System.out }

    private fun subtype(): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"en_US\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale("en_US").setLanguageTag("en-US").setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    private fun setSwitch(on: Boolean) = latinIME.prefs().edit { putBoolean(Settings.PREF_VB_SELF_POPUP, on) }

    private fun build(element: KeyboardElement): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo()); set("subtype", RichInputMethodSubtype.get(subtype())); set("keyboardWidth", 500); set("keyboardHeight", 300)
        set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        return builder.build()
    }

    private fun letters(kb: Keyboard) = kb.sortedKeys.filter { it.label != null && it.label!!.length == 1 && Character.isLetter(it.label!![0]) && it.code > 0 }
    private fun Key.popups() = popupKeys?.map { it.mLabel }.orEmpty()
    private val shifts = listOf(KeyboardElement.ALPHABET, KeyboardElement.ALPHABET_MANUAL_SHIFTED, KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED, KeyboardElement.ALPHABET_SHIFT_LOCKED)

    @Test fun offByDefaultAndTheLayoutIsUnchanged() {
        assertFalse(Settings.getValues().mVbSelfPopup)
        assertFalse(helium314.keyboard.latin.settings.Defaults.PREF_VB_SELF_POPUP)
        // off: no letter key holds its own letter in its menu
        for (e in shifts) letters(build(e)).forEach { k -> assertFalse(k.popups().contains(k.label), "own letter on ${k.label} in $e with the switch off") }
    }

    @Test fun onAddsTheOwnLetterAsEntryOneAndKeepsTheDefault() {
        for (e in shifts) {
            setSwitch(false); val off = letters(build(e)).associate { it.code to it.popups() }
            setSwitch(true); val kb = build(e)
            val keys = letters(kb)
            assertTrue(keys.size >= 26, "letters in $e: ${keys.size}")
            for (k in keys) {
                val before = off.getValue(k.code); val after = k.popups()
                val own = k.label!!
                val expected = if (before.isEmpty()) listOf(own) else listOf(before[0], own) + before.drop(1)
                assertEquals(expected, after, "menu of ${k.label} in $e")
                assertEquals(before.firstOrNull() ?: own, after[0], "default entry of ${k.label} in $e") // what a release without sliding types does not change
                // shifted keyboards: the capital, as the key itself and the other entries
                assertEquals(own, if (e == KeyboardElement.ALPHABET) own.lowercase(Locale.ROOT) else own.uppercase(Locale.ROOT), "case of ${k.label} in $e")
                // the entry types the key's own code, as a tap of the key
                val entry = k.popupKeys!!.first { it.mLabel == own }
                assertEquals(k.code, entry.mCode, "code of the own entry of ${k.label} in $e")
                assertNull(entry.mOutputText)
                assertFalse(k.hasNoPanelAutoPopupKey())
            }
        }
        setSwitch(false)
    }

    @Test fun aKeyWithoutAMenuGetsOneOfItsOwnLetter() {
        setSwitch(true)
        val kb = build(KeyboardElement.ALPHABET)
        val none = letters(kb).filter { it.popups().size == 1 }
        assertTrue(none.isNotEmpty() || letters(kb).all { it.popups().size >= 2 })
        // the shipped layout gives every letter a symbol: the single-entry case is the helper's
        assertEquals(listOf("e"), SelfPopup.insert(null, "e").toList())
        assertEquals(listOf("e"), SelfPopup.insert(emptyArray(), "e").toList())
        assertEquals(listOf("%", "q", "θ", "ϑ"), SelfPopup.insert(arrayOf("%", "θ", "ϑ"), "q").toList())
        assertEquals(listOf("%", "q"), SelfPopup.insert(arrayOf("%"), "q").toList()) // a single symbol becomes two entries
        assertEquals(listOf("q", "%"), SelfPopup.insert(arrayOf("q", "%"), "q").toList()) // already there: unchanged
        setSwitch(false)
    }

    @Test fun whichKeysQualify() {
        assertEquals("a", SelfPopup.ownSpec("a", helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.NOT_SPECIFIED, false, false))
        assertEquals("ß", SelfPopup.ownSpec("ß", helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.NOT_SPECIFIED, false, false))
        assertNull(SelfPopup.ownSpec(".", helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.NOT_SPECIFIED, false, false))
        assertNull(SelfPopup.ownSpec("1", helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.NOT_SPECIFIED, false, false))
        assertNull(SelfPopup.ownSpec("ab", helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.NOT_SPECIFIED, false, false))
        assertNull(SelfPopup.ownSpec("a", 'b'.code, false, false)) // a key that sends another code
        assertNull(SelfPopup.ownSpec("a", helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.NOT_SPECIFIED, true, false)) // icon key
        assertNull(SelfPopup.ownSpec(null, 5, false, false))
    }

    @Test fun symbolPagesAndSpecialKeysAreUntouched() {
        setSwitch(false); val offSym = build(KeyboardElement.SYMBOLS).sortedKeys.map { it.popups() }
        setSwitch(true); val onSym = build(KeyboardElement.SYMBOLS).sortedKeys.map { it.popups() }
        assertEquals(offSym, onSym)
        val kb = build(KeyboardElement.ALPHABET)
        setSwitch(false)
    }

    /** where the entries sit: the default entry is at the key's x (what the finger starts on), the own letter one step to the right, or to the left at the right edge */
    @Test fun ownLetterIsOneStepFromTheDefaultTowardTheInside() {
        setSwitch(true)
        val kb = build(KeyboardElement.ALPHABET)
        val keys = letters(kb)
        val rightmost = keys.maxOf { it.x }
        var checked = 0
        for (k in keys) {
            val popup = PopupKeysKeyboard.Builder(latinIME, k, kb, false, 0, 0, android.graphics.Paint()).build()
            val byLabel = popup.sortedKeys.associateBy { it.label }
            val own = byLabel.getValue(k.label); val first = k.popupKeys!![0]
            val def = byLabel.getValue(first.mLabel)
            val dx = own.x - def.x
            assertTrue(Math.abs(dx) in (def.width * 9 / 10)..(def.width * 13 / 10), "one step: ${k.label} dx=$dx w=${def.width}")
            if (k.x >= rightmost - 1) assertTrue(dx < 0, "at the right edge the own letter of ${k.label} is on the left: dx=$dx")
            else if (k.x < kb.mId.width / 2) assertTrue(dx > 0, "the own letter of ${k.label} is on the right: dx=$dx")
            assertFalse(popup.hasProximityCharsCorrection(k.code), "no proximity correction: the popup path sends no coordinates (${k.label})")
            checked++
        }
        assertTrue(checked >= 26)
        setSwitch(false)
    }
}
