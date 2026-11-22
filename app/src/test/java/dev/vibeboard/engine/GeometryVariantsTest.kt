// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import dev.vibeboard.collect.VbTouch
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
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
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which keyboards of one typing session have the same key table (and so share a profile)? */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class GeometryVariantsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private fun subtype(locale: String = "en_US"): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"$locale\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale(locale).setLanguageTag(locale.replace('_', '-'))
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    private fun keyboard(element: KeyboardElement, mode: KeyboardMode, ime: Int, multiLine: Boolean = false, width: Int = 1080, height: Int = 737): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo().also { it.imeOptions = ime; it.inputType = android.text.InputType.TYPE_CLASS_TEXT or (if (multiLine) android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0) }); set("mode", mode); set("subtype", RichInputMethodSubtype.get(subtype()))
        set("keyboardWidth", width); set("keyboardHeight", height); set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        return builder.build()
    }

    private val actions = listOf(EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_SEND,
        EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_UNSPECIFIED)
    private val alphabets = KeyboardElement.values().filter { it.isAlphabet }

    private fun geometry(element: KeyboardElement, mode: KeyboardMode, ime: Int, multiLine: Boolean) = VbTouch.geometryFor(keyboard(element, mode, ime, multiLine))!!

    /** All the keyboards of one text field have the same key table, so one profile: the shifted pages, every action key and the multi-line Shift+Enter key. */
    @Test fun oneTextFieldIsOneProfile() {
        VbTouch.onKeyboardSet(View(latinIME))
        val base = geometry(KeyboardElement.ALPHABET, KeyboardMode.TEXT, EditorInfo.IME_ACTION_NONE, false)
        for (element in alphabets) for (mode in listOf(KeyboardMode.TEXT, KeyboardMode.IM)) for (multi in listOf(false, true)) for (action in actions) {
            val g = geometry(element, mode, action, multi)
            assertEquals(base.profile.signature, g.profile.signature, "$element $mode multiLine=$multi action=$action: " +
                (base.keyTable().map { it.code } .toSet() - g.keyTable().map { it.code }.toSet()).let { "missing key codes $it" })
            assertEquals(base.profile, g.profile)
        }
    }

    /** URL and email fields put another key where the comma is: that is a different keyboard, the other keys stay where they are. */
    @Test fun urlAndEmailFieldsDifferOnlyByTheKeyAtTheCommaPlace() {
        VbTouch.onKeyboardSet(View(latinIME))
        val base = geometry(KeyboardElement.ALPHABET, KeyboardMode.TEXT, EditorInfo.IME_ACTION_NONE, false).keyTable().associateBy { it.code }
        for (mode in listOf(KeyboardMode.URL, KeyboardMode.EMAIL)) {
            val t = geometry(KeyboardElement.ALPHABET, mode, EditorInfo.IME_ACTION_NONE, false).keyTable().associateBy { it.code }
            assertEquals(setOf(','.code), base.keys - t.keys, "$mode")
            for ((code, k) in t) assertEquals(base[code]?.let { listOf(it.cx, it.cy, it.width, it.height) }, listOf(k.cx, k.cy, k.width, k.height), "$mode key $code")
        }
    }
}
