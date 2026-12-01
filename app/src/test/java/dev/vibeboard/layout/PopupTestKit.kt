// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Settings
import java.io.File

/** Real keyboards for the long-press menu tests (uses only what HeliBoard had before the menus became editable, so that the golden file can be made from main). */
object PopupTestKit {
    /** the main layouts that an English keyboard can use (every bundled layout with Latin letters for English) */
    val ENGLISH_LAYOUTS = listOf("swiftkey", "qwerty", "qwertz", "azerty", "dvorak", "colemak", "colemak_dh", "workman", "halmak", "pcqwerty", "bepo")

    fun subtype(main: String): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"en_US\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1].replace(Regex("MAIN:[a-z_]+"), "MAIN:$main")
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale("en_US").setLanguageTag("en-US").setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    /** a keyboard made directly (no cache), so that every call sees the settings and edits of the moment */
    fun build(ctx: Context, main: String, element: KeyboardElement, mode: KeyboardMode = KeyboardMode.TEXT): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo()); set("subtype", RichInputMethodSubtype.get(subtype(main))); set("keyboardWidth", 500); set("keyboardHeight", 300)
        set("settingsValues", Settings.getValues()); set("mode", mode)
        val builder = KeyboardBuilder(ctx, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        return builder.build()
    }

    fun hintIcon(key: Key): String? = Key::class.java.getDeclaredField("mHintIconName").apply { isAccessible = true }.get(key) as String?

    fun flags(key: Key): Int = Key::class.java.getDeclaredField("mPopupKeysColumnAndFlags").apply { isAccessible = true }.getInt(key)

    /** one line per key: layout, element, variant, label, code, hint, flags, and every popup entry as label/output/code/icon */
    fun dump(kb: Keyboard, layout: String, element: KeyboardElement, variant: String): List<String> = kb.sortedKeys.map { k ->
        "$layout|$element|$variant|${k.label}|${k.code}|${k.hintLabel}|${hintIcon(k)}|${Integer.toHexString(flags(k))}|" +
            (k.popupKeys?.joinToString(";") { "${it.mLabel}/${it.mOutputText}/${it.mCode}/${it.mIconName}" } ?: "-")
    }
}
