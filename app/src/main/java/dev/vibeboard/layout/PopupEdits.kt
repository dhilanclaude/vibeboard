// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.internal.KeySpecParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * "Long-press menus" (Preferences): the person decides what the long-press menu of any key of a letter layout holds. HeliBoard builds that menu from several sources
 * (the layout's own popup keys, the language's, the symbol and number hints, in the order of "Popup key order"); this object changes the RESULT of that, so every
 * source, order and hint setting keeps working as before and a key without an edit is exactly what it was.
 *
 * What is stored, per layout name (the main layout of a language: "qwerty", "azerty", a custom layout's name) and per key (its unshifted label): an [Edit] with
 *  - [Edit.order]: the menu the person left, in order (entry 0 is the one under the finger when the menu opens),
 *  - [Edit.added]: the entries of that menu that the person typed or kept from elsewhere (not part of the key's default menu when the edit was made),
 *  - [Edit.removed]: the default entries the person took out.
 * An edit is applied to the key's CURRENT default menu ([apply]): a default entry that the person never saw (a switch such as the number row changed what the menu
 * holds, or an update added an entry) is not lost and not forced: it appears at its default place (after its predecessor) unless the person removed it; an entry
 * that the default no longer has and that the person did not add is dropped (e.g. the digit that the number row now types). So edits follow the other settings
 * instead of freezing a copy of today's menu. "Reset to default" deletes the edit of the key (or of the whole layout).
 *
 * Stored as one string preference [PREF] (JSON; part of the app's own settings backup like every preference; the statistics export and the share export never
 * read it: SettingsBlock leaves it out entirely). Edits are shared by all languages that use the same layout name; an entry is typed exactly as it was written
 * ([literal] escapes the characters that the key-spec syntax would read as syntax), by the normal popup path (no coordinates, so no touch statistics).
 */
object PopupEdits {
    const val PREF = "vb_popup_edits"
    const val MAX_ENTRY_CHARS = 32
    const val MAX_ENTRIES = 40
    private const val VERSION = 1

    /**
     * the menu of one key after the person's edits: see the class comment. [hint] is the choice "Hint shown on the key": null = Default (what "Select hint source" gives),
     * [HINT_NONE] = no hint, else the spec of one entry of the menu (stored as "h"; an edit without it, also one stored by an older build, means Default).
     * [default] is the choice "Default entry" (stored as "d"): null = the first entry is under the finger when the menu opens and the others are placed around it (HeliBoard's
     * arrangement), else the spec of the entry that is under the finger, with the menu laid out from left to right in its order.
     */
    data class Edit(val order: List<String>, val added: Set<String>, val removed: Set<String>, val hint: String? = null, val default: String? = null)

    /** the place in [menu] of the default entry chosen in [edit]; -1: no choice, or the chosen entry is not in the menu (then the first entry is the default, as always) */
    @JvmStatic fun defaultIndex(edit: Edit, menu: Array<String>): Int = edit.default?.let { menu.indexOf(it) } ?: -1

    /**
     * the entries of a popup with a chosen default, in the order they are placed (left to right, bottom row first): the order of the menu, except that the default (at [index]) is put
     * at [column] of the bottom row, the place under the finger, when it would be elsewhere (a menu of several rows, a key too near the edge of the keyboard)
     */
    @JvmStatic fun <T> placed(menu: Array<T>, index: Int, column: Int): Array<T> {
        val l = menu.toMutableList()
        l.add(column, l.removeAt(index))
        return menu.copyOf().also { for (i in it.indices) it[i] = l[i] }
    }

    /** the stored hint choice "None" (no entry has an empty spec) */
    const val HINT_NONE = ""

    /**
     * What the hint of the key is for [edit] with [menu] as its menu: null = Default (no choice, or the chosen entry is no longer in the menu: it falls back),
     * [HINT_NONE] = none, else the spec of the entry to show.
     */
    @JvmStatic fun hintChoice(edit: Edit, menu: Array<String>): String? {
        val h = edit.hint ?: return null
        return if (h == HINT_NONE || h in menu) h else null
    }

    /** the name in the edits of the action key (Enter): a key with an icon and no label of its own; other keys are named by their label */
    const val ENTER = "enter"

    /** the name of the key with the spec code [code] when it is not named by its label ([ENTER] for the Enter key), else null */
    @JvmStatic fun functionalId(code: Int): String? = if (code == helium314.keyboard.latin.common.Constants.CODE_ENTER) ENTER else null

    /**
     * The scope the menu edits of a page are stored under: the main layout's name on the letter pages (as always), [KeyOverrides.PAGE_SYMBOLS] and [KeyOverrides.PAGE_MORE_SYMBOLS] on
     * the symbols page and the shifted symbols page (the same for every language and symbols layout: the edits go by the key's label), null on every other page (not editable).
     */
    @JvmStatic fun scopeOf(id: helium314.keyboard.keyboard.KeyboardId): String? = when {
        id.element.isAlphabet -> id.subtype.mainLayoutName
        id.element == helium314.keyboard.keyboard.KeyboardElement.SYMBOLS -> KeyOverrides.PAGE_SYMBOLS
        id.element == helium314.keyboard.keyboard.KeyboardElement.SYMBOLS_SHIFTED -> KeyOverrides.PAGE_MORE_SYMBOLS
        id.element == helium314.keyboard.keyboard.KeyboardElement.NUMPAD -> KeyOverrides.PAGE_NUMPAD
        id.element == helium314.keyboard.keyboard.KeyboardElement.PHONE -> KeyOverrides.PAGE_PHONE
        id.element == helium314.keyboard.keyboard.KeyboardElement.PHONE_SYMBOLS -> KeyOverrides.PAGE_PHONE_SYMBOLS
        id.element == helium314.keyboard.keyboard.KeyboardElement.NUMBER -> KeyOverrides.PAGE_NUMBER
        else -> null
    }

    /** layout name -> key label (or [ENTER]) -> edit */
    class Store(val layouts: Map<String, Map<String, Edit>>) {
        fun isEmpty() = layouts.isEmpty()
        fun edit(layout: String, key: String): Edit? = layouts[layout]?.get(key)
    }

    val EMPTY = Store(emptyMap())

    // ---- the state the keyboard reads --------------------------------------------------------------------------------------------------------------------------

    @Volatile private var raw: String? = null
    @Volatile private var parsed: Store = EMPTY
    private val plain = ThreadLocal<Boolean>()

    /** set from the settings (SettingsValues) and from the screen after it writes; the keyboard cache is keyed by [stamp] (KeyboardLayoutSet) */
    @JvmStatic fun publish(value: String?) {
        if (value == raw) return
        parsed = parse(value)
        raw = value
    }

    /** changes whenever the stored edits change (whoever changed them: the screen, a restored backup) */
    @JvmStatic fun stamp(): Int = if (parsed.isEmpty()) 0 else (raw?.hashCode() ?: 0) or 1

    @JvmStatic fun current(): Store = parsed

    /** whether menus are being built as HeliBoard makes them (no edits, no own-letter entry): the settings screen asks for the defaults that way */
    @JvmStatic fun isPlain(): Boolean = plain.get() == true

    fun <T> withPlain(block: () -> T): T {
        val before = plain.get()
        plain.set(true)
        try { return block() } finally { if (before == null) plain.remove() else plain.set(before) }
    }

    // ---- applying -----------------------------------------------------------------------------------------------------------------------------------------------

    /** the person's edit of the key [label] on layout [layout], or null when there is none (or the menus are being built plain, as HeliBoard makes them) */
    @JvmStatic fun editOf(layout: String?, label: String?): Edit? {
        if (layout == null || label == null || isPlain()) return null
        return parsed.edit(layout, label)
    }

    /** the menu after [edit], built from [defaults] (the popup specs HeliBoard made for the key, without the layout flags); an empty array: the person removed every entry */
    @JvmStatic fun editedMenu(edit: Edit, defaults: Array<String>?): Array<String> = apply(defaults?.toList() ?: emptyList(), edit).toTypedArray()

    /** [defaults] changed by [edit]; see the class comment for what happens to entries the edit does not know */
    fun apply(defaults: List<String>, edit: Edit): List<String> {
        val dset = defaults.toSet()
        val out = ArrayList<String>()
        for (e in edit.order) if ((e in edit.added || e in dset) && e !in out) out.add(e)
        val known = edit.order.toSet() + edit.removed
        for ((i, d) in defaults.withIndex()) {
            if (d in known || d in out) continue
            var at = 0
            for (j in i - 1 downTo 0) {
                val p = out.indexOf(defaults[j])
                if (p >= 0) { at = p + 1; break }
            }
            out.add(at, d)
        }
        return out
    }

    /**
     * the edit that turns [defaults] into [wanted] (entries in the order they should have) with the hint choice [hint], null when they are the same and there is
     * neither a hint choice nor a [default] entry. A hint that is not [HINT_NONE] and not an entry of [wanted] is no choice (it falls back to Default); so is such a [default].
     */
    fun diff(defaults: List<String>, wanted: List<String>, hint: String? = null, default: String? = null): Edit? {
        val w = wanted.distinct().take(MAX_ENTRIES)
        val h = hint?.takeIf { it == HINT_NONE || it in w }
        val d = default?.takeIf { it in w }
        if (w == defaults && h == null && d == null) return null
        if (w == defaults) return Edit(emptyList(), emptySet(), emptySet(), h, d) // only the hint or the default entry is chosen: no order is stored, so the menu keeps following the default
        val dset = defaults.toSet()
        val wset = w.toSet()
        return Edit(w, w.filter { it !in dset }.toSet(), defaults.filter { it !in wset }.toSet(), h, d)
    }

    /** what the key's menu is for the person: the edit applied to [defaults], or [defaults] themselves (the own-letter entry is part of [defaults] there) */
    fun menuOf(store: Store, layout: String, key: String, defaults: List<String>): List<String> =
        store.edit(layout, key)?.let { apply(defaults, it) } ?: defaults

    // ---- the text of an entry ------------------------------------------------------------------------------------------------------------------------------------

    /** the popup spec that types exactly [text] (the characters of the key-spec syntax are escaped) */
    fun literal(text: String): String {
        val sb = StringBuilder()
        for ((i, c) in text.withIndex()) {
            if (c == '\\' || c == '|' || (c == '!' && i == 0)) sb.append('\\')
            sb.append(c)
        }
        return sb.toString()
    }

    /** whether [text] can be an entry: not empty, not longer than [MAX_ENTRY_CHARS], no control characters */
    fun valid(text: String): Boolean = text.isNotEmpty() && text.length <= MAX_ENTRY_CHARS && text.none { it.isISOControl() }

    /** what the person reads for a spec: the label of a text entry, the icon's name in brackets for an icon entry */
    fun shown(spec: String): String = try {
        KeySpecParser.getIconName(spec)?.let { "[$it]" } ?: KeySpecParser.getLabel(spec)?.takeIf { it.isNotEmpty() } ?: spec
    } catch (_: Throwable) { spec }

    // ---- the stored form ----------------------------------------------------------------------------------------------------------------------------------------

    /** tolerant: anything that is not the stored form (an older or broken value) is no edits at all */
    fun parse(text: String?): Store {
        if (text.isNullOrBlank()) return EMPTY
        return try {
            val root = Json.parseToJsonElement(text).jsonObject
            val out = LinkedHashMap<String, Map<String, Edit>>()
            for ((layout, keys) in root["l"]?.jsonObject ?: return EMPTY) {
                val m = LinkedHashMap<String, Edit>()
                for ((key, e) in (try { keys.jsonObject } catch (_: Throwable) { continue })) { try {
                    val o = e.jsonObject
                    val order = o["o"]?.jsonArray?.map { it.jsonPrimitive.content }?.filter { it.isNotEmpty() }?.distinct()?.take(MAX_ENTRIES) ?: continue
                    val added = o["a"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
                    val removed = o["r"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
                    val hint = (o["h"] as? JsonPrimitive)?.takeIf { it.isString }?.content // absent (version 1 data, no choice) = Default
                    val default = (o["d"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    m[key] = Edit(order, added.intersect(order.toSet()), removed, hint, default) } catch (_: Throwable) { }
                }
                if (m.isNotEmpty()) out[layout] = m
            }
            if (out.isEmpty()) EMPTY else Store(out)
        } catch (_: Throwable) { EMPTY }
    }

    /** null when there is nothing to store (the preference is then removed: a person without edits stores nothing) */
    fun render(store: Store): String? {
        if (store.isEmpty()) return null
        val json = buildJsonObject {
            put("v", VERSION)
            put("l", buildJsonObject {
                for ((layout, keys) in store.layouts.toSortedMap()) put(layout, buildJsonObject {
                    for ((key, e) in keys.toSortedMap()) put(key, buildJsonObject {
                        put("o", strings(e.order))
                        if (e.added.isNotEmpty()) put("a", strings(e.added.sorted()))
                        if (e.removed.isNotEmpty()) put("r", strings(e.removed.sorted()))
                        if (e.hint != null) put("h", e.hint)
                        if (e.default != null) put("d", e.default)
                    })
                })
            })
        }
        return json.toString()
    }

    private fun strings(list: Collection<String>): JsonArray = buildJsonArray { list.forEach { add(JsonPrimitive(it)) } }

    /** [store] with the edit of [key] on [layout] set (null: removed = reset to default) */
    fun with(store: Store, layout: String, key: String, edit: Edit?): Store {
        val layouts = LinkedHashMap(store.layouts)
        val keys = LinkedHashMap(layouts[layout] ?: emptyMap())
        if (edit == null) keys.remove(key) else keys[key] = edit
        if (keys.isEmpty()) layouts.remove(layout) else layouts[layout] = keys
        return Store(layouts)
    }

    /** [store] without any edit of [layout] */
    fun withoutLayout(store: Store, layout: String): Store = Store(store.layouts - layout)
}
