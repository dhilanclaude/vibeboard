// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import dev.vibeboard.collect.GeometrySignature
import dev.vibeboard.collect.KeyCell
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

    private fun keyboard(element: KeyboardElement, mode: KeyboardMode, ime: Int, width: Int = 1080, height: Int = 737): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo().also { it.imeOptions = ime }); set("mode", mode); set("subtype", RichInputMethodSubtype.get(subtype()))
        set("keyboardWidth", width); set("keyboardHeight", height); set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(element, layoutParams))
        return builder.build()
    }

    @Test fun whichKeyboardsShareAKeyTable() {
        VbTouch.onKeyboardSet(View(latinIME))
        val base = VbTouch.geometryFor(keyboard(KeyboardElement.ALPHABET, KeyboardMode.TEXT, EditorInfo.IME_ACTION_NONE))!!
        val baseTable = base.keyTable().associateBy { it.code }
        println("GEOM base ${base.profile.signature} keys=${baseTable.size}")
        val seen = HashMap<String, String>()
        val alphabets = KeyboardElement.values().filter { it.isAlphabet }
        val actions = listOf("none" to EditorInfo.IME_ACTION_NONE, "go" to EditorInfo.IME_ACTION_GO, "search" to EditorInfo.IME_ACTION_SEARCH,
            "send" to EditorInfo.IME_ACTION_SEND, "next" to EditorInfo.IME_ACTION_NEXT, "done" to EditorInfo.IME_ACTION_DONE, "unspecified" to EditorInfo.IME_ACTION_UNSPECIFIED)
        for (element in alphabets) for (mode in listOf(KeyboardMode.TEXT, KeyboardMode.URL, KeyboardMode.EMAIL, KeyboardMode.IM)) for ((name, action) in actions) {
            val g = VbTouch.geometryFor(keyboard(element, mode, action)) ?: run { println("GEOM $element $mode $name: no geometry"); continue }
            val sig = g.profile.signature
            val label = "$element/$mode/$name"
            if (sig == base.profile.signature) { continue }
            val diff = g.keyTable().filter { k -> baseTable[k.code]?.let { b -> b.cx != k.cx || b.cy != k.cy || b.width != k.width || b.height != k.height } ?: true }
                .joinToString(" ") { k -> "${k.code}:${baseTable[k.code]?.let { b -> "(${b.cx},${b.cy},${b.width}x${b.height})" } ?: "-"}->(${k.cx},${k.cy},${k.width}x${k.height})" }
            val missing = baseTable.keys.filter { c -> g.keyTable().none { it.code == c } }
            println("GEOM $label differs ($sig): $diff missing=$missing")
            seen[sig] = label
        }
        println("GEOM distinct other signatures: ${seen.size}")
    }
}
