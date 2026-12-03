// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import android.content.Context
import androidx.annotation.StringRes
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.getCodeForToolbarKey
import helium314.keyboard.latin.utils.getStringResourceOrName
import helium314.keyboard.latin.utils.isVibeboardPinned

/**
 * The functional keys that HeliBoard's popup and layout syntax can put into a long-press menu, for "Add special key..." on the Long-press menus screen. Each one is
 * inserted in the exact form HeliBoard makes of the same label in a layout (KeyLabel.keyLabelToActualLabel): `!icon/NAME|!code/CODE` (the toolbar keys, whose code is
 * the one the toolbar uses, also a code the person customized), a text label with its code for the modifier keys, so a special entry is handled by the same popup path
 * as the built-in "settings", "clipboard" and "emoji" entries of the comma key. The toolbar keys of the clipboard view only (clear history, close history), the
 * background gathering key and Vibeboard's own pinned strip keys are not offered: they do nothing from a long-press menu of a letter.
 */
object SpecialKeys {
    /** [spec] is the popup spec to store; [icon] the name of the icon (null: the entry is shown by its text label), [toolbar] the toolbar key it is, if any, else [title] names it */
    class Special(val id: String, val spec: String, val icon: String?, val toolbar: ToolbarKey?, @StringRes val title: Int?, val label: String?) {
        /** the name the person reads */
        fun name(ctx: Context): String = toolbar?.let { it.name.lowercase().getStringResourceOrName("", ctx) } ?: title?.let { ctx.getString(it) } ?: label ?: id
    }

    private val notOffered = setOf(ToolbarKey.BACKGROUND_GATHERING, ToolbarKey.CLEAR_CLIPBOARD, ToolbarKey.CLOSE_HISTORY)

    /**
     * A function key that is NOT offered, with the reason the list tells the person (shown grayed under "Cannot be a menu entry"). Tried on a device (p3-specialall,
     * a long press on a letter key whose menu held only that entry): Shift, Caps lock and the combined ?123/abc key act while the key is pressed and when it is released
     * (a state that follows the finger: hold, chord, double tap), and a menu entry only gets the one tap on release, so they do nothing there; ?123 and abc are offered
     * as the two separate entries "Symbols" and "Letters" (one tap each, they switch the page).
     */
    class Unavailable(val id: String, @StringRes val title: Int?, val toolbar: ToolbarKey?, @StringRes val reason: Int) {
        fun name(ctx: Context): String = toolbar?.let { it.name.lowercase().getStringResourceOrName("", ctx) } ?: title?.let { ctx.getString(it) } ?: id
    }

    fun unavailable(): List<Unavailable> = listOf(
        Unavailable("shift", R.string.vb_special_shift, null, R.string.vb_special_no_press),
        Unavailable("caps_lock", R.string.vb_special_caps_lock, null, R.string.vb_special_no_press),
        Unavailable("symbol_alpha", R.string.vb_special_symbol_alpha, null, R.string.vb_special_no_symbol_alpha),
        Unavailable("clear_clipboard", null, ToolbarKey.CLEAR_CLIPBOARD, R.string.vb_special_no_clipboard_view),
        Unavailable("close_history", null, ToolbarKey.CLOSE_HISTORY, R.string.vb_special_no_clipboard_view),
    )

    /** the toolbar keys that can be offered */
    val toolbarKeys: List<ToolbarKey> get() = ToolbarKey.entries.filter { it !in notOffered && !it.isVibeboardPinned }

    /** `!icon/undo|!code/-10011`: what KeyLabel makes of the toolbar label "undo" */
    fun toolbarSpec(key: ToolbarKey): String = "${KeyboardIconsSet.PREFIX_ICON}${key.name.lowercase()}|!code/${getCodeForToolbarKey(key)}"

    /** the other functional keys of the label syntax, with the codes of KeyCode (no settings are read) */
    private val others: List<Special> = listOf(
        // the page switches and the keys of the bottom row (each worked from a menu entry on a device): one tap on release is all they need
        Special("symbols", "?123|!code/${KeyCode.SYMBOL}", null, null, R.string.vb_special_symbols, "?123"),
        Special("letters", "abc|!code/${KeyCode.ALPHA}", null, null, R.string.vb_special_letters, "abc"),
        Special("enter", "!icon/enter_key|!code/${Constants.CODE_ENTER}", "enter_key", null, R.string.vb_special_enter, null),
        Special("space", "!icon/space_key_for_number_layout|!code/${Constants.CODE_SPACE}", "space_key_for_number_layout", null, R.string.vb_special_space, null),
        Special("language_switch", "!icon/language_switch_key|!code/key_language_switch", "language_switch_key", null, R.string.vb_special_language_switch, null),
        Special("emoji_search", "!icon/search_key|!code/key_emoji_search", "search_key", null, R.string.vb_special_emoji_search, null),
        Special("delete", "!icon/delete_key|!code/key_delete", "delete_key", null, R.string.vb_special_delete, null),
        Special("tab", "!icon/tab_key|!code/${KeyCode.TAB}", "tab_key", null, R.string.vb_special_tab, null),
        Special("escape", "ESC|!code/${KeyCode.ESCAPE}", null, null, R.string.vb_special_escape, "ESC"),
        Special("ctrl", "CTRL|!code/${KeyCode.CTRL}", null, null, R.string.vb_special_ctrl, "CTRL"),
        Special("alt", "ALT|!code/${KeyCode.ALT}", null, null, R.string.vb_special_alt, "ALT"),
        Special("fn", "FN|!code/${KeyCode.FN}", null, null, R.string.vb_special_fn, "FN"),
        Special("meta", "META|!code/${KeyCode.META}", null, null, R.string.vb_special_meta, "META"),
        Special("timestamp", "⌚|!code/${KeyCode.TIMESTAMP}", null, null, R.string.vb_special_timestamp, "⌚"),
        Special("zwnj", "!icon/zwnj_key|‌", "zwnj_key", null, R.string.vb_special_zwnj, null),
    )

    /** every offered special key: the toolbar keys (settings, clipboard, emoji, voice, undo, ...) first, then the others */
    fun all(): List<Special> =
        toolbarKeys.map { Special(it.name.lowercase(), toolbarSpec(it), it.name, it, null, null) } + others
}
