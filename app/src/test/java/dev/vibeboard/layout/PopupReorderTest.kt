// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardMode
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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The arrangement of a changed long-press menu: entries that were only moved leave the others where they were, and any entry can be the one under the finger ("Default entry"). */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PopupReorderTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @AfterTest fun clean() = PopupEdits.publish(null)

    private var stock = false // HeliBoard's own qwerty, whose period key has the long list of marks with "more popup keys"; the layout English ships with lists "?" and "!" itself

    private fun kb(mode: KeyboardMode = KeyboardMode.TEXT): Keyboard {
        if (!stock) return PopupTestKit.build(latinIME, "qwerty", KeyboardElement.ALPHABET, mode)
        val shipped = PopupTestKit.subtype("qwerty")
        val extra = shipped.extraValue.replace(Regex("KeyboardLayoutSet=[^,]*"), "KeyboardLayoutSet=MAIN:qwerty")
        val subtype = android.view.inputmethod.InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale("en_US").setLanguageTag("en-US").setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
        val params = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(params, value)
        set("editorInfo", android.view.inputmethod.EditorInfo()); set("subtype", RichInputMethodSubtype.get(subtype)); set("keyboardWidth", 500); set("keyboardHeight", 300)
        set("settingsValues", Settings.getValues()); set("mode", mode)
        return KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE)).apply { load(KeyboardId(KeyboardElement.ALPHABET, params)) }.build()
    }
    private fun Keyboard.key(label: String): Key = sortedKeys.first { it.label == label }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()
    private fun edit(key: String, defaults: List<String>, wanted: List<String>, default: String? = null) =
        PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", key, PopupEdits.diff(defaults, wanted, null, default))))

    /** where every entry of the popup is (x, y), in the popup the keyboard opens */
    private fun places(kb: Keyboard, key: Key): Map<String, Pair<Int, Int>> =
        PopupKeysKeyboard.Builder(latinIME, key, kb, false, 0, 0, android.graphics.Paint()).build().sortedKeys.filter { !it.isSpacer }.associate { (it.label ?: it.iconName!!) to (it.x to it.y) }

    /** the popup's entry under the finger when it opens: the one whose column holds the popup's default coordinate, in the bottom row */
    private fun underFinger(kb: Keyboard, key: Key): String {
        val p = PopupKeysKeyboard.Builder(latinIME, key, kb, false, 0, 0, android.graphics.Paint()).build()
        val keys = p.sortedKeys.filter { !it.isSpacer }
        val bottom = keys.maxOf { it.y }
        // as PopupKeysKeyboardView places it: the default coordinate at the middle of the key, the panel kept inside the keyboard
        val middle = key.x + key.width / 2
        val panelX = (middle - p.defaultCoordX).coerceIn(0, maxOf(0, kb.mId.width - p.mOccupiedWidth))
        return keys.filter { it.y == bottom }.minBy { kotlin.math.abs(panelX + it.x + it.width / 2 - middle) }.let { it.label ?: it.iconName!! }
    }

    private fun rows(kb: Keyboard, key: Key): List<List<String>> =
        PopupKeysKeyboard.Builder(latinIME, key, kb, false, 0, 0, android.graphics.Paint()).build().sortedKeys.filter { !it.isSpacer }
            .groupBy { it.y }.toSortedMap(compareByDescending { it }).values.map { r -> r.sortedBy { it.x }.map { it.label ?: it.iconName!! } }

    private fun <T> List<T>.swapped(a: T, b: T) = map { if (it == a) b else if (it == b) a else it }

    private fun withAllPopups(block: () -> Unit) {
        latinIME.prefs().edit { putString(Settings.PREF_MORE_POPUP_KEYS, "all") }; stock = true; reload()
        try { block() } finally { stock = false; latinIME.prefs().edit { remove(Settings.PREF_MORE_POPUP_KEYS) }; PopupEdits.publish(null); reload() }
    }
    private fun reload() {
        KeyboardLayoutSet.onSystemLocaleChanged()
    }

    @Test fun `moving two entries of the period moves nothing else, also in the long menu`() {
        fun check(columns: Int?) {
            PopupEdits.publish(null)
            val before = kb(); val d = before.key(".").specs()
            val was = places(before, before.key("."))
            if (columns != null) { assertTrue(d.size > 10, "$d"); assertEquals(columns, before.key(".").popupKeysColumnNumber) }
            edit(".", d, d.swapped("?", "!"))
            val after = kb(); val now = places(after, after.key("."))
            assertEquals(was["?"], now["!"]); assertEquals(was["!"], now["?"])
            for (s in was.keys - setOf("?", "!")) assertEquals(was[s], now[s], s)
        }
        check(null)
        withAllPopups { check(kb().key(".").popupKeysColumnNumber.also {  assertTrue(it > 5, "columns $it") }) }
    }

    @Test fun `a shorter or longer menu keeps the width of a wide default one`() = withAllPopups {
        val d = kb().key(".").specs(); val wide = rows(kb(), kb().key(".")).first().size
        assertTrue(wide > 5)
        edit(".", d, d - "#"); assertTrue(rows(kb(), kb().key(".")).first().size > 5)
        edit(".", d, d + "€"); assertTrue(rows(kb(), kb().key(".")).first().size > 5)
    }

    @Test fun `question mark on the right of ! and the default`() {
        val d = kb().key(".").specs()
        assertEquals(listOf("?", "!"), d)
        assertEquals("?", underFinger(kb(), kb().key("."))); assertEquals(listOf(listOf("?", "!")), rows(kb(), kb().key(".")))
        edit(".", d, listOf("!", "?"), "?")
        assertEquals(listOf(listOf("!", "?")), rows(kb(), kb().key(".")))
        assertEquals("?", underFinger(kb(), kb().key(".")))
        edit(".", d, d, "!") // the order of the default menu, another default entry
        assertEquals(listOf(listOf("?", "!")), rows(kb(), kb().key(".")))
        assertEquals("!", underFinger(kb(), kb().key(".")))
        PopupEdits.publish(null)
        assertEquals("?", underFinger(kb(), kb().key(".")))
    }

    @Test fun `every entry of every key can be the default`() {
        fun all() {
            PopupEdits.publish(null)
            val p = PopupEdits.withPlain { kb() }
            var inOrder = 0
            for (k in p.sortedKeys) {
                val label = k.label ?: continue
                if (k.iconName != null || k.code <= 32) continue
                val d = k.specs()
                if (d.size < 2) continue
                for (e in d) {
                    edit(label, d, d, e)
                    val live = kb(); val key = live.sortedKeys.first { it.label == label && it.x == k.x && it.y == k.y }
                    assertEquals(d, key.specs())
                    val shown = key.popupKeys!!.first { it.mSpec == e }.let { it.mLabel ?: it.mIconName!! }
                    assertEquals(shown, underFinger(live, key), "default $e of $label $d")
                    val flat = rows(live, key).flatten()
                    assertEquals(d.size, flat.size)
                    if (flat == key.popupKeys!!.map { it.mLabel ?: it.mIconName!! }) inOrder++
                }
            }
            assertTrue(inOrder > 20, "most choices keep the order of the list: $inOrder")
        }
        all()
        withAllPopups { all() }
    }

    @Test fun `a default that is not in the menu is none, and the choice survives the stored form`() {
        val d = listOf("?", "!")
        assertNull(PopupEdits.diff(d, d, null, "x"))
        assertNull(PopupEdits.diff(d, listOf("?", "€"), null, "!")!!.default)
        val e = PopupEdits.diff(d, listOf("!", "?"), "!", "?")!!
        val raw = PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", ".", e))!!
        assertEquals(e, PopupEdits.parse(raw).edit("qwerty", "."))
        assertEquals(1, PopupEdits.defaultIndex(e, arrayOf("!", "?"))); assertEquals(-1, PopupEdits.defaultIndex(e, arrayOf("!")))
        assertNull(PopupEdits.parse(raw.replace("\"d\":\"?\"", "\"d\":5")).edit("qwerty", ".")!!.default)
        assertTrue("\"d\"" !in PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", ".", PopupEdits.diff(d, listOf("!", "?"))))!!)
    }

    @Test fun `a web address field keeps its own period menu`() {
        val url = kb(KeyboardMode.URL).key(".").specs(); val d = kb().key(".").specs()
        edit(".", d, listOf("!", "?"), "?")
        assertEquals(url, kb(KeyboardMode.URL).key(".").specs())
        assertEquals(-1, kb(KeyboardMode.URL).key(".").vbPopupDefaultIndex)
    }
}
