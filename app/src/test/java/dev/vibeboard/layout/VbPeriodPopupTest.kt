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
import helium314.keyboard.keyboard.internal.keyboard_parser.LocaleKeyboardInfos
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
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
import kotlin.test.assertTrue

/**
 * The long-press menu of the period key: in English and in an ordinary text field it holds "?" (the first entry, the one a long press without
 * sliding types) and "!" only; address and e-mail fields keep the menu of top level domains; the other languages keep the long list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class VbPeriodPopupTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @BeforeTest fun resetPrefs() {
        latinIME.prefs().edit { clear() }
        LocaleKeyboardInfos.clearCache()
    }

    private fun subtype(locale: String, stock: Boolean): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"$locale\"").substringBefore("/>")
        var extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        // stock: one of HeliBoard's own layouts (its popups come from the language's texts), not the SwiftKey-like layout the English subtypes ship with
        if (stock) extra = extra.replace(Regex("KeyboardLayoutSet=[^,]*"), "KeyboardLayoutSet=MAIN:qwerty")
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale(locale).setLanguageTag(locale.replace('_', '-'))
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    private fun period(locale: String = "en_US", element: KeyboardElement = KeyboardElement.ALPHABET, mode: KeyboardMode = KeyboardMode.TEXT, stock: Boolean = false): Key {
        LocaleKeyboardInfos.clearCache()
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any?) =
            KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo())
        set("mode", mode)
        set("subtype", RichInputMethodSubtype.get(subtype(locale, stock)))
        set("keyboardWidth", 1000)
        set("keyboardHeight", 600)
        set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        val kb: Keyboard = builder.build()
        return kb.sortedKeys.first { it.code == '.'.code }
    }

    private fun Key.labels(): List<String> = popupKeys?.map { it.mLabel ?: "" }.orEmpty()
    private fun pref(block: android.content.SharedPreferences.Editor.() -> Unit) = latinIME.prefs().edit { block() }

    @Test fun sameMenusSwitchGivesAddressFieldsTheOrdinaryMenusWithTheUsersEdits() {
        // as before: the top level domains in a URL field
        assertTrue(".com" in period(mode = KeyboardMode.URL, stock = true).labels())
        val d = listOf("?", "!")
        pref { putString(PopupEdits.PREF, PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", ".", PopupEdits.diff(d, listOf(PopupEdits.literal("€")) + d)))) }
        try {
            val text = period(mode = KeyboardMode.TEXT, stock = true).labels()
            assertEquals("€", text.first(), "the edit applies in a text field: $text")
            // the Long-press menus switch on (the stored key is the opposite and keeps its name)
            pref { putBoolean(Settings.PREF_VB_URL_FIELD_KEYS, dev.vibeboard.typing.UrlKeys.sameMenus(true)) }
            assertEquals(text, period(mode = KeyboardMode.URL, stock = true).labels(), "a URL field has the same menu, the edit included")
            assertEquals(".com", period(mode = KeyboardMode.EMAIL, stock = true).labels().first(), "e-mail fields are not part of the switch")
        } finally { PopupEdits.publish(null) }
    }

    @Test fun englishTextFieldHasQuestionMarkThenExclamationMark() {
        for (locale in listOf("en_US", "en_GB", "en_AU", "en_CA", "en_IN")) {
            assertEquals(listOf("?", "!"), period(locale).labels(), locale) // the SwiftKey-like layout the English subtypes ship with
            assertEquals(listOf("?", "!"), period(locale, stock = true).labels(), "$locale on a stock layout") // HeliBoard's own layouts, from the language's texts
        }
        // the first entry is the default one (a long press without sliding types it)
        assertEquals("?", period().popupKeys!![0].mLabel)
        assertEquals('?'.code, period().popupKeys!![0].mCode)
    }

    @Test fun stillTheSameWhenTheInheritedSettingsAreChanged() {
        for (stock in listOf(false, true)) {
            pref { putBoolean(Settings.PREF_REMOVE_REDUNDANT_POPUPS, true) }
            assertEquals(listOf("?", "!"), period(stock = stock).labels(), "redundant popups removed, stock=$stock")
            pref { putBoolean(Settings.PREF_REMOVE_REDUNDANT_POPUPS, false) }
            assertEquals(listOf("?", "!"), period(stock = stock).labels(), "redundant popups kept, stock=$stock")
            pref { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true); putBoolean(Settings.PREF_SHOW_NUMBER_ROW_HINTS, true); putBoolean(Settings.PREF_SHOW_HINTS, true) }
            assertEquals(listOf("?", "!"), period(stock = stock).labels(), "number row and hints, stock=$stock")
            pref { putString(Settings.PREF_POPUP_KEYS_ORDER, "symbols:true|language:true|layout:true|number:true") }
            assertEquals(listOf("?", "!"), period(stock = stock).labels(), "popup key order, stock=$stock")
            latinIME.prefs().edit { clear() }
        }
    }

    @Test fun moreKeysSettingAddsTheLongListBehindTheTwoOnStockLayoutsOnly() {
        for (more in listOf("more", "all")) {
            pref { putString(Settings.PREF_MORE_POPUP_KEYS, more) }
            assertEquals(listOf("?", "!"), period().labels(), "$more: the shipped layout lists its two entries itself")
            val l = period(stock = true).labels()
            assertEquals(listOf("?", "!"), l.take(2), more)
            assertTrue("," in l && "#" in l && "&" in l, "$more: $l") // the user asked for more popup keys, so the other marks are there behind the two
            assertEquals(l.size, l.toSet().size, "$more has no duplicates")
        }
    }

    @Test fun addressAndEmailFieldsKeepTheirSpecialMenu() {
        for (stock in listOf(false, true)) {
            val url = period(mode = KeyboardMode.URL, stock = stock).labels()
            assertEquals(".com", url.first(), "url, stock=$stock: $url")
            assertTrue("?" !in url, "url: $url")
            val email = period(mode = KeyboardMode.EMAIL, stock = stock).labels()
            assertEquals(".com", email.first(), "email, stock=$stock: $email")
        }
        // the "Special keys in URL fields" switch off: the ordinary menu in URL fields, e-mail fields unchanged
        pref { putBoolean(Settings.PREF_VB_URL_FIELD_KEYS, false) }
        for (stock in listOf(false, true)) {
            assertEquals(listOf("?", "!"), period(mode = KeyboardMode.URL, stock = stock).labels(), "stock=$stock")
            assertEquals(".com", period(mode = KeyboardMode.EMAIL, stock = stock).labels().first(), "stock=$stock")
        }
    }

    @Test fun symbolsPageAndOtherLanguagesAreUnchanged() {
        assertEquals(listOf("…"), period(element = KeyboardElement.SYMBOLS).labels())
        val de = period("de", stock = true).labels()
        assertTrue("," in de && "?" in de && "!" in de && "#" in de && de.size > 8, "de: $de")
        val es = period("es", stock = true).labels()
        assertTrue("¡" in es && "¿" in es, "es: $es")
    }
}
