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

    /** the function keys, named by the label that functional_keys.json gives them (Enter is "action") */
    val IDS: List<String> = listOf("shift", "delete", "symbol_alpha", "comma", "language_switch", "emoji", "space", "period", "action")

    /** the code a function key sends when it is not changed */
    fun defaultCode(id: String): Int? = when (id) {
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

    class Store(val keys: Map<String, Edit>) {
        fun isEmpty() = keys.isEmpty()
        fun edit(id: String): Edit? = keys[id]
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
        if (store.isEmpty() || introduced(IDS, store).isNotEmpty()) return NO_CELLS
        val other = dev.vibeboard.collect.Keys.OTHER
        val occupant = HashMap<Int, Int>() // cell code -> the statistics code of the key that stands there now
        val slots = IDS.filter { cellCode(it) != other }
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

    /** the codes the function keys [present] on the letter keyboard send with [store] applied */
    fun codes(present: Collection<String>, store: Store): List<Int> = present.mapNotNull { id -> store.edit(id)?.action?.let { codeOf(it) } ?: defaultCode(id) }

    /** what the letter keyboard lacks, with the function keys [present] (their ids) made as [store] says */
    fun violations(present: Collection<String>, store: Store): Set<Need> {
        val c = codes(present, store)
        val out = LinkedHashSet<Need>()
        if (c.none { it == KeyCode.SYMBOL_ALPHA || it == KeyCode.SYMBOL }) out += Need.SYMBOLS
        if (c.none { it == Constants.CODE_ENTER }) out += Need.ENTER
        if (c.none { it == KeyCode.DELETE }) out += Need.BACKSPACE
        if (c.none { it == Constants.CODE_SPACE }) out += Need.SPACE
        return out
    }

    /** what [store] takes away that the layout has: the needs that are met without edits and not with them (empty: the edits are allowed) */
    fun introduced(present: Collection<String>, store: Store): Set<Need> = violations(present, store) - violations(present, EMPTY)

    // ---- applying ---------------------------------------------------------------------------------------------------------------------------------------------

    /** the function key a parsed key of the functional rows is (its id), null for any other key */
    fun idOf(k: KeyData): String? = when {
        k.type == KeyType.PLACEHOLDER -> null
        k.label in IDS -> k.label
        k.code == KeyCode.SYMBOL_ALPHA -> "symbol_alpha" // the swiftkey functional row gives the key the label 123 or abc and the code
        else -> null
    }
    // (a layout that brings its own comma and period, a two-key bottom row, replaces the functional ones: they are not edited there, and the email and web address keys that stand in for the
    // comma are never touched)

    /** the keys [apply] made in this parse, with the slot (function key id) they stand in: the width settings of the bottom row follow the slot, not the label the key got */
    private val slots = ThreadLocal<java.util.IdentityHashMap<KeyData, String>>()

    /** the slot a key that [apply] made stands in, null for any other key (the callers then go by the key's own label as before) */
    @JvmStatic fun slotOf(k: KeyData): String? = slots.get()?.get(k)

    /** the functional rows [rows] of a letter page with the edits applied, in place; nothing happens for other pages, while nothing is stored, and when the edits would break an invariant */
    @JvmStatic fun apply(params: KeyboardParams, rows: MutableList<MutableList<KeyData>>) {
        val store = if (off.get() == true) EMPTY else parsed
        if (store.isEmpty() || !params.mId.element.isAlphabet) return
        val present = rows.flatten().mapNotNull { idOf(it) }
        if (introduced(present, store).isNotEmpty()) return
        val slotMap = java.util.IdentityHashMap<KeyData, String>()
        for (row in rows) for (i in row.indices) {
            val k = row[i]
            val id = idOf(k) ?: continue
            val e = store.edit(id)?.takeUnless { it.isDefault() } ?: continue
            val m = made(params, k, id, e)
            if (m !== k) { row[i] = m; slotMap[m] = id }
        }
        slots.set(slotMap)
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
    fun with(store: Store, id: String, edit: Edit?): Store {
        val m = LinkedHashMap(store.keys)
        if (edit == null || edit.isDefault()) m.remove(id) else m[id] = edit
        return Store(m)
    }

    /** whether [text] can be what a key shows: one to [MAX_TEXT] characters, none of them a character the key syntax reads (| ! ,) or a control character */
    fun validText(text: String): Boolean =
        text.isNotEmpty() && text.codePointCount(0, text.length) <= MAX_TEXT && text.none { it == '|' || it == '!' || it == ',' || it == '\\' || it.isISOControl() || it == ' ' }

    // ---- the stored form --------------------------------------------------------------------------------------------------------------------------------------

    /** tolerant: anything that is not the stored form is no edits; an entry for an unknown key, an action with no code, or a text that is not valid is dropped */
    fun parse(text: String?): Store {
        if (text.isNullOrBlank()) return EMPTY
        return try {
            val root = Json.parseToJsonElement(text).jsonObject
            val out = LinkedHashMap<String, Edit>()
            for ((id, v) in root["k"]?.jsonObject ?: return EMPTY) {
                if (id !in IDS) continue
                val o = v.jsonObject
                val action = o["a"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.takeIf { codeOf(it) != null }
                val t = o["t"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.takeIf { validText(it) }
                val icon = if (t != null) null else o["i"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() && it.none { c -> c == '|' || c == '!' || c == ',' || c == '/' } }
                val e = Edit(action, t, icon)
                if (!e.isDefault()) out[id] = e
            }
            if (out.isEmpty()) EMPTY else Store(out)
        } catch (_: Throwable) { EMPTY }
    }

    /** null when nothing is stored (the preference is then removed) */
    fun render(store: Store): String? {
        if (store.isEmpty()) return null
        return buildJsonObject {
            put("v", VERSION)
            put("k", buildJsonObject {
                for ((id, e) in store.keys.toSortedMap()) put(id, buildJsonObject {
                    e.action?.let { put("a", JsonPrimitive(it)) }
                    e.text?.let { put("t", JsonPrimitive(it)) }
                    e.icon?.let { put("i", JsonPrimitive(it)) }
                })
            })
        }.toString()
    }
}
