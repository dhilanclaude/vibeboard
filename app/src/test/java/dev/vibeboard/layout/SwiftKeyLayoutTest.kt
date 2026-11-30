// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key.KeyParams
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
import helium314.keyboard.latin.utils.getEnabledPopupKeys
import helium314.keyboard.latin.utils.getPopupKeyHintOrder
import helium314.keyboard.latin.utils.getPopupKeyOrder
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
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Builds the SwiftKey-like pages through the normal layout parser, from the English subtype as shipped in method.xml. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class SwiftKeyLayoutTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    init {
        ShadowLog.setupLogging()
        ShadowLog.stream = System.out
    }

    // the subtype exactly as a fresh install gets it (extra value read from method.xml)
    private fun subtype(locale: String = "en_US"): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"$locale\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder()
            .setSubtypeLocale(locale)
            .setLanguageTag(locale.replace('_', '-'))
            .setSubtypeMode("keyboard")
            .setSubtypeExtraValue(extra)
            .build()
    }

    private var lastKeyboard: helium314.keyboard.keyboard.Keyboard? = null

    private fun rows(subtype: InputMethodSubtype, element: KeyboardElement, mode: KeyboardMode? = null): List<List<KeyParams>> {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) =
            KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo())
        if (mode != null) set("mode", mode)
        set("subtype", RichInputMethodSubtype.get(subtype))
        set("keyboardWidth", 500)
        set("keyboardHeight", 300)
        set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        lastKeyboard = builder.build()
        @Suppress("UNCHECKED_CAST")
        val all = KeyboardBuilder::class.java.getDeclaredField("keysInRows").apply { isAccessible = true }.get(builder) as List<List<KeyParams>>
        return all.map { row -> row.filter { !it.isSpacer } }
    }

    private fun List<KeyParams>.labels() = map { it.mLabel }
    private fun KeyParams.popups() = mPopupKeys?.mapNotNull { it.mLabel }.orEmpty()
    private fun setGreek(on: Boolean) = latinIME.prefs().edit { putBoolean(Settings.PREF_VB_GREEK_POPUPS, on) }

    private val numbers = "1 2 3 4 5 6 7 8 9 0".split(" ")
    private val symbolOf = mapOf(
        "q" to "%", "w" to "^", "e" to "~", "r" to "|", "t" to "[", "y" to "]", "u" to "<", "i" to ">", "o" to "{", "p" to "}",
        "a" to "@", "s" to "#", "d" to "&", "f" to "*", "g" to "-", "h" to "+", "j" to "=", "k" to "(", "l" to ")",
        "z" to "_", "x" to "$", "c" to "\"", "v" to "'", "b" to ":", "n" to ";", "m" to "/",
    )
    private val noCapital = setOf("ϵ", "ϕ", "ϑ", "ς")
    private val greek = mapOf(
        "a" to "α", "b" to "β", "c" to "χ", "d" to "δ", "e" to "ε ϵ", "f" to "φ ϕ", "g" to "γ", "h" to "η", "i" to "ι",
        "k" to "κ", "l" to "λ", "m" to "μ", "n" to "ν", "o" to "ο", "p" to "π", "q" to "θ ϑ", "r" to "ρ", "s" to "σ ς",
        "t" to "τ", "u" to "υ", "w" to "ω", "x" to "ξ", "y" to "ψ", "z" to "ζ",
    ).mapValues { it.value.split(" ") }

    /** these tests pin the arithmetic of the bottom row without the emoji key (a fresh install has it since defaults generation 2; the row with it is in SwiftKeyLayoutTest) */
    @kotlin.test.BeforeTest fun noEmojiKey() { latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, false) } }

    @Test fun defaultsForFreshInstall() {
        assertTrue(Defaults.PREF_SHOW_NUMBER_ROW)
        assertTrue(Defaults.PREF_SHOW_HINTS)
        assertTrue(Defaults.PREF_VB_GREEK_POPUPS)
        assertEquals("light", Defaults.PREF_THEME_COLORS)   // generation 2: follows the system, light by day
        assertEquals("swiftkey", Defaults.PREF_THEME_COLORS_NIGHT)
        assertFalse(Defaults.PREF_THEME_KEY_BORDERS)
        assertTrue(Settings.getValues().mShowsNumberRow)
        assertTrue(Settings.getValues().mShowsHints)
        assertTrue(Settings.getValues().mVbGreekPopups)
    }

    @Test fun lettersPage() {
        val r = rows(subtype(), KeyboardElement.ALPHABET)
        assertEquals(5, r.size)
        assertEquals(numbers, r[0].labels())
        assertEquals("qwertyuiop".map { it.toString() }, r[1].labels())
        assertEquals("asdfghjkl".map { it.toString() }, r[2].labels())
        assertEquals("zxcvbnm".map { it.toString() }, r[3].drop(1).dropLast(1).labels())
        assertEquals(KeyCode.SHIFT, r[3].first().mCode)
        assertEquals(KeyCode.DELETE, r[3].last().mCode)
        // bottom row: 123, comma, space, period, enter; no emoji or language key
        assertEquals("123", r[4][0].mLabel)
        assertEquals(",", r[4][1].mLabel)
        assertEquals(".", r[4][3].mLabel)
        assertEquals(5, r[4].size)
        assertEquals(KeyCode.SYMBOL_ALPHA, r[4][0].mCode)
        assertEquals(' '.code, r[4][2].mCode)
        assertEquals('\n'.code, r[4][4].mCode)
        assertTrue(r[4].none { it.mCode == KeyCode.EMOJI || it.mCode == KeyCode.LANGUAGE_SWITCH })
        // period: "?" (the default entry) and "!" only: the other marks are on keys of their own or on long presses of other keys (VbPeriodPopupTest)
        assertEquals(listOf("?", "!"), r[4][3].popups())
        // enter reaches emoji
        assertTrue(r[4][4].mPopupKeys!!.any { it.mCode == KeyCode.EMOJI })
    }

    @Test fun symbolIsFirstPopupAndHintOfEveryLetter() {
        setGreek(true)
        val r = rows(subtype(), KeyboardElement.ALPHABET)
        val letters = (r[1] + r[2] + r[3].drop(1).dropLast(1))
        assertEquals(symbolOf.size, letters.size)
        letters.forEach { key ->
            val symbol = symbolOf[key.mLabel]!!
            assertEquals(symbol, key.popups().first(), "first popup of ${key.mLabel}")
            assertEquals(symbol, key.mHintLabel, "hint of ${key.mLabel}")
            assertEquals(1, key.popups().count { it == symbol })
        }
        // number keys show no hint
        assertTrue(r[0].all { it.mHintLabel == null })
    }

    @Test fun diacriticsBetweenSymbolAndGreek() {
        setGreek(true)
        val e = rows(subtype(), KeyboardElement.ALPHABET)[1].first { it.mLabel == "e" }.popups()
        assertEquals("~", e.first())
        assertEquals(listOf("ε", "ϵ"), e.takeLast(2))
        val accents = e.drop(1).dropLast(2)
        assertTrue(accents.containsAll(listOf("é", "è", "ê", "ë", "ē")), "accents: $accents")
        // a key without Greek (v is not in the list) ends with its last accent or symbol
        assertTrue(rows(subtype(), KeyboardElement.ALPHABET)[3].first { it.mLabel == "v" }.popups().none { it[0].code in 0x370..0x3ff })
    }

    @Test fun greekPopupsAndSetting() {
        setGreek(true)
        val on = rows(subtype(), KeyboardElement.ALPHABET)
        on.drop(1).flatten().filter { it.mLabel in symbolOf }.forEach { key ->
            val expected = greek[key.mLabel].orEmpty()
            assertEquals(expected, key.popups().filter { it.isNotEmpty() && it[0].code in 0x370..0x3ff }, "greek of ${key.mLabel}")
            if (expected.isNotEmpty()) assertEquals(expected, key.popups().takeLast(expected.size))
        }
        setGreek(false)
        val off = rows(subtype(), KeyboardElement.ALPHABET)
        off.flatten().forEach { key -> assertTrue(key.popups().none { it.isNotEmpty() && it[0].code in 0x370..0x3ff }, "greek on ${key.mLabel}") }
        assertEquals(listOf("~"), off[1].first { it.mLabel == "e" }.popups().take(1))
        setGreek(true)
    }

    @Test fun shiftMakesGreekCapital() {
        setGreek(true)
        for (element in listOf(KeyboardElement.ALPHABET_MANUAL_SHIFTED, KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED, KeyboardElement.ALPHABET_SHIFT_LOCKED)) {
            val r = rows(subtype(), element)
            val keys = (r[1] + r[2] + r[3]).filter { it.mLabel?.lowercase() in symbolOf }
            assertEquals(symbolOf.size, keys.size)
            keys.forEach { key ->
                val lower = key.mLabel!!.lowercase()
                val shown = key.popups().filter { it.isNotEmpty() && it[0].code in 0x370..0x3ff }
                // capitals in the same order and number as the lowercase menu; variants without a capital stay (Ε ϵ, Φ ϕ, Θ ϑ, Σ ς)
                assertEquals(greek[lower].orEmpty().map { if (it in noCapital) it else it.uppercase(Locale.ROOT) }, shown, "greek of ${key.mLabel} in $element")
                assertEquals(symbolOf[lower], key.popups().first(), "symbol of ${key.mLabel} in $element")
            }
            assertEquals(listOf("Σ", "ς"), keys.first { it.mLabel == "S" }.popups().takeLast(2))
            assertEquals(listOf("Ε", "ϵ"), keys.first { it.mLabel == "E" }.popups().takeLast(2))
        }
    }

    @Test fun numberRowStaysDigitsInEveryShiftState() {
        latinIME.prefs().edit { putString(Settings.PREF_VB_NUMBER_KEYS, "super") } // the superscripts are one value of the number key setting, no longer the default
        val plain = rows(subtype(), KeyboardElement.ALPHABET)[0]
        for (element in listOf(KeyboardElement.ALPHABET_MANUAL_SHIFTED, KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED, KeyboardElement.ALPHABET_SHIFT_LOCKED)) {
            val shifted = rows(subtype(), element)[0]
            assertEquals(numbers, shifted.labels(), "number row in $element")
            assertEquals(numbers.map { it.single().code }, shifted.map { it.mCode })
            assertEquals(plain.map { it.popups() }, shifted.map { it.popups() })
        }
        assertEquals(listOf("¹", "½", "⅓", "¼", "⅛"), plain[0].popups())
        assertEquals(listOf("⁰", "ⁿ", "∅"), plain[9].popups())
        // other languages keep HeliBoard's shifted number row (layouts are per subtype, so only the label of the row is checked)
        val de = SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(Locale.GERMANY, "qwertz+", true)
        assertNotEquals(numbers, rows(de, KeyboardElement.ALPHABET_MANUAL_SHIFTED)[0].labels())
    }

    @Test fun emojiAndLanguageKeysFollowTheirSettings() {
        assertTrue(Defaults.PREF_SHOW_EMOJI_KEY)   // generation 2: a friend can type an emoji out of the box
        assertFalse(Defaults.PREF_SHOW_LANGUAGE_SWITCH_KEY)
        fun codes() = rows(subtype(), KeyboardElement.ALPHABET)[4].map { it.mCode }
        latinIME.prefs().edit { remove(Settings.PREF_SHOW_EMOJI_KEY) }
        assertEquals(listOf(KeyCode.SYMBOL_ALPHA, ','.code, KeyCode.EMOJI, ' '.code, '.'.code, '\n'.code), codes())
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, false) }
        assertEquals(5, codes().size)
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, true) }
        assertEquals(listOf(KeyCode.SYMBOL_ALPHA, ','.code, KeyCode.EMOJI, ' '.code, '.'.code, '\n'.code), codes())
        // the language key additionally needs more than one enabled subtype (static state: undo afterwards)
        val de = SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(Locale.GERMANY, "qwertz+", true)
        SubtypeSettings.addEnabledSubtype(latinIME.prefs(), subtype())
        SubtypeSettings.addEnabledSubtype(latinIME.prefs(), de)
        try {
            latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, false); putBoolean(Settings.PREF_SHOW_LANGUAGE_SWITCH_KEY, true) }
            assertTrue(KeyCode.LANGUAGE_SWITCH in codes(), "language key in ${codes()}")
            assertFalse(KeyCode.EMOJI in codes())
        } finally {
            SubtypeSettings.removeEnabledSubtype(latinIME, de)
            SubtypeSettings.removeEnabledSubtype(latinIME, subtype())
        }
    }

    private fun widths(row: List<KeyParams>) = row.map { it.mWidth }

    @Test fun bottomRowWidths() {
        latinIME.prefs().edit { putInt(Settings.PREF_VB_ENTER_WIDTH, 0); putInt(Settings.PREF_VB_SYMBOLS_WIDTH, 100); putInt(Settings.PREF_VB_COMMA_WIDTH, 0) } // Enter narrow, 123 wide, comma narrow: the bottom row from before these settings (the defaults are in SideKeyWidthLayoutTest)
        // 123 1.5, comma 1, space 5 (the rest), period 1.5, Enter 1 -- in units of a key (0.1 of the width)
        val letters = rows(subtype(), KeyboardElement.ALPHABET)[4]
        assertEquals(listOf(0.15f, 0.1f, 0.5f, 0.15f, 0.1f), widths(letters).map { Math.round(it * 1000) / 1000f })
        assertEquals('.'.code, letters[3].mCode)
        assertEquals('\n'.code, letters[4].mCode)
        val symbols = rows(subtype(), KeyboardElement.SYMBOLS)[3]
        assertEquals(listOf(0.15f, 0.1f, 0.5f, 0.15f, 0.1f), widths(symbols).map { Math.round(it * 1000) / 1000f })
        // second symbols page: Enter is as wide as on the other pages, space takes the half key
        val more = rows(subtype(), KeyboardElement.SYMBOLS_SHIFTED)[3]
        assertEquals(listOf(0.15f, 0.35f, 0.1f, 0.1f, 0.1f, 0.1f, 0.1f), widths(more).map { Math.round(it * 1000) / 1000f })
        assertEquals(widths(letters).last(), widths(more).last(), 1e-4f)
        // Enter ends at the right edge on every page, so its position is the same too
        for (r in listOf(letters, symbols, more)) assertEquals(1f, widths(r).sum(), 1e-3f)
    }

    @Test fun bottomRowVariantsKeepThePeriodAtLeastAsWideAsEnter() {
        latinIME.prefs().edit { putInt(Settings.PREF_VB_ENTER_WIDTH, 0); putInt(Settings.PREF_VB_SYMBOLS_WIDTH, 100); putInt(Settings.PREF_VB_COMMA_WIDTH, 0) }
        val email = rows(subtype(), KeyboardElement.ALPHABET, KeyboardMode.EMAIL)[4]
        val uri = rows(subtype(), KeyboardElement.ALPHABET, KeyboardMode.URL)[4]
        for ((name, row) in listOf("email" to email, "uri" to uri)) {
            val period = row.single { it.mCode == '.'.code }
            val enter = row.single { it.mCode == '\n'.code }
            assertEquals(0.15f, period.mWidth, 1e-3f, name)
            assertEquals(0.1f, enter.mWidth, 1e-3f, name)
            assertEquals(1f, widths(row).sum(), 1e-3f, name)
        }
        assertEquals(listOf('@'.code), email.filter { it.mCode == '@'.code }.map { it.mCode }) // comma slot becomes @
        assertTrue(uri.any { it.mCode == '/'.code })
        // emoji key on: one more key of the default width, space gives it up, period and Enter keep their widths
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_EMOJI_KEY, true) }
        val emoji = rows(subtype(), KeyboardElement.ALPHABET)[4]
        assertEquals(KeyCode.EMOJI, emoji[2].mCode)
        assertEquals(0.15f, emoji.single { it.mCode == '.'.code }.mWidth, 1e-3f)
        assertEquals(0.1f, emoji.single { it.mCode == '\n'.code }.mWidth, 1e-3f)
        assertEquals(0.4f, emoji.single { it.mCode == ' '.code }.mWidth, 1e-3f)
        assertEquals(1f, widths(emoji).sum(), 1e-3f)
    }

    private fun popupOf(code: Int): Pair<helium314.keyboard.keyboard.Keyboard, helium314.keyboard.keyboard.PopupKeysKeyboard> {
        rows(subtype(), KeyboardElement.ALPHABET)
        val kb = lastKeyboard!!
        val key = kb.sortedKeys.first { it.code == code }
        return kb to helium314.keyboard.keyboard.PopupKeysKeyboard.Builder(latinIME, key, kb, false, 0, 0, android.graphics.Paint()).build()
    }

    @Test fun periodPopupEntriesAreLetterKeySizedAndQuestionMarkIsTheDefaultEntry() {
        val (kb, popup) = popupOf('.'.code)
        val period = kb.sortedKeys.first { it.code == '.'.code }
        val letter = kb.sortedKeys.first { it.code == 'e'.code }
        assertTrue(period.width > letter.width) // 1.5 keys
        assertTrue(popup.sortedKeys.all { it.width <= letter.width }, "popup entry width ${popup.sortedKeys.map { it.width }} vs letter ${letter.width}")
        // "?" is the default entry: it is the one under the finger when the menu opens (a long press that does not slide types it), "!" is its neighbor
        val under = popup.sortedKeys.single { it.x <= popup.defaultCoordX && popup.defaultCoordX < it.x + it.width }
        assertEquals("?", under.label, "default entry: ${popup.sortedKeys.map { it.label to it.x }} default x ${popup.defaultCoordX}")
        assertEquals(setOf("!", "?"), popup.sortedKeys.map { it.label }.toSet())
        assertEquals(2, popup.sortedKeys.size)
        // the same for popups of normal-width keys and the space bar: entries never wider than a letter key
        for (code in listOf('e'.code, ' '.code, '1'.code)) {
            rows(subtype(), KeyboardElement.ALPHABET)
            if (lastKeyboard!!.sortedKeys.first { it.code == code }.popupKeys == null) continue // e.g. the space bar here has none
            val (kb2, p2) = popupOf(code)
            if (p2.sortedKeys.isNotEmpty()) assertTrue(p2.sortedKeys.all { it.width <= kb2.sortedKeys.first { k -> k.code == 'e'.code }.width }, "code $code")
        }
    }

    @Test fun firstSymbolsPage() {
        val r = rows(subtype(), KeyboardElement.SYMBOLS)
        assertEquals(4, r.size)
        assertEquals(numbers, r[0].labels())
        assertEquals("@ # $ & _ - ( ) = %".split(" "), r[1].labels())
        // second symbols page key: functional shift key (code SHIFT), not a character
        assertEquals("{&=", r[2].first().mLabel)
        assertEquals(KeyCode.SHIFT, r[2].first().mCode)
        assertEquals("\" * ' : / \\ ! ?".split(" "), r[2].drop(1).dropLast(1).labels()) // backslash beside the slash; the plus sign moved to the second page
        assertEquals(KeyCode.DELETE, r[2].last().mCode)
        assertEquals("abc", r[3].first().mLabel)
        assertEquals(KeyCode.SYMBOL_ALPHA, r[3].first().mCode)
        assertEquals(",", r[3][1].mLabel)
        assertEquals(' '.code, r[3][2].mCode)
        assertEquals(".", r[3][3].mLabel)
        assertEquals('\n'.code, r[3][4].mCode)
        assertEquals(5, r[3].size)
    }

    @Test fun secondSymbolsPage() {
        val r = rows(subtype(), KeyboardElement.SYMBOLS_SHIFTED)
        assertEquals(4, r.size) // no number row on this page
        assertEquals("£ € ¥ ¢ © ® ™ ~ ¿".split(" "), r[0].labels())
        assertEquals(KeyCode.TAB, r[1].first().mCode) // real tab key
        assertEquals("[ ] { } < > ^ ¡".split(" "), r[1].drop(1).labels())
        assertEquals("123", r[2].first().mLabel)
        assertEquals(KeyCode.SHIFT, r[2].first().mCode) // back to the first symbols page
        assertEquals("` ; ÷ + | ¦ ¬".split(" "), r[2].drop(1).dropLast(1).labels())
        assertEquals(KeyCode.DELETE, r[2].last().mCode)
        assertEquals("abc", r[3].first().mLabel)
        assertEquals(KeyCode.SYMBOL_ALPHA, r[3].first().mCode)
        assertEquals(' '.code, r[3][1].mCode)
        assertEquals("× § ¶ °".split(" "), r[3].subList(2, 6).labels())
        assertEquals('\n'.code, r[3].last().mCode)
        assertEquals(7, r[3].size)
    }

    @Test fun otherLanguagesKeepTheirLayoutsAndPopupOrder() {
        // Greek and the new popup order come from the English subtypes' extra values only
        val prefs = latinIME.prefs()
        val en = subtype()
        assertEquals(listOf("layout", "language_priority", "language", "number", "greek"), getPopupKeyOrder(en, prefs))
        assertEquals(listOf("layout", "number"), getPopupKeyHintOrder(en, prefs))
        for (locale in listOf("en_GB", "en_AU", "en_CA", "en_IN"))
            assertEquals(getPopupKeyOrder(en, prefs), getPopupKeyOrder(subtype(locale), prefs), locale)
        val de = SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(Locale.GERMANY, "qwertz+", true)
        assertEquals(getEnabledPopupKeys(Defaults.PREF_POPUP_KEYS_ORDER), getPopupKeyOrder(de, prefs))
        assertEquals(getEnabledPopupKeys(Defaults.PREF_POPUP_KEYS_HINT_ORDER), getPopupKeyHintOrder(de, prefs))
        assertFalse("greek" in getPopupKeyOrder(de, prefs))

        // layouts of other languages and layouts are untouched (key labels; the popups of these keyboards are built with
        // the settings of the active English subtype in this test, see SettingsValues)
        val r = rows(de, KeyboardElement.ALPHABET)
        assertEquals("qwertzuiopü".map { it.toString() }, r[1].labels())
        assertEquals("asdfghjklöä".map { it.toString() }, r[2].labels())
        assertEquals("?123", r[4][0].mLabel)
        val qwerty = rows(SubtypeUtilsAdditional.createEmojiCapableAdditionalSubtype(Locale.ENGLISH, "qwerty", true), KeyboardElement.ALPHABET)
        assertEquals("qwertyuiop".map { it.toString() }, qwerty[1].labels())
        assertEquals("?123", qwerty[4][0].mLabel)
    }
}
