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
import helium314.keyboard.keyboard.KeyboardMode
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The bottom row of the Vibeboard layout at each position of the Enter key width setting: the arithmetic, and that the row always fills the width. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class EnterWidthLayoutTest {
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

    @kotlin.test.AfterTest fun restore() = latinIME.prefs().edit { remove(Settings.PREF_VB_ENTER_WIDTH); remove(Settings.PREF_VB_SYMBOLS_WIDTH); remove(Settings.PREF_VB_COMMA_WIDTH); remove(Settings.PREF_SHOW_NUMBER_ROW); remove(Settings.PREF_SHOW_EMOJI_KEY) }

    // the 123 and comma keys are pinned to their widths from before their settings existed (0.15 and 0.1): this class is about the Enter key
    private fun setting(v: Int?) = latinIME.prefs().edit {
        if (v == null) remove(Settings.PREF_VB_ENTER_WIDTH) else { putInt(Settings.PREF_VB_ENTER_WIDTH, v); putInt(Settings.PREF_VB_SYMBOLS_WIDTH, 100); putInt(Settings.PREF_VB_COMMA_WIDTH, 0) }
    }
    private fun numberRow(on: Boolean) = latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, on) }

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

    @Test fun theEndsOfTheSettingAreTheWidthsBeforeAndAfterTheNarrowing() {
        assertEquals(0.10f, VbLayout.enterWidth(0), 1e-6f)    // the width since commit a31b59f9
        assertEquals(0.15f, VbLayout.enterWidth(100), 1e-6f)  // the width before it
        assertEquals(0.125f, VbLayout.enterWidth(50), 1e-6f)  // halfway
        assertEquals(50, Defaults.PREF_VB_ENTER_WIDTH)
        assertEquals(0.10f, VbLayout.enterWidth(-20), 1e-6f); assertEquals(0.15f, VbLayout.enterWidth(500), 1e-6f)
    }

    @Test fun aFreshInstallHasTheHalfwayWidth() {
        setting(null)
        assertEquals(50, Settings.getValues().mVbEnterWidth)
        assertEquals(0.125f, build(KeyboardElement.ALPHABET).bottom.last().mWidth, 1e-4f)
    }

    @Test fun lettersPageRowAtEachSetting() {
        for (numberRow in listOf(true, false)) for (s in listOf(0, 25, 50, 75, 100)) {
            setting(s); numberRow(numberRow)
            val enter = VbLayout.enterWidth(s)
            val row = build(KeyboardElement.ALPHABET).bottom
            // 123, comma, space, period, Enter: only the space bar changes besides Enter; the period key keeps 0.15 and moves left
            assertEquals(listOf(0.15f, 0.1f, 0.5f - (enter - 0.1f), 0.15f, enter).map { Math.round(it * 10000) / 10000f }, row.w(), "setting $s number row $numberRow")
            assertEquals('.'.code, row[3].mCode); assertEquals('\n'.code, row[4].mCode)
            assertEquals(1f, row.w().sum(), 1e-3f)
        }
    }

    @Test fun symbolsPagesShareTheRow() {
        for (s in listOf(0, 50, 100)) {
            setting(s); numberRow(true)
            val enter = VbLayout.enterWidth(s)
            val first = build(KeyboardElement.SYMBOLS).bottom
            assertEquals(listOf(0.15f, 0.1f, 0.5f - (enter - 0.1f), 0.15f, enter).map { Math.round(it * 10000) / 10000f }, first.w(), "symbols $s")
            val more = build(KeyboardElement.SYMBOLS_SHIFTED).bottom
            // abc, space, four symbols, Enter: the space bar gives up the difference here too
            assertEquals(listOf(0.15f, 0.35f - (enter - 0.1f), 0.1f, 0.1f, 0.1f, 0.1f, enter).map { Math.round(it * 10000) / 10000f }, more.w(), "more symbols $s")
            assertEquals(1f, more.w().sum(), 1e-3f)
        }
    }

    @Test fun variantsAndExtraKeysStillFillTheRow() {
        for (s in listOf(0, 50, 100)) {
            setting(s)
            val enter = VbLayout.enterWidth(s)
            for (mode in listOf(KeyboardMode.EMAIL, KeyboardMode.URL)) {
                val row = build(KeyboardElement.ALPHABET, mode = mode).bottom
                assertEquals(0.15f, row.single { it.mCode == '.'.code }.mWidth, 1e-3f)
                assertEquals(enter, row.single { it.mCode == '\n'.code }.mWidth, 1e-3f)
                assertEquals(1f, row.w().sum(), 1e-3f, "$mode $s")
            }
            latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, true) }
            val emoji = build(KeyboardElement.ALPHABET).bottom
            assertEquals(0.4f - (enter - 0.1f), emoji.single { it.mCode == ' '.code }.mWidth, 1e-3f)
            assertEquals(0.15f, emoji.single { it.mCode == '.'.code }.mWidth, 1e-3f)
            assertEquals(1f, emoji.w().sum(), 1e-3f)
            latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, false) }
        }
    }

    @Test fun pixelsFillTheKeyboardAtPortraitAndLandscapeWidths() {
        for (width in listOf(1080, 2400, 500)) for (s in listOf(0, 50, 100)) {
            setting(s)
            val b = build(KeyboardElement.ALPHABET, width)
            val keys = b.keyboard.sortedKeys.filter { !it.isSpacer && it.y == b.keyboard.sortedKeys.maxOf { k -> k.y } }.sortedBy { it.x }
            val enter = keys.last(); val period = keys[keys.size - 2]
            assertEquals('\n'.code, enter.code)
            val barKey = keys.first { it.code == ' '.code }
            assertEquals(b.keyboard.mOccupiedWidth.toFloat(), enter.hitBox.right.toFloat(), 3f, "right edge at width $width setting $s")
            assertEquals(enter.hitBox.left.toFloat(), period.hitBox.right.toFloat(), 3f, "period touches Enter at $width setting $s")
            assertEquals(period.hitBox.left.toFloat(), barKey.hitBox.right.toFloat(), 3f, "space ends where period begins at $width setting $s")
            assertEquals(width * VbLayout.enterWidth(s), enter.hitBox.width().toFloat(), 3f)
        }
    }

    @Test fun backslashIsOnTheFirstSymbolsPageAndInTheSlashKeysLongPress() {
        setting(null)
        val first = build(KeyboardElement.SYMBOLS).keyboard.sortedKeys.map { it.label }
        assertTrue("\\" in first, "backslash on the first symbols page: $first")
        assertTrue("+" !in first)
        val more = build(KeyboardElement.SYMBOLS_SHIFTED).keyboard.sortedKeys.map { it.label }
        assertTrue("+" in more && "\\" !in more)
        val m = build(KeyboardElement.ALPHABET).keyboard.sortedKeys.single { it.label == "m" }
        assertEquals(listOf("/", "\\"), m.popupKeys!!.take(2).map { it.mLabel }, "long press on m: slash first, then backslash")
    }
}
