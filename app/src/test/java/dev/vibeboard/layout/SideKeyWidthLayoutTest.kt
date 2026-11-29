// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.edit
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.SubtypeUtilsAdditional
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The 123 / abc key and the comma key have width settings like the Enter key, mirrored on the left side of the bottom row: the defaults are the
 * mirror of the right side (123 = Enter, comma = period), the same scale, the space bar takes the difference and stays usable at every extreme.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class SideKeyWidthLayoutTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private fun subtype(): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"en_US\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale("en_US").setLanguageTag("en-US")
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    /** these tests pin the arithmetic of the bottom row without the emoji key (a fresh install has it since defaults generation 2; the row with it is in SwiftKeyLayoutTest) */
    @kotlin.test.BeforeTest fun noEmojiKey() { latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, false) } }

    @kotlin.test.AfterTest fun restore() = latinIME.prefs().edit {
        remove(Settings.PREF_VB_ENTER_WIDTH); remove(Settings.PREF_VB_SYMBOLS_WIDTH); remove(Settings.PREF_VB_COMMA_WIDTH)
        remove(Settings.PREF_SHOW_NUMBER_ROW); remove(Settings.PREF_SHOW_EMOJI_KEY); remove(Settings.PREF_SHOW_LANGUAGE_SWITCH_KEY)
    }

    private fun settings(symbols: Int?, comma: Int?, enter: Int?) = latinIME.prefs().edit {
        for ((key, v) in listOf(Settings.PREF_VB_SYMBOLS_WIDTH to symbols, Settings.PREF_VB_COMMA_WIDTH to comma, Settings.PREF_VB_ENTER_WIDTH to enter))
            if (v == null) remove(key) else putInt(key, v)
    }

    private class Built(val keyboard: Keyboard, val bottom: List<Key.KeyParams>)

    private fun build(element: KeyboardElement, width: Int = 500, mode: KeyboardMode? = null): Built {
        val lp = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(lp, value)
        set("editorInfo", EditorInfo()); if (mode != null) set("mode", mode)
        set("subtype", RichInputMethodSubtype.get(subtype())); set("keyboardWidth", width); set("keyboardHeight", 300)
        set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, lp))
        val kb = builder.build()
        @Suppress("UNCHECKED_CAST")
        val all = KeyboardBuilder::class.java.getDeclaredField("keysInRows").apply { isAccessible = true }.get(builder) as List<List<Key.KeyParams>>
        return Built(kb, all.last().filter { !it.isSpacer })
    }

    private fun List<Key.KeyParams>.w() = map { Math.round(it.mWidth * 10000) / 10000f }
    private fun List<Key.KeyParams>.of(code: Int) = singleOrNull { it.mCode == code }

    @Test fun theScaleAndTheDefaultsMirrorTheRightSide() {
        // same range and step as the Enter key; 123 starts where Enter starts, comma where the period key is (0.15, the wide end)
        assertEquals(Defaults.PREF_VB_ENTER_WIDTH, Defaults.PREF_VB_SYMBOLS_WIDTH)
        assertEquals(0.15f, VbLayout.commaWidth(Defaults.PREF_VB_COMMA_WIDTH), 1e-6f)
        assertEquals(VbLayout.enterWidth(Defaults.PREF_VB_ENTER_WIDTH), VbLayout.symbolsWidth(Defaults.PREF_VB_SYMBOLS_WIDTH), 1e-6f)
        for (s in -20..120 step 10) {
            assertEquals(VbLayout.enterWidth(s), VbLayout.symbolsWidth(s), 1e-6f); assertEquals(VbLayout.enterWidth(s), VbLayout.commaWidth(s), 1e-6f)
        }
        assertEquals(0.10f, VbLayout.symbolsWidth(-5), 1e-6f); assertEquals(0.15f, VbLayout.commaWidth(5000), 1e-6f)
    }

    @Test fun aFreshInstallHasTheMirroredBottomRow() {
        settings(null, null, null)
        assertEquals(50, Settings.getValues().mVbSymbolsWidth); assertEquals(100, Settings.getValues().mVbCommaWidth)
        for (numberRow in listOf(true, false)) {
            latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, numberRow) }
            for (element in listOf(KeyboardElement.ALPHABET, KeyboardElement.SYMBOLS)) {
                val row = build(element).bottom
                // 123, comma, space, period, Enter
                assertEquals(listOf(0.125f, 0.15f, 0.45f, 0.15f, 0.125f), row.w(), "$element number row $numberRow")
                assertEquals(row.w().first(), row.w().last()); assertEquals(row.w()[1], row.w()[3])   // the row is symmetric
                assertEquals(KeyCode.SYMBOL_ALPHA, row[0].mCode); assertEquals(','.code, row[1].mCode); assertEquals('.'.code, row[3].mCode); assertEquals('\n'.code, row[4].mCode)
            }
            // second symbols page: no comma or period key; abc, space, four symbols, Enter
            assertEquals(listOf(0.125f, 0.35f, 0.1f, 0.1f, 0.1f, 0.1f, 0.125f), build(KeyboardElement.SYMBOLS_SHIFTED).bottom.w(), "more symbols")
        }
        for (mode in listOf(KeyboardMode.EMAIL, KeyboardMode.URL)) {
            val row = build(KeyboardElement.ALPHABET, mode = mode).bottom
            assertEquals(listOf(0.125f, 0.15f, 0.45f, 0.15f, 0.125f), row.w(), "$mode")   // the @ or / key beside 123 is as wide as the period key
        }
    }

    @Test fun everyCombinationFillsTheRowAndLeavesAUsableSpaceBar() {
        for (numberRow in listOf(true, false)) for (sy in listOf(0, 50, 100)) for (co in listOf(0, 50, 100)) for (en in listOf(0, 50, 100)) {
            settings(sy, co, en)
            latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, numberRow) }
            val name = "123 $sy comma $co enter $en number row $numberRow"
            for (element in listOf(KeyboardElement.ALPHABET, KeyboardElement.SYMBOLS)) {
                val row = build(element).bottom
                assertEquals(VbLayout.symbolsWidth(sy), row.of(KeyCode.SYMBOL_ALPHA)!!.mWidth, 1e-3f, name)
                assertEquals(VbLayout.commaWidth(co), row.of(','.code)!!.mWidth, 1e-3f, name)
                assertEquals(VbLayout.enterWidth(en), row.of('\n'.code)!!.mWidth, 1e-3f, name)
                assertEquals(0.15f, row.of('.'.code)!!.mWidth, 1e-3f, name)   // the period key keeps its width
                assertEquals(1f, row.w().sum(), 1e-3f, name)
                // the widest the four keys can be is 4 x 0.15: the space bar keeps 0.4
                assertTrue(row.of(' '.code)!!.mWidth >= 0.4f - 1e-3f, "space ${row.of(' '.code)!!.mWidth} $name")
                assertEquals(listOf(KeyCode.SYMBOL_ALPHA, ','.code, ' '.code, '.'.code, '\n'.code), row.map { it.mCode })
            }
            val more = build(KeyboardElement.SYMBOLS_SHIFTED).bottom
            assertEquals(VbLayout.symbolsWidth(sy), more.of(KeyCode.SYMBOL_ALPHA)!!.mWidth, 1e-3f, name)
            assertEquals(1f, more.w().sum(), 1e-3f, name)
            assertTrue(more.of(' '.code)!!.mWidth >= 0.3f - 1e-3f, name)
        }
    }

    @Test fun withLanguageAndEmojiKeysTheSpaceBarNeverGetsBelowItsMinimum() {
        val de = SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(Locale.GERMANY, "qwertz+", true)
        SubtypeSettings.addEnabledSubtype(latinIME.prefs(), subtype())
        SubtypeSettings.addEnabledSubtype(latinIME.prefs(), de)
        try {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, true); putBoolean(Settings.PREF_SHOW_LANGUAGE_SWITCH_KEY, true) }
        for (sy in listOf(0, 50, 100)) for (co in listOf(0, 50, 100)) for (en in listOf(0, 50, 100)) {
            settings(sy, co, en)
            val row = build(KeyboardElement.ALPHABET).bottom
            val name = "123 $sy comma $co enter $en: ${row.w()}"
            assertEquals(1f, row.w().sum(), 1e-3f, name)
            assertTrue(row.of(' '.code)!!.mWidth >= VbLayout.MIN_SPACE - 1e-3f, name)
            for (c in listOf(KeyCode.SYMBOL_ALPHA, ','.code, '\n'.code)) assertTrue(row.of(c)!!.mWidth >= VbLayout.ENTER_NARROW - 1e-3f, name)
            assertEquals(0.15f, row.of('.'.code)!!.mWidth, 1e-3f, name)
        }
        // everything at the wide end with both optional keys: the keys the settings control shrink together to leave the bar its minimum
        settings(100, 100, 100)
        val row = build(KeyboardElement.ALPHABET).bottom
        assertEquals(7, row.size, "123, comma, language, emoji, space, period, Enter: ${row.w()}")
        assertEquals(VbLayout.MIN_SPACE, row.of(' '.code)!!.mWidth, 1e-3f, "${row.w()}")
        val a = row.of(KeyCode.SYMBOL_ALPHA)!!.mWidth
        assertTrue(a < 0.15f && a >= 0.1f, "${row.w()}")
        assertEquals(a, row.of(','.code)!!.mWidth, 1e-3f); assertEquals(a, row.of('\n'.code)!!.mWidth, 1e-3f)
        // at the defaults nothing is touched: 123 0.125, comma 0.15, Enter 0.125, language and emoji 0.1 each, space 0.25 ... is exactly the limit or above
        settings(null, null, null)
        assertTrue(build(KeyboardElement.ALPHABET).bottom.of(' '.code)!!.mWidth >= VbLayout.MIN_SPACE - 1e-3f)
        assertEquals(0.15f, build(KeyboardElement.ALPHABET).bottom.of(','.code)!!.mWidth, 1e-3f)
        } finally {
            SubtypeSettings.removeEnabledSubtype(latinIME, de)
            SubtypeSettings.removeEnabledSubtype(latinIME, subtype())
        }
    }

    @Test fun pixelsFillTheKeyboardAtPortraitAndLandscapeWidths() {
        for (width in listOf(1080, 2400, 500)) for (sy in listOf(0, 50, 100)) for (co in listOf(0, 50, 100)) {
            settings(sy, co, 50)
            val b = build(KeyboardElement.ALPHABET, width)
            val y = b.keyboard.sortedKeys.maxOf { it.y }
            val keys = b.keyboard.sortedKeys.filter { !it.isSpacer && it.y == y }.sortedBy { it.x }
            val name = "width $width 123 $sy comma $co"
            val sym = keys.first(); val comma = keys[1]; val space = keys.first { it.code == ' '.code }; val period = keys[keys.size - 2]
            assertEquals(KeyCode.SYMBOL_ALPHA, sym.code); assertEquals(','.code, comma.code)
            assertEquals(0f, sym.hitBox.left.toFloat(), 3f, name)
            assertEquals(width * VbLayout.symbolsWidth(sy), sym.hitBox.width().toFloat(), 3f, name)
            assertEquals(width * VbLayout.commaWidth(co), comma.hitBox.width().toFloat(), 3f, name)
            assertEquals(sym.hitBox.right.toFloat(), comma.hitBox.left.toFloat(), 3f, name)
            assertEquals(comma.hitBox.right.toFloat(), space.hitBox.left.toFloat(), 3f, "space starts where comma ends, $name")
            assertEquals(period.hitBox.left.toFloat(), space.hitBox.right.toFloat(), 3f, name)
        }
    }

    @Test fun everyWidthIsItsOwnGeometrySignatureSoTheHitRegionsAreRebuilt() {
        fun sig(sy: Int, co: Int, en: Int = 50): String {
            settings(sy, co, en)
            return VbTouch.geometryFor(build(KeyboardElement.ALPHABET, 1080).keyboard)!!.profile.signature
        }
        assertTrue(sig(50, 100).isNotEmpty())
        val bySymbols = listOf(0, 50, 100).map { sig(it, 100) }
        val byComma = listOf(0, 50, 100).map { sig(50, it) }
        assertEquals(3, bySymbols.toSet().size, "123 width: $bySymbols")
        assertEquals(3, byComma.toSet().size, "comma width: $byComma")
        // the same settings are the same signature (and so the same stored profile); the three settings together are all distinguished
        assertEquals(sig(50, 100), sig(50, 100))
        assertEquals(27, (0..26).map { sig(listOf(0, 50, 100)[it / 9], listOf(0, 50, 100)[it / 3 % 3], listOf(0, 50, 100)[it % 3]) }.toSet().size)
    }
}
