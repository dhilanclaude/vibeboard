// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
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
    /** a key of the picture: [defaults] and [current] are popup specs (the text of an entry is [PopupEdits.shown]) */
    class MenuKey(
        val label: String, val x: Int, val y: Int, val w: Int, val h: Int, val defaults: List<String>, val current: List<String>,
        /** the hint label the key has now (null: none), and the one it has by default ("Select hint source"); both as the keyboard has them, before the global hint switches */
        val hint: String? = null, val defaultHint: String? = null,
    )

    /** the keys of one layout, in rows from top to bottom; [languages] are the enabled languages that use it */
    class MenuLayout(val name: String, val languages: String, val rows: List<List<MenuKey>>, val width: Int)

    /** whether [key] is a key of the picture: a key that types its own text (a letter, a digit, comma, period), not a function key or a spacer */
    fun listed(key: Key): Boolean {
        val label = key.label ?: return false
        return !key.isSpacer && key.iconName == null && label.isNotEmpty() && (key.code > helium314.keyboard.latin.common.Constants.CODE_SPACE || key.code == KeyCode.MULTIPLE_CODE_POINTS)
    }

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

    private fun rowsOf(ctx: Context, sv: helium314.keyboard.latin.settings.SettingsValues, subtype: RichInputMethodSubtype, width: Int, height: Int): List<List<MenuKey>> {
        val ei = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        val set = KeyboardLayoutSet.Builder(ctx, ei, sv).setKeyboardGeometry(width, height).setSubtype(subtype).build()
        val plain = set.getKeyboardUncached(KeyboardElement.ALPHABET, true).sortedKeys
        val live = set.getKeyboardUncached(KeyboardElement.ALPHABET, false).sortedKeys
        val seen = HashSet<String>()
        val keys = ArrayList<MenuKey>()
        for ((i, p) in plain.withIndex()) {
            val l = live.getOrNull(i) ?: continue
            if (!listed(p) || l.label != p.label || !seen.add(p.label!!)) continue
            keys.add(MenuKey(p.label!!, p.x, p.y, p.width, p.height, p.popupKeys.specs(), l.popupKeys.specs(), l.hintLabel, p.hintLabel))
        }
        return keys.groupBy { it.y }.toSortedMap().values.map { row -> row.sortedBy { it.x } }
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
     * [store] with the menu of [key] on [layout] set to [wanted] (the entries, in order) and the hint choice [hint] (null: Default, [PopupEdits.HINT_NONE]: none, else an entry):
     * an edit only when it differs from the default. A hint that is no longer an entry of the new menu is dropped (back to Default).
     */
    fun withMenu(store: PopupEdits.Store, layout: String, key: MenuKey, wanted: List<String>, hint: String? = store.edit(layout, key.label)?.hint): PopupEdits.Store =
        PopupEdits.with(store, layout, key.label, PopupEdits.diff(key.defaults, wanted, hint))

    /** whether hints are drawn at all (Preferences > Show hints) */
    fun hintsOn(): Boolean = Settings.getValues()?.mShowsHints ?: true
}
