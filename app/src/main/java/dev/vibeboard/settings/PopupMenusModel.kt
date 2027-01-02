// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.vibeboard.layout.FnKeys
import dev.vibeboard.layout.KeyOverrides
import dev.vibeboard.layout.PopupEdits
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.SubtypeSettings

/**
 * What the settings screen "Long-press menus" shows: for each layout of the enabled languages, its keys with their DEFAULT menu (the menu HeliBoard makes, before any
 * edit and without the own-letter entry: [PopupEdits.withPlain]) and their CURRENT menu (what the keyboard really has: the person's edit, or the own-letter entry
 * of the switch, or the default). Both are made from real keyboards, so every source and setting that decides a menu (popup key order, language, number row, symbols,
 * the Greek switch) is in them.
 */
object PopupMenusModel {
    /** the id of a tile of a function key that has no menu here: "fn:" and the function key's id */
    const val FN_PREFIX = "fn:"

    /** the function key [key] is on the STOCK letter keyboard (by the code it sends), null for any other key */
    fun fnId(key: Key): String? {
        if (key.isSpacer) return null
        return FnKeys.IDS.firstOrNull { FnKeys.defaultCode(it) == key.code }
    }

    /** what the tile of a function key reads (the letter keys read their label) */
    fun fnGlyph(id: String): String = when (id) {
        "shift" -> "⇧"
        "delete" -> "⌫"
        "symbol_alpha" -> "?123"
        "comma" -> ","
        "language_switch" -> "🌐"
        "emoji" -> "☺"
        "space" -> "␣"
        "period" -> "."
        "alpha" -> "abc"
        "symbol" -> "?123"
        "numpad" -> "123"
        "dpad" -> "✥"
        else -> "⏎"
    }

    /** a key of the picture: [defaults] and [current] are popup specs (the text of an entry is [PopupEdits.shown]) */
    class MenuKey(
        /** the key's name in the picture and in "Key layout": the letter the layout FILE has on it (so a key keeps its name when its letter is changed), or its label for the other keys */
        val id: String,
        /** what the key shows and types now: the letter after a "Key layout" change; the name that the long-press menu edits go by */
        val label: String, val x: Int, val y: Int, val w: Int, val h: Int, val defaults: List<String>, val current: List<String>,
        /** the hint label the key has now (null: none), and the one it has by default ("Select hint source"); both as the keyboard has them, before the global hint switches */
        val hint: String? = null, val defaultHint: String? = null,
        /** the name of the icon the key shows as its hint, when the hint is an icon (a special key chosen as the hint) */
        val hintIcon: String? = null,
        /** what the tile of the picture reads: [label], or the sign of the Enter key */
        val shown: String = label,
        /** the function key this is ([FnKeys.IDS]: shift, delete, symbol_alpha, comma, language_switch, emoji, space, period, action), null for a letter or digit key */
        val fn: String? = null,
    ) {
        /** a tile of a function key that has no long-press menu of its own to edit here (Shift, Backspace, the symbols key, language, emoji, space) */
        val fnOnly: Boolean get() = fn != null && id.startsWith(FN_PREFIX)
        /** set by [MenuLayout]: the key is on a page (symbols), where any printable character can be changed, not only letters */
        var onPage: Boolean = false
        /** a key of a page that comes from the functional row (comma, period, Enter): its character is not changed in this step (the menu is) */
        var locked: Boolean = false
        /** a key of the number row (digits on the letter pages and the symbols pages): its character is stored in the scope [KeyOverrides.PAGE_NUMBER_ROW], whatever page it is on */
        var numberRow: Boolean = false
        private fun editable(s: String): Int? = s.takeIf {
            it.codePointCount(0, it.length) == 1 && it.codePointAt(0).let { cp ->
                when { numberRow -> KeyOverrides.isPageChar(cp); onPage -> !locked && KeyOverrides.isPageChar(cp); else -> Character.isLetter(cp) }
            }
        }?.codePointAt(0)
        /** the code point of the letter (on a page: the character) this key has in the layout file, null for a key whose character cannot be changed */
        val originalLetter: Int? get() = editable(id)
        /** the code point of the letter (character) the key shows now */
        val letter: Int? get() = editable(label)
    }

    /**
     * the keys of one layout (or page), in rows from top to bottom; [languages] are the enabled languages that use it. [name] is the scope the edits are stored under: the layout's name,
     * or [KeyOverrides.PAGE_SYMBOLS] / [KeyOverrides.PAGE_MORE_SYMBOLS] for a page ([page]: its title); [languages] is empty for a page.
     */
    class MenuLayout(val name: String, val languages: String, val rows: List<List<MenuKey>>, val width: Int, val page: Boolean = false) {
        init { if (page) rows.forEach { r -> r.forEach { it.onPage = true } } }
        /** whether this page or layout shows the number row (its digits are one scope for every page: [KeyOverrides.PAGE_NUMBER_ROW]) */
        val hasNumberRow: Boolean get() = rows.any { r -> r.any { it.numberRow } }
        /** the scope of the function key edits of this page ([FnKeys.Store.editsOf]): the page's own, null for the letter pages */
        val fnScope: String? get() = if (page) name else null
        /** the scope the character of [key] is stored under */
        fun charScope(key: MenuKey): String = if (key.numberRow) KeyOverrides.PAGE_NUMBER_ROW else name
    }

    /** whether [key] is a key of the picture: a key that types its own text (a letter, a digit, comma, period), not a function key or a spacer */
    fun listed(key: Key): Boolean = keyId(key) != null

    /**
     * The name of [key] in the edits: its label for a key that types its own text (a letter, a digit, comma, period); [PopupEdits.ENTER] for the Enter key (the one function key
     * of the bottom row that HeliBoard lets carry a menu: shift keeps its caps lock entry in a menu of its own, backspace would lose its repeat, and the keys that switch
     * the layout (emoji, 123, numpad, language) act when they are pressed, before a long press could open anything); null for every other key
     */
    fun keyId(key: Key): String? {
        if (key.isSpacer) return null
        PopupEdits.functionalId(key.code)?.let { return it }
        val label = key.label ?: return null
        return label.takeIf { key.iconName == null && it.isNotEmpty() && (key.code > helium314.keyboard.latin.common.Constants.CODE_SPACE || key.code == KeyCode.MULTIPLE_CODE_POINTS) }
    }

    private fun hintIconOf(key: Key): String? = try {
        Key::class.java.getDeclaredField("mHintIconName").apply { isAccessible = true }.get(key) as String?
    } catch (_: Throwable) { null }

    /** null: the keyboard cannot be made here (the settings were never loaded: the keyboard has not been shown yet) */
    fun layouts(ctx: Context): List<MenuLayout>? {
        val sv = Settings.getValues() ?: return null
        val subtypes = try { SubtypeSettings.getEnabledSubtypes(true).map { RichInputMethodSubtype.get(it) } } catch (_: Throwable) { return null }
        val groups = LinkedHashMap<String, MutableList<RichInputMethodSubtype>>()
        for (s in subtypes) groups.getOrPut(s.mainLayoutName) { ArrayList() }.add(s)
        val width = ResourceUtils.getKeyboardWidth(ctx, sv)
        val height = ResourceUtils.getKeyboardHeight(ctx.resources, sv)
        val out = ArrayList<MenuLayout>()
        for ((name, list) in groups) {
            try { out.add(MenuLayout(name, list.joinToString(", ") { it.locale.getDisplayName(it.locale) }, rowsOf(ctx, sv, list.first(), width, height), width)) } catch (_: Throwable) { /* a layout that cannot be built is not offered */ }
        }
        return out
    }

    /** the pages other than the letters that can be edited, in the order of the page chooser: the symbols page and the shifted symbols page (of the first enabled language) */
    fun pages(ctx: Context): List<MenuLayout> {
        val sv = Settings.getValues() ?: return emptyList()
        val subtype = try { SubtypeSettings.getEnabledSubtypes(true).map { RichInputMethodSubtype.get(it) }.firstOrNull() } catch (_: Throwable) { null } ?: return emptyList()
        val width = ResourceUtils.getKeyboardWidth(ctx, sv)
        val height = ResourceUtils.getKeyboardHeight(ctx.resources, sv)
        val out = ArrayList<MenuLayout>()
        val defs = listOf(
            Triple(KeyOverrides.PAGE_SYMBOLS, KeyboardElement.SYMBOLS, InputType.TYPE_CLASS_TEXT),
            Triple(KeyOverrides.PAGE_MORE_SYMBOLS, KeyboardElement.SYMBOLS_SHIFTED, InputType.TYPE_CLASS_TEXT),
            Triple(KeyOverrides.PAGE_NUMPAD, KeyboardElement.NUMPAD, InputType.TYPE_CLASS_TEXT),
            Triple(KeyOverrides.PAGE_PHONE, KeyboardElement.PHONE, InputType.TYPE_CLASS_PHONE),
            Triple(KeyOverrides.PAGE_PHONE_SYMBOLS, KeyboardElement.PHONE_SYMBOLS, InputType.TYPE_CLASS_PHONE),
            Triple(KeyOverrides.PAGE_NUMBER, KeyboardElement.NUMBER, InputType.TYPE_CLASS_NUMBER),
        )
        for ((scope, element, inputType) in defs) {
            try { out.add(MenuLayout(scope, "", rowsOf(ctx, sv, subtype, width, height, element, inputType), width, page = true)) } catch (_: Throwable) { /* a page that cannot be built is not offered */ }
        }
        return out
    }

    private fun rowsOf(ctx: Context, sv: helium314.keyboard.latin.settings.SettingsValues, subtype: RichInputMethodSubtype, width: Int, height: Int, element: KeyboardElement = KeyboardElement.ALPHABET,
                       inputType: Int = InputType.TYPE_CLASS_TEXT): List<List<MenuKey>> {
        val ei = EditorInfo().apply { this.inputType = inputType }
        val set = KeyboardLayoutSet.Builder(ctx, ei, sv).setKeyboardGeometry(width, height).setSubtype(subtype).build()
        val onLetters = element == KeyboardElement.ALPHABET
        // three keyboards: the layout file's letters (the names of the keys), the letters as changed with the menus as HeliBoard makes them (the defaults an edit is applied to),
        // and the keyboard as it is
        val original = set.getKeyboardUncached(element, plain = false, original = true).sortedKeys
        val plain = set.getKeyboardUncached(element, true).sortedKeys
        val live = set.getKeyboardUncached(element, false).sortedKeys
        // the keys that a "Function keys" edit reaches (the same keyboard made with every function key edited): a key that only types a comma, a period or a digit is not one, whatever its code
        val reaches = FnKeys.reached(live, FnKeys.probe { set.getKeyboardUncached(element, false).sortedKeys })
        val seen = HashSet<String>()
        val keys = ArrayList<MenuKey>()
        for ((i, p) in plain.withIndex()) {
            val l = live.getOrNull(i) ?: continue
            val label = keyId(p)
            val fn = if (reaches.getOrNull(i) == true) fnId(p) else null // on every page: the page's own function keys (FnKeys scope of the page), only where an edit reaches the key
            if (label == null) {
                // a function key without a menu here (Shift, Backspace, ?123, language, emoji, space): a tile for its "Function keys" page only
                if (fn == null || !seen.add(FN_PREFIX + fn)) continue
                keys.add(MenuKey(FN_PREFIX + fn, FN_PREFIX + fn, p.x, p.y, p.width, p.height, emptyList(), emptyList(), null, null, null, fnGlyph(fn), fn))
                continue
            }
            val id = original.getOrNull(i)?.let { keyId(it) } ?: label
            // the live keyboard has the same key here, except that a function key made into another one (Function keys) is the stock key's slot: the menu of the stock key stays editable
            if ((keyId(l) != label && fn == null) || !seen.add(id)) continue
            val liveMenu = if (keyId(l) == label) l.popupKeys.specs() else p.popupKeys.specs()
            keys.add(MenuKey(id, label, p.x, p.y, p.width, p.height, p.popupKeys.specs(), liveMenu, l.hintLabel, p.hintLabel, hintIconOf(l), if (label == PopupEdits.ENTER) "⏎" else label, fn).also { it.locked = !onLetters && fn != null })
        }
        val rows = keys.groupBy { it.y }.toSortedMap().values.map { row -> row.sortedBy { it.x } }
        // the number row: the top row of the letter pages and of the symbols pages when it is ten digits (it comes from the number row layout, one scope for every page). Not on a layout that has
        // its digits as keys of its own (pcqwerty), and not on the number pages, whose digits are keys of their layout files
        val topRow = rows.firstOrNull()
        val hasRow = element == KeyboardElement.ALPHABET || element == KeyboardElement.SYMBOLS || element == KeyboardElement.SYMBOLS_SHIFTED
        if (hasRow && topRow != null && topRow.size == 10 && topRow.all { it.id.codePointCount(0, it.id.length) == 1 && Character.isDigit(it.id.codePointAt(0)) } && subtype.mainLayoutName != "pcqwerty")
            topRow.forEach { it.numberRow = true }
        return rows
    }

    private fun Array<helium314.keyboard.keyboard.internal.PopupKeySpec>?.specs(): List<String> = this?.map { it.mSpec }.orEmpty()

    /** the edits as stored (nothing stored: none) */
    fun readStore(ctx: Context): PopupEdits.Store =
        PopupEdits.parse(ctx.prefs().getString(PopupEdits.PREF, null))

    /** stores [store] (nothing to store: the preference is removed), tells the keyboard, and drops the keyboards that were made before */
    fun save(ctx: Context, store: PopupEdits.Store) {
        val raw = PopupEdits.render(store)
        val e = ctx.prefs().edit()
        if (raw == null) e.remove(PopupEdits.PREF) else e.putString(PopupEdits.PREF, raw)
        e.apply()
        PopupEdits.publish(raw)
        KeyboardLayoutSet.onKeyboardThemeChanged()
        helium314.keyboard.keyboard.KeyboardSwitcher.getInstance().reloadKeyboard()
    }

    /**
     * [store] with the menu of [key] on [layout] set to [wanted] (the entries, in order) and the hint choice [hint] (null: Default, [PopupEdits.HINT_NONE]: none, else an entry)
     * and the default entry [default] (null: the first one): an edit only when it differs from the default. A hint or default that is no longer an entry of the new menu is dropped.
     */
    fun withMenu(store: PopupEdits.Store, layout: String, key: MenuKey, wanted: List<String>, hint: String? = store.edit(layout, key.label)?.hint,
                 default: String? = store.edit(layout, key.label)?.default): PopupEdits.Store =
        PopupEdits.with(store, layout, key.label, PopupEdits.diff(key.defaults, wanted, hint, default))

    // ---- "Key layout": the letters ---------------------------------------------------------------------------------------------------------------------------

    /** the changed letters as stored (nothing stored: none) */
    fun readOverrides(ctx: Context): KeyOverrides.Store = KeyOverrides.parse(ctx.prefs().getString(KeyOverrides.PREF, null))

    /** stores [store] (nothing to store: the preference is removed), tells the keyboard and drops the keyboards that were made before */
    fun saveOverrides(ctx: Context, store: KeyOverrides.Store) {
        val raw = KeyOverrides.render(store)
        val e = ctx.prefs().edit()
        if (raw == null) e.remove(KeyOverrides.PREF) else e.putString(KeyOverrides.PREF, raw)
        e.apply()
        KeyOverrides.publish(raw)
        KeyboardLayoutSet.onKeyboardThemeChanged()
        helium314.keyboard.keyboard.KeyboardSwitcher.getInstance().reloadKeyboard()
    }

    // ---- "Function keys" ---------------------------------------------------------------------------------------------------------------------------------------

    /** the function key edits as stored (nothing stored: none) */
    fun readFn(ctx: Context): FnKeys.Store = FnKeys.parse(ctx.prefs().getString(FnKeys.PREF, null))

    /** stores [store] (nothing to store: the preference is removed), tells the keyboard and drops the keyboards that were made before */
    fun saveFn(ctx: Context, store: FnKeys.Store) {
        val raw = FnKeys.render(store)
        val e = ctx.prefs().edit()
        if (raw == null) e.remove(FnKeys.PREF) else e.putString(FnKeys.PREF, raw)
        e.apply()
        FnKeys.publish(raw)
        KeyboardLayoutSet.onKeyboardThemeChanged()
        helium314.keyboard.keyboard.KeyboardSwitcher.getInstance().reloadKeyboard()
    }

    /** the function keys that the letter keyboard of [layout] has (their ids) */
    fun presentFn(layout: MenuLayout): List<String> = layout.rows.flatten().mapNotNull { it.fn }.distinct()

    /** what [store] would take away from [layout]'s letter keyboard that it has now (empty: allowed); see [FnKeys.introduced] */
    fun fnRefusal(layout: MenuLayout, store: FnKeys.Store): Set<FnKeys.Need> = FnKeys.introducedOn(presentFn(layout), store.editsOf(layout.fnScope))

    /** what every letter key of [layout] shows now: the letter of the layout file -> the letter shown (the identity for a key that is not changed) */
    fun shownLetters(layout: MenuLayout, scope: String = layout.name): Map<Int, Int> =
        layout.rows.flatten().filter { layout.charScope(it) == scope }.mapNotNull { k -> k.originalLetter?.let { o -> o to (k.letter ?: o) } }.toMap()

    /**
     * The key [key] of [layout] made to show and type [newLetter] (a lower-case letter; the letter it has in the layout file resets the key): the change to store, and what it
     * does to the letters (see [KeyOverrides.Change]: another key that has [newLetter] takes this key's letter, otherwise this key's letter is gone from the keyboard).
     */
    fun changeLetter(store: KeyOverrides.Store, layout: MenuLayout, key: MenuKey, newLetter: Int): KeyOverrides.Change? {
        val o = key.originalLetter ?: return null
        val scope = layout.charScope(key)
        return KeyOverrides.set(store, scope, o, newLetter, shownLetters(layout, scope))
    }

    /** whether hints are drawn at all (Preferences > Show hints) */
    fun hintsOn(): Boolean = Settings.getValues()?.mShowsHints ?: true
}
