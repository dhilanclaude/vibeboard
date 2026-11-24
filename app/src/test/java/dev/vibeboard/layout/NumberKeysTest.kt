// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The "Number key long press" setting: what the number row offers at each value, the default, and what a stored or missing value gives. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class NumberKeysTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private fun subtype(): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"en_US\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale("en_US").setLanguageTag("en-US")
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    @AfterTest fun restore() = latinIME.prefs().edit { remove(Settings.PREF_VB_NUMBER_KEYS); remove(Settings.PREF_SHOW_NUMBER_ROW); remove(Settings.PREF_SHOW_NUMBER_ROW_HINTS) }

    private fun mode(v: String?) = latinIME.prefs().edit { if (v == null) remove(Settings.PREF_VB_NUMBER_KEYS) else putString(Settings.PREF_VB_NUMBER_KEYS, v) }

    private fun numberRow(element: KeyboardElement = KeyboardElement.ALPHABET): List<Key.KeyParams> {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true) }
        val lp = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(lp, value)
        set("editorInfo", EditorInfo()); set("subtype", RichInputMethodSubtype.get(subtype())); set("keyboardWidth", 500); set("keyboardHeight", 300)
        set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, lp)); builder.build()
        @Suppress("UNCHECKED_CAST")
        val all = KeyboardBuilder::class.java.getDeclaredField("keysInRows").apply { isAccessible = true }.get(builder) as List<List<Key.KeyParams>>
        return all.first().filter { !it.isSpacer }
    }

    private fun Key.KeyParams.popups() = mPopupKeys?.mapNotNull { it.mLabel }.orEmpty()
    private val digits = "1234567890".map { it.toString() }

    @Test fun theDefaultIsNothingAndAFreshInstallGetsIt() {
        assertEquals("none", Defaults.PREF_VB_NUMBER_KEYS)
        mode(null)
        assertEquals("none", Settings.getValues().mVbNumberKeys)
        val row = numberRow()
        assertEquals(digits, row.map { it.mLabel })
        for (k in row) { assertTrue(k.popups().isEmpty(), "popups of ${k.mLabel}: ${k.popups()}"); assertNull(k.mHintLabel, "hint of ${k.mLabel}") }
    }

    @Test fun nothingModeHasNoPopupAndNoHintEvenWithTheNumberRowHintsSetting() {
        mode("none"); latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW_HINTS, true) }
        for (k in numberRow()) { assertTrue(k.popups().isEmpty()); assertNull(k.mHintLabel) }
    }

    @Test fun latexSymbolsOnTheNumberKeysWithTheirHint() {
        mode("latex")
        val row = numberRow()
        assertEquals(digits, row.map { it.mLabel })
        assertEquals(listOf("%", "~", "|", "{", "\\", "}", "_", "^", "$", "&"), row.map { it.popups().singleOrNull() })
        assertEquals(listOf("%", "~", "|", "{", "\\", "}", "_", "^", "$", "&"), row.map { it.mHintLabel })
        assertEquals(10, row.map { it.popups().single() }.toSet().size)
        assertEquals(setOf("\\", "_", "^", "{", "}", "$", "&", "~", "|"), VbLayout.LATEX_SYMBOLS.drop(1).filter { it != "%" }.toSet() + VbLayout.LATEX_SYMBOLS[4])
    }

    @Test fun shiftSymbolsOnTheNumberKeys() {
        mode("shift")
        val row = numberRow()
        val want = "! @ # $ % ^ & * ( )".split(" ")
        assertEquals(want, row.map { it.popups().singleOrNull() })
        assertEquals(want, row.map { it.mHintLabel })
    }

    @Test fun superscriptsAndFractionsAreTodaysPopups() {
        mode("super")
        val row = numberRow()
        assertEquals(listOf("¹", "½", "⅓", "¼", "⅛"), row[0].popups())
        assertEquals(listOf("²", "⅔"), row[1].popups())
        assertEquals(listOf("⁰", "ⁿ", "∅"), row[9].popups())
        assertTrue(row.all { it.popups().isNotEmpty() })
        assertNull(row[0].mHintLabel)   // today's number keys show no hint
    }

    @Test fun theFirstSymbolsPageUsesTheSameRow() {
        for (m in listOf("none", "latex", "shift", "super")) {
            mode(m)
            val letters = numberRow(KeyboardElement.ALPHABET).map { it.popups() to it.mHintLabel }
            val symbols = numberRow(KeyboardElement.SYMBOLS).map { it.popups() to it.mHintLabel }
            assertEquals(letters, symbols, "mode $m")
        }
    }

    @Test fun aMissingOrUnknownStoredValueIsTheDefault() {
        assertEquals("none", VbLayout.normalizeNumberKeyMode(null))
        assertEquals("none", VbLayout.normalizeNumberKeyMode("superscripts"))
        assertEquals("none", VbLayout.normalizeNumberKeyMode(""))
        for (m in listOf("none", "latex", "shift", "super")) assertEquals(m, VbLayout.normalizeNumberKeyMode(m))
        mode("garbage")
        for (k in numberRow()) assertTrue(k.popups().isEmpty())
    }

    @Test fun everyTypedSymbolIsOneCharacterAndNoDigitKeepsASuperscript() {
        for (s in VbLayout.LATEX_SYMBOLS + VbLayout.SHIFT_SYMBOLS) assertEquals(1, s.length)
        assertEquals(10, VbLayout.LATEX_SYMBOLS.size); assertEquals(10, VbLayout.SHIFT_SYMBOLS.size)
    }
}
