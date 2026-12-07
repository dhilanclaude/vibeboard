// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyData
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * "Key layout" (Long-press menus screen): the person changes which LETTER a key of the main letter layout shows and types. What a letter key shows and what it types stay
 * tied: one new character replaces both (the shifted form is the layout's capital of it), no separate display label. A delta layer over the layout, like [PopupEdits]:
 * the layout file is never touched; the layer is applied to the parsed key list of the main layout ([apply], called by the keyboard parser), so every consumer sees ordinary
 * keys, and "Reset" deletes the record.
 *
 * Stored as one string preference [PREF] (JSON `{"v":1,"l":{"qwerty":{"e":"t","t":"e"}}}`: layout name, original letter -> the letter it shows now), in the settings backup,
 * left out of every export (SettingsBlock). The mapping always stays injective (no two keys with one letter): [set] swaps with the key that has the new letter.
 *
 * What the keyboard LEARNED about a cell (its touch center and spread, the statistics behind it) belongs to the cell, not to the letter: see [CellMap]; changing a letter
 * keeps the cell's aim, and a reset gives it back.
 */
object KeyOverrides {
    const val PREF = "vb_key_overrides"
    private const val VERSION = 1

    /** layout name -> (the original letter of a key, as a lower-case code point) -> (the code point it shows and types now); identity entries are never stored */
    class Store(val layouts: Map<String, Map<Int, Int>>) {
        fun isEmpty() = layouts.isEmpty()
        fun of(layout: String): Map<Int, Int> = layouts[layout].orEmpty()
    }

    val EMPTY = Store(emptyMap())

    @Volatile private var raw: String? = null
    @Volatile private var parsed: Store = EMPTY
    private val off = ThreadLocal<Boolean>()

    /** set from the settings (SettingsValues) and from the screen after it writes; the keyboard cache is keyed by [stamp] (KeyboardLayoutSet) */
    @JvmStatic fun publish(value: String?) {
        if (value == raw) return
        parsed = parse(value)
        raw = value
        CellMap.invalidate()
    }

    /** changes whenever the stored overrides change */
    @JvmStatic fun stamp(): Int = if (parsed.isEmpty()) 0 else (raw?.hashCode() ?: 0) or 1

    @JvmStatic fun current(): Store = parsed

    /** the changes of [layout] now: original -> new (empty while none, and while keyboards are made as the layout files have them, see [withoutOverrides]) */
    @JvmStatic fun mapFor(layout: String?): Map<Int, Int> = if (layout == null || off.get() == true) emptyMap() else parsed.of(layout)

    /** runs [block] with keyboards made as the layout files have them (the settings screen asks for the original letter of every key that way) */
    fun <T> withoutOverrides(block: () -> T): T {
        val before = off.get()
        off.set(true)
        try { return block() } finally { if (before == null) off.remove() else off.set(before) }
    }

    /** the scope of the symbols page and of the shifted symbols page: edits of their keys are stored under these names, apart from the layouts' (a layout name never has a colon) */
    const val PAGE_SYMBOLS = "page:symbols"
    const val PAGE_MORE_SYMBOLS = "page:more_symbols"
    /** the digits of the number row (on the letter pages and the symbols pages), the number pad (portrait and landscape), the phone pages and the number page of a number field */
    const val PAGE_NUMBER_ROW = "page:number_row"
    const val PAGE_NUMPAD = "page:numpad"
    const val PAGE_PHONE = "page:phone"
    const val PAGE_PHONE_SYMBOLS = "page:phone_symbols"
    const val PAGE_NUMBER = "page:number"

    /** the scope of the keys that the layout of type [type] gives a page (null: not editable) */
    @JvmStatic fun scopeOfLayout(type: helium314.keyboard.latin.utils.LayoutType): String? = when (type) {
        helium314.keyboard.latin.utils.LayoutType.SYMBOLS -> PAGE_SYMBOLS
        helium314.keyboard.latin.utils.LayoutType.MORE_SYMBOLS -> PAGE_MORE_SYMBOLS
        helium314.keyboard.latin.utils.LayoutType.NUMPAD, helium314.keyboard.latin.utils.LayoutType.NUMPAD_LANDSCAPE -> PAGE_NUMPAD
        helium314.keyboard.latin.utils.LayoutType.PHONE -> PAGE_PHONE
        helium314.keyboard.latin.utils.LayoutType.PHONE_SYMBOLS -> PAGE_PHONE_SYMBOLS
        helium314.keyboard.latin.utils.LayoutType.NUMBER -> PAGE_NUMBER
        else -> null
    }

    /** whether [scope] names a page other than the letters of a layout: its keys are not letters, any single character can be on them */
    @JvmStatic fun isPage(scope: String?): Boolean = scope != null && scope.startsWith("page:")

    /** whether [cp] can be the character of a key on a page: a printable character, not a space or a control character */
    fun isPageChar(cp: Int): Boolean = cp > 32 && !Character.isISOControl(cp) && !Character.isWhitespace(cp) && Character.isDefined(cp) && Character.getType(cp) != Character.FORMAT.toInt()

    /** [rows] (the parsed key list of the main layout, or of a page of [scope]) with the characters changed; the same list when nothing is changed for [layout] */
    @JvmStatic fun apply(layout: String?, rows: MutableList<MutableList<KeyData>>): MutableList<MutableList<KeyData>> {
        val m = mapFor(layout)
        if (m.isEmpty()) return rows
        val page = isPage(layout)
        return rows.mapTo(ArrayList(rows.size)) { row -> row.mapTo(ArrayList(row.size)) { if (page) remapChar(it, m) else remap(it, m) } }
    }

    /** a key of a page made as [m] says (the character it shows and types, label and code together); keys with a longer label, a label that is not a character of the map, or an explicit code of their own are left as they are */
    fun remapChar(k: KeyData, m: Map<Int, Int>): KeyData {
        val label = k.label
        if (label.isEmpty() || label.codePointCount(0, label.length) != 1) return k
        val cp = label.codePointAt(0)
        val to = m[cp] ?: return k
        if (k.code != KeyCode.UNSPECIFIED && k.code != cp) return k
        return k.copy(newLabel = String(Character.toChars(to)), newCode = if (k.code == KeyCode.UNSPECIFIED) KeyCode.UNSPECIFIED else to)
    }

    /** a letter key made as [m] says; every other key as it is. The new letter replaces label and code together; an explicit code that is not the letter's own is left alone */
    fun remap(k: KeyData, m: Map<Int, Int>): KeyData {
        val label = k.label
        if (label.isEmpty() || label.codePointCount(0, label.length) != 1) return k
        val cp = label.codePointAt(0)
        val to = m[cp] ?: return k
        if (!Character.isLetter(cp) || (k.code != KeyCode.UNSPECIFIED && k.code != cp)) return k
        return k.copy(newLabel = String(Character.toChars(to)), newCode = if (k.code == KeyCode.UNSPECIFIED) KeyCode.UNSPECIFIED else to)
    }

    // ---- editing ------------------------------------------------------------------------------------------------------------------------------------------

    /** what [set] did to the letters: [removed] is the letter that is on no key any more (null: none), [swappedWith] the original letter of the key that took this key's letter */
    class Change(val store: Store, val removed: Int?, val swappedWith: Int?)

    /**
     * [store] with the key whose original letter is [original] showing [newLetter] on [layout]. [shown] is what every key shows now (original -> now, the identity for keys that are
     * not changed): when another key shows [newLetter] the two swap, so no two keys ever show one letter; otherwise the letter this key had is gone from the keyboard ([Change.removed]).
     * [newLetter] equal to [original] is a reset of the key (which also swaps back with the key that took the letter).
     */
    fun set(store: Store, layout: String, original: Int, newLetter: Int, shown: Map<Int, Int>): Change {
        val now = shown.toMutableMap()
        val mine = now[original] ?: original
        val other = now.entries.firstOrNull { it.value == newLetter && it.key != original }?.key
        var removed: Int? = null
        var swapped: Int? = null
        if (newLetter != mine) {
            if (other != null) { now[other] = mine; swapped = other } else removed = mine
            now[original] = newLetter
        }
        // only the keys that differ from their original letter are stored
        val changed = now.filter { it.key != it.value }
        val layouts = LinkedHashMap(store.layouts)
        if (changed.isEmpty()) layouts.remove(layout) else layouts[layout] = changed
        return Change(Store(layouts), removed, swapped)
    }

    /** [store] without the changes of [layout] (all keys back to the letters of the layout file) */
    fun withoutLayout(store: Store, layout: String): Store = Store(store.layouts - layout)

    // ---- the stored form ------------------------------------------------------------------------------------------------------------------------------------

    /** tolerant: anything that is not the stored form is no changes; a mapping that is not injective, or whose entries are not single letters, is dropped as a whole layout */
    fun parse(text: String?): Store {
        if (text.isNullOrBlank()) return EMPTY
        return try {
            val root = Json.parseToJsonElement(text).jsonObject
            val out = LinkedHashMap<String, Map<Int, Int>>()
            for ((layout, keys) in root["l"]?.jsonObject ?: return EMPTY) {
                val m = LinkedHashMap<Int, Int>()
                val page = isPage(layout)
                for ((from, to) in (try { keys.jsonObject } catch (_: Throwable) { continue })) { try {
                    val f = from.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) == 1 }?.codePointAt(0) ?: continue
                    val t = to.jsonPrimitive.content.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) == 1 }?.codePointAt(0) ?: continue
                    if (f == t) continue
                    if (if (page) isPageChar(f) && isPageChar(t) else Character.isLetter(f) && Character.isLetter(t)) m[f] = t } catch (_: Throwable) { } // letters on a layout, any printable character on a page
                }
                if (m.isNotEmpty() && m.values.toSet().size == m.size) out[layout] = m
            }
            if (out.isEmpty()) EMPTY else Store(out)
        } catch (_: Throwable) { EMPTY }
    }

    /** null when nothing is changed (the preference is then removed) */
    fun render(store: Store): String? {
        if (store.isEmpty()) return null
        return buildJsonObject {
            put("v", VERSION)
            put("l", buildJsonObject {
                for ((layout, m) in store.layouts.toSortedMap()) put(layout, buildJsonObject {
                    for ((from, to) in m.toSortedMap()) put(String(Character.toChars(from)), JsonPrimitive(String(Character.toChars(to))))
                })
            })
        }.toString()
    }
}
