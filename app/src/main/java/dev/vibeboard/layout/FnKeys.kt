// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.internal.KeySpecParser
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyData
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyLabel
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyType
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.SimplePopups
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.TextKeyData
import helium314.keyboard.keyboard.Key
import helium314.keyboard.latin.common.Constants
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * "Function keys" (Long-press menus screen, key pages of Shift, Backspace, ?123, emoji, language, comma, period, space and Enter): the person changes what a function key of the
 * letter keyboard DOES (any other function key, or any special key of the list [SpecialKeys]) and what it SHOWS (a text of a few characters, or an icon). A delta layer like
 * [PopupEdits] and [KeyOverrides]: the layout file is never touched; the layer is applied to the parsed functional rows of the letter pages ([apply], called by the keyboard
 * parser), so every consumer sees ordinary keys, and "Reset" deletes the record. The key keeps its place, its width and its look (the background of its slot).
 *
 * Stored as one string preference [PREF] (JSON `{"v":1,"k":{"delete":{"a":"emoji","t":"E"}}}`: the key's id, `a` = the action (the id of a function key: it then does what that
 * key does; or a special-key spec), `t` = the text it shows or `i` = the icon it shows), in the settings backup, left out of every export (SettingsBlock).
 *
 * INVARIANTS: whatever is stored, the letter keyboard keeps a way to the symbols page ([KeyCode.SYMBOL_ALPHA] or [KeyCode.SYMBOL]; the way back is on the symbols page, which is not
 * changed), an Enter key, a Backspace key and a space bar ([violations]). The screen refuses an edit that would break one (and says which); [apply] ignores a stored set that
 * breaks one that the layout itself keeps (a layout or a setting changed under it), so the keyboard can never be left without them.
 */
object FnKeys {
    const val PREF = "vb_fn_keys"
    /** the longest text a key can show */
    const val MAX_TEXT = 6
    private const val VERSION = 1

    /** the function keys of the letter pages, named by the label that functional_keys.json gives them (Enter is "action") */
    val IDS_LETTERS: List<String> = listOf("shift", "delete", "symbol_alpha", "comma", "language_switch", "emoji", "space", "period", "action")

    /**
     * every function key of any page: those of the letter pages and the keys that the other pages have as well: "alpha" (back to the letters, the number pad), "symbol" (the ?123 key of the
     * number pad), "numpad" and "dpad" (the keys that open them, on layouts that have them). The symbols pages use the functional row (as the letter pages), the number pad, the phone pages and
     * the number page have these keys inside their layout files.
     */
    val IDS: List<String> = IDS_LETTERS + listOf("alpha", "symbol", "numpad", "dpad")

    /** the code a function key sends when it is not changed */
    fun defaultCode(id: String): Int? = when (id) {
        "alpha" -> KeyCode.ALPHA
        "symbol" -> KeyCode.SYMBOL
        "numpad" -> KeyCode.NUMPAD
        "dpad" -> KeyCode.DPAD
        "shift" -> KeyCode.SHIFT
        "delete" -> KeyCode.DELETE
        "symbol_alpha" -> KeyCode.SYMBOL_ALPHA
        "comma" -> ','.code
        "language_switch" -> KeyCode.LANGUAGE_SWITCH
        "emoji" -> KeyCode.EMOJI
        "space" -> Constants.CODE_SPACE
        "period" -> '.'.code
        "action" -> Constants.CODE_ENTER
        else -> null
    }

    /** the action that is a function key's own (the id of a function key), not a special key's spec */
    fun isFunctionAction(action: String): Boolean = action in IDS

    /** the code an action sends: that of the function key it names, or that of the special key's spec (null: not known) */
    fun codeOf(action: String): Int? {
        if (isFunctionAction(action)) return defaultCode(action)
        // a special key's spec names its code (!code/N) or the one character it types (after the |)
        val after = action.substringAfter('|', "")
        if (!action.contains("!code/") && after.codePointCount(0, after.length) != 1) return null
        return try { KeySpecParser.getCode(action).takeIf { it != KeyCode.NOT_SPECIFIED && it != KeyCode.UNSPECIFIED } } catch (_: Throwable) { null }
    }

    /** what one function key is made to be: [action] (null: its own), and what it shows: [text] or [icon] (both null: its own) */
    data class Edit(val action: String? = null, val text: String? = null, val icon: String? = null) {
        fun isDefault() = action == null && text == null && icon == null
    }

    /**
     * [keys]: the edits of the letter pages (every layout); [pages]: the edits of the other pages, by the page's scope ([KeyOverrides.PAGE_SYMBOLS], [KeyOverrides.PAGE_MORE_SYMBOLS],
     * [KeyOverrides.PAGE_NUMPAD], [KeyOverrides.PAGE_PHONE], [KeyOverrides.PAGE_PHONE_SYMBOLS], [KeyOverrides.PAGE_NUMBER]).
     */
    class Store(val keys: Map<String, Edit>, val pages: Map<String, Map<String, Edit>> = emptyMap()) {
        fun isEmpty() = keys.isEmpty() && pages.isEmpty()
        fun edit(id: String): Edit? = keys[id]
        /** the edit of the function key [id] on the page [scope] (null: the letter pages) */
        fun editOn(scope: String?, id: String): Edit? = if (scope == null) keys[id] else pages[scope]?.get(id)
        /** the edits of the page [scope] (null: the letter pages) */
        fun editsOf(scope: String?): Map<String, Edit> = if (scope == null) keys else pages[scope].orEmpty()
    }

    /** the scopes of the pages other than the letters whose function keys can be changed */
    val PAGE_SCOPES: List<String> = listOf(KeyOverrides.PAGE_SYMBOLS, KeyOverrides.PAGE_MORE_SYMBOLS, KeyOverrides.PAGE_NUMPAD, KeyOverrides.PAGE_PHONE, KeyOverrides.PAGE_PHONE_SYMBOLS, KeyOverrides.PAGE_NUMBER)

    /** the scope of the page of [element] ([PAGE_SCOPES]); null for the letter pages and the pages that are not editable */
    @JvmStatic fun scopeOfElement(element: helium314.keyboard.keyboard.KeyboardElement): String? = when (element) {
        helium314.keyboard.keyboard.KeyboardElement.SYMBOLS -> KeyOverrides.PAGE_SYMBOLS
        helium314.keyboard.keyboard.KeyboardElement.SYMBOLS_SHIFTED -> KeyOverrides.PAGE_MORE_SYMBOLS
        helium314.keyboard.keyboard.KeyboardElement.NUMPAD -> KeyOverrides.PAGE_NUMPAD
        helium314.keyboard.keyboard.KeyboardElement.PHONE -> KeyOverrides.PAGE_PHONE
        helium314.keyboard.keyboard.KeyboardElement.PHONE_SYMBOLS -> KeyOverrides.PAGE_PHONE_SYMBOLS
        helium314.keyboard.keyboard.KeyboardElement.NUMBER -> KeyOverrides.PAGE_NUMBER
        else -> null
    }

    val EMPTY = Store(emptyMap())

    @Volatile private var raw: String? = null
    @Volatile private var parsed: Store = EMPTY
    private val off = ThreadLocal<Boolean>()

    /** set from the settings (SettingsValues) and from the screen after it writes; the keyboard cache is keyed by [stamp] (KeyboardLayoutSet) */
    @JvmStatic fun publish(value: String?) {
        if (value == raw) return
        parsed = parse(value)
        cellsMade = cellsOf(parsed)
        raw = value
        CellMap.invalidate()
    }

    // ---- the learned data belongs to the CELL --------------------------------------------------------------------------------------------------------------------

    /**
     * The same rule as for letters ([CellMap]): "changing what a key does does not change your aim" (owner, 2026-12-03). The statistics are kept per cell, named by the key that the
     * layout file puts in a function key's slot (in the statistics' key space, [dev.vibeboard.collect.Keys]: space, comma, period, Backspace, Enter, Shift, the symbols key). When the
     * action of a slot is changed, [toCell] names the cell that a key that now types [code] stands in, and [fromCell] the code of the key that stands in a cell now. A key that
     * has no statistics ([dev.vibeboard.collect.Keys.OTHER]: the clipboard, emoji, ...) is in no cell's way: its cell keeps its data for the key that comes back. Cells are only
     * moved when the edits are in force (the invariants hold, as in [apply]); a code that two slots send keeps the slot where it is at home, else the first.
     */
    class Cells(val toCell: Map<Int, Int>, val fromCell: Map<Int, Int>) {
        fun isEmpty() = toCell.isEmpty() && fromCell.isEmpty()
    }

    private val NO_CELLS = Cells(emptyMap(), emptyMap())
    @Volatile private var cellsMade: Cells = NO_CELLS

    /** the cells moved by the stored edits now */
    @JvmStatic fun cells(): Cells = cellsMade

    /** the statistics code of the key that is a slot's own */
    private fun cellCode(id: String): Int = dev.vibeboard.collect.VbTouch.mapKey(defaultCode(id) ?: KeyCode.UNSPECIFIED)

    /** the cells that [store] moves (empty while no action is changed or when the edits would break an invariant and are not in force) */
    fun cellsOf(store: Store): Cells {
        if (store.keys.isEmpty() || introduced(IDS_LETTERS, store).isNotEmpty()) return NO_CELLS // only the letter pages have a touch geometry: the other pages learn nothing per cell
        val other = dev.vibeboard.collect.Keys.OTHER
        val occupant = HashMap<Int, Int>() // cell code -> the statistics code of the key that stands there now
        val slots = IDS_LETTERS.filter { cellCode(it) != other }
        for (id in slots) {
            val action = store.edit(id)?.action
            occupant[cellCode(id)] = if (action == null || action == id) cellCode(id) else dev.vibeboard.collect.VbTouch.mapKey(codeOf(action) ?: KeyCode.UNSPECIFIED)
        }
        if (occupant.all { it.key == it.value }) return NO_CELLS
        val to = LinkedHashMap<Int, Int>()
        val from = LinkedHashMap<Int, Int>()
        val home = occupant.filter { it.key == it.value }.keys // a code that sits in its own cell stays there
        for (id in slots) {
            val cell = cellCode(id); val occ = occupant.getValue(cell)
            if (occ == cell) continue
            if (occ != other) {
                from[cell] = occ
                if (occ !in home && occ !in to) to[occ] = cell
            } else from[cell] = other // the cell's key has no statistics now: its data waits, and is not read as another key's
        }
        return Cells(to, from)
    }

    /** changes whenever the stored edits change */
    @JvmStatic fun stamp(): Int = if (parsed.isEmpty()) 0 else (raw?.hashCode() ?: 0) or 1

    @JvmStatic fun current(): Store = parsed

    /** runs [block] with keyboards made as the layout files have them (the settings screen asks for the stock function keys that way) */
    fun <T> withoutEdits(block: () -> T): T {
        val before = off.get()
        off.set(true)
        try { return block() } finally { if (before == null) off.remove() else off.set(before) }
    }

    // ---- the invariants ---------------------------------------------------------------------------------------------------------------------------------------

    enum class Need { SYMBOLS, ENTER, BACKSPACE, SPACE }

    /** the codes the function keys [present] on a page send with the [edits] of the page applied */
    fun codes(present: Collection<String>, edits: Map<String, Edit>): List<Int> = present.mapNotNull { id -> edits[id]?.action?.let { codeOf(it) } ?: defaultCode(id) }

    fun codes(present: Collection<String>, store: Store): List<Int> = codes(present, store.keys)

    /** what the letter keyboard lacks, with the function keys [present] (their ids) made as [store] says */
    fun violations(present: Collection<String>, store: Store): Set<Need> = violations(present, store.keys)

    /**
     * What a page lacks, with the function keys [present] made as [edits] says: a way to the other pages (the symbols page from the letters; the letters, or the other symbols page, from a
     * page: [KeyCode.SYMBOL_ALPHA], [KeyCode.SYMBOL], [KeyCode.ALPHA]), Enter, Backspace, a space bar. What a page never had is not blamed ([introduced]): the number page has no way back.
     */
    fun violations(present: Collection<String>, edits: Map<String, Edit>): Set<Need> {
        val c = codes(present, edits)
        val out = LinkedHashSet<Need>()
        if (c.none { it == KeyCode.SYMBOL_ALPHA || it == KeyCode.SYMBOL || it == KeyCode.ALPHA }) out += Need.SYMBOLS
        if (c.none { it == Constants.CODE_ENTER }) out += Need.ENTER
        if (c.none { it == KeyCode.DELETE }) out += Need.BACKSPACE
        if (c.none { it == Constants.CODE_SPACE }) out += Need.SPACE
        return out
    }

    /** what [store] takes away that the layout has: the needs that are met without edits and not with them (empty: the edits are allowed) */
    fun introduced(present: Collection<String>, store: Store): Set<Need> = introducedOn(present, store.keys)

    /** the same for the page whose [edits] are given (the edits of one page: [Store.editsOf]) */
    fun introducedOn(present: Collection<String>, edits: Map<String, Edit>): Set<Need> = violations(present, edits) - violations(present, emptyMap<String, Edit>())

    // ---- applying ---------------------------------------------------------------------------------------------------------------------------------------------

    /** the function key a parsed key of the functional rows is (its id), null for any other key */
    fun idOf(k: KeyData): String? = when {
        k.type == KeyType.PLACEHOLDER -> null
        k.label in IDS -> k.label
        k.label == "enter" -> "action" // the number page's layout file calls the Enter key enter
        k.label.endsWith("!code/key_switch_alpha_symbol") -> "symbol_alpha" // the phone pages' switch key (＊＃ and 123)
        k.code == KeyCode.SYMBOL_ALPHA -> "symbol_alpha" // the swiftkey functional row gives the key the label 123 or abc and the code
        k.code == KeyCode.SHIFT -> "shift" // on the symbols pages the swiftkey functional row's key that switches to the shifted symbols page has the label {&= or 123 and the shift code
        else -> null
    }
    // (a layout that brings its own comma and period, a two-key bottom row, replaces the functional ones: they are not edited there, and the email and web address keys that stand in for the
    // comma are never touched)

    /** the keys [apply] made in this parse, with the slot (function key id) they stand in: the width settings of the bottom row follow the slot, not the label the key got */
    private val slots = ThreadLocal<java.util.IdentityHashMap<KeyData, String>>()

    /** the slot a key that [apply] made stands in, null for any other key (the callers then go by the key's own label as before) */
    @JvmStatic fun slotOf(k: KeyData): String? = slots.get()?.get(k)

    /** whether the function keys of the page of [element] are keys of its layout file (the number pad, the phone pages, the number page), not of the functional row */
    @JvmStatic fun insideLayout(element: helium314.keyboard.keyboard.KeyboardElement): Boolean = scopeOfElement(element).let { it != null && it != KeyOverrides.PAGE_SYMBOLS && it != KeyOverrides.PAGE_MORE_SYMBOLS }

    // ---- which keys an edit reaches -----------------------------------------------------------------------------------------------------------------------------

    private val probing = ThreadLocal<Boolean>()

    /** every function key of every page with a text edit: what [probe] applies instead of the stored edits (text only: it can never break an invariant) */
    private val PROBE = Store(IDS.associateWith { Edit(text = "·") }, PAGE_SCOPES.associateWith { IDS.associateWith { Edit(text = "·") } })

    /**
     * Runs [block] (which makes keyboards) with every function key edited: the keys whose label then differs from the same keyboard made without it are the keys that [apply] reaches, the
     * function keys of the page. An ordinary key that only types a comma or a period (the top row of the dvorak layout, the phone and number pages' keys) is not one: the settings screen
     * offers the "Function key" page only for the keys that an edit changes.
     */
    fun <T> probe(block: () -> T): T {
        val before = probing.get()
        probing.set(true)
        try { return block() } finally { if (before == null) probing.remove() else probing.set(before) }
    }

    /** for each key of [live] (a keyboard made normally), whether the same key of [probed] (the same keyboard made inside [probe]) shows something else: the key an edit reaches */
    fun reached(live: List<helium314.keyboard.keyboard.Key>, probed: List<helium314.keyboard.keyboard.Key>): List<Boolean> =
        live.mapIndexed { i, k -> probed.getOrNull(i)?.let { p -> p.label != k.label || p.iconName != k.iconName } ?: false }

    /** called at the start of every keyboard parse: the slots of the keys the last one made are forgotten */
    @JvmStatic fun beginParse() { slots.remove() }

    /**
     * The rows [rows] of a page with the page's edits applied, in place: the functional rows of the letter pages and of the symbols pages, or the rows of the layout file of the number pad, the
     * phone pages and the number page (their function keys are inside it). Nothing happens while nothing is stored for the page, for pages that are not editable, and when the edits would
     * break an invariant that the page itself keeps.
     */
    @JvmStatic fun apply(params: KeyboardParams, rows: MutableList<MutableList<KeyData>>) {
        val store = if (probing.get() == true) PROBE else if (off.get() == true) EMPTY else parsed
        if (store.isEmpty()) return
        val element = params.mId.element
        val scope = scopeOfElement(element)
        if (scope == null && !element.isAlphabet) return
        val edits = store.editsOf(scope)
        if (edits.isEmpty()) return
        val present = rows.flatten().mapNotNull { idOf(it) }
        if (introducedOn(present, edits).isNotEmpty()) return
        val slotMap = java.util.IdentityHashMap<KeyData, String>()
        for (row in rows) for (i in row.indices) {
            val k = row[i]
            val id = idOf(k) ?: continue
            val e = edits[id]?.takeUnless { it.isDefault() } ?: continue
            val m = made(params, k, id, e)
            if (m !== k) { row[i] = m; slotMap[m] = id }
        }
        if (slotMap.isNotEmpty()) slots.set((slots.get() ?: java.util.IdentityHashMap()).also { it.putAll(slotMap) })
    }

    private fun typeOf(id: String): KeyType = when (id) {
        "action" -> KeyType.ENTER_EDITING
        "space" -> KeyType.NAVIGATION
        else -> KeyType.FUNCTION
    }

    /** what the key shows: [Edit.icon] as the icon part of a key spec, or [Edit.text] */
    private fun shownPart(e: Edit): String? = e.icon?.let { "${KeyboardIconsSet.PREFIX_ICON}$it" } ?: e.text

    /** the key [k] (the function key [id]) made as [e] says: the same key with another label when only the label changes, else another key in the same slot */
    private fun made(params: KeyboardParams, k: KeyData, id: String, e: Edit): KeyData =
        if (e.action == null || e.action == id) labelOnly(params, k, id, e) else replaced(params, k, id, e)

    /** the key keeps everything it is (action, menu, background, flags, width); only what it shows changes */
    private fun labelOnly(params: KeyboardParams, k: KeyData, id: String, e: Edit): KeyData {
        val left = shownPart(e) ?: return k
        val base = KeyLabel.keyLabelToActualLabel(k.label, params)
        // the part after the label of the key spec: the code, or for the text keys (comma, period) the text the key types; a key whose code the layout gives explicitly needs none
        val rest = if (k.code != KeyCode.UNSPECIFIED) "" else base.substringAfter('|', "").ifEmpty { base }
        val group = if (k.groupId != KeyData.GROUP_DEFAULT) k.groupId else when (k.label) { // the menus of these keys follow the label, which is no longer theirs
            KeyLabel.COMMA -> KeyData.GROUP_COMMA
            KeyLabel.PERIOD -> KeyData.GROUP_PERIOD
            KeyLabel.ACTION -> KeyData.GROUP_ENTER
            else -> k.groupId
        }
        val popup = if (k.label == KeyLabel.SHIFT) SimplePopups(listOf("!noPanelAutoPopupKey!", " |!code/key_capslock")) else k.popup // the caps lock entry of Shift follows the label too
        // the look and the width were given by the label (the space bar fills the row, Shift and the others have the functional background): they are kept explicitly
        val width = if (k.width == 0f && k.label == KeyLabel.SPACE && params.mId.element.takesFunctionalKeys) -1f else k.width
        return k.copy(newType = k.type ?: typeOf(id), newLabel = if (rest.isEmpty()) left else "$left|$rest", newGroupId = group, newPopup = popup, newWidth = width,
            newLabelFlags = k.labelFlags or Key.LABEL_FLAGS_PRESERVE_CASE or Key.LABEL_FLAGS_AUTO_X_SCALE)
    }

    /** another key in the slot of [k] (the function key [id]): a function key's own behavior, or a special key; the slot keeps its width and its look */
    private fun replaced(params: KeyboardParams, k: KeyData, id: String, e: Edit): KeyData {
        val spec = e.action!!.takeIf { !isFunctionAction(it) }
        val stock = if (spec == null) e.action!! else id // the function key whose own behavior the key has when no special key is chosen
        val width = if (k.width == 0f && k.label == KeyLabel.SPACE && params.mId.element.takesFunctionalKeys) -1f else k.width
        var label = spec ?: stock
        var popup: SimplePopups? = null
        var custom = spec != null
        shownPart(e)?.let { left ->
            val base = spec ?: KeyLabel.keyLabelToActualLabel(stock, params)
            label = "$left|${base.substringAfter('|', "").ifEmpty { base }}" // "!code/key_shift" of the stock label; a plain text label ("," ".") is also what the key types
            if (spec == null && stock == KeyLabel.SHIFT) popup = SimplePopups(listOf("!noPanelAutoPopupKey!", " |!code/key_capslock")) // the caps lock entry of the stock Shift key
            custom = true
        }
        val group = if (spec != null) KeyData.GROUP_NO_DEFAULT_POPUP else when (stock) {
            KeyLabel.COMMA -> KeyData.GROUP_COMMA
            KeyLabel.PERIOD -> KeyData.GROUP_PERIOD
            KeyLabel.ACTION -> KeyData.GROUP_ENTER
            else -> if (custom) KeyData.GROUP_NO_DEFAULT_POPUP else KeyData.GROUP_DEFAULT
        }
        val flags = if (custom) k.labelFlags or Key.LABEL_FLAGS_PRESERVE_CASE or Key.LABEL_FLAGS_AUTO_X_SCALE else k.labelFlags
        return TextKeyData(type = typeOf(id), label = label, groupId = group, popup = popup ?: SimplePopups(null), width = width, labelFlags = flags)
    }

    // ---- editing ----------------------------------------------------------------------------------------------------------------------------------------------

    /** [store] with the function key [id] made as [edit] (null or the default: the key is back to its own) */
    fun with(store: Store, id: String, edit: Edit?): Store = withOn(store, null, id, edit)

    /** the same on the page [scope] (null: the letter pages) */
    fun withOn(store: Store, scope: String?, id: String, edit: Edit?): Store {
        val m = LinkedHashMap(store.editsOf(scope))
        if (edit == null || edit.isDefault()) m.remove(id) else m[id] = edit
        if (scope == null) return Store(m, store.pages)
        val pages = LinkedHashMap(store.pages)
        if (m.isEmpty()) pages.remove(scope) else pages[scope] = m
        return Store(store.keys, pages)
    }

    /** [store] without the function key edits of the page [scope] */
    fun withoutPage(store: Store, scope: String): Store = Store(store.keys, store.pages - scope)

    /** whether [text] can be what a key shows: one to [MAX_TEXT] characters, none of them a character the key syntax reads (| ! ,) or a control character */
    fun validText(text: String): Boolean =
        text.isNotEmpty() && text.codePointCount(0, text.length) <= MAX_TEXT && text.none { it == '|' || it == '!' || it == ',' || it == '\\' || it.isISOControl() || it == ' ' }

    // ---- the stored form --------------------------------------------------------------------------------------------------------------------------------------

    /** tolerant: anything that is not the stored form is no edits; an entry for an unknown key, an action with no code, or a text that is not valid is dropped */
    fun parse(text: String?): Store {
        if (text.isNullOrBlank()) return EMPTY
        return try {
            val root = Json.parseToJsonElement(text).jsonObject
            fun edits(obj: kotlinx.serialization.json.JsonObject): Map<String, Edit> {
                val out = LinkedHashMap<String, Edit>()
                for ((id, v) in obj) { try {
                    if (id !in IDS) continue
                    val o = v.jsonObject
                    val action = o["a"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.takeIf { codeOf(it) != null }
                    val t = o["t"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.takeIf { validText(it) }
                    val icon = if (t != null) null else o["i"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() && it.none { c -> c == '|' || c == '!' || c == ',' || c == '/' } }
                    val e = Edit(action, t, icon)
                    if (!e.isDefault()) out[id] = e } catch (_: Throwable) { }
                }
                return out
            }
            val letters = root["k"]?.jsonObject?.let { edits(it) }.orEmpty()
            val pages = LinkedHashMap<String, Map<String, Edit>>()
            for ((scope, obj) in root["p"]?.jsonObject.orEmpty()) if (scope in PAGE_SCOPES) runCatching { edits(obj.jsonObject) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { pages[scope] = it }
            if (letters.isEmpty() && pages.isEmpty()) EMPTY else Store(letters, pages)
        } catch (_: Throwable) { EMPTY }
    }

    /** null when nothing is stored (the preference is then removed) */
    fun render(store: Store): String? {
        if (store.isEmpty()) return null
        fun editsJson(obj: Map<String, Edit>) = buildJsonObject {
            for ((id, e) in obj.toSortedMap()) put(id, buildJsonObject {
                e.action?.let { put("a", JsonPrimitive(it)) }
                e.text?.let { put("t", JsonPrimitive(it)) }
                e.icon?.let { put("i", JsonPrimitive(it)) }
            })
        }
        return buildJsonObject {
            put("v", VERSION)
            put("k", editsJson(store.keys))
            if (store.pages.isNotEmpty()) put("p", buildJsonObject { for ((scope, m) in store.pages.toSortedMap()) put(scope, editsJson(m)) })
        }.toString()
    }
}
