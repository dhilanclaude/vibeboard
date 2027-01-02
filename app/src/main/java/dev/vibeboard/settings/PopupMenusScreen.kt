// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import dev.vibeboard.layout.FnKeys
import dev.vibeboard.layout.KeyOverrides
import dev.vibeboard.layout.PopupEdits
import dev.vibeboard.layout.SpecialKeys
import helium314.keyboard.keyboard.internal.KeySpecParser
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.ConditionalRow
import helium314.keyboard.settings.RowIf
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.TextInputDialog
import helium314.keyboard.settings.dialogs.ThreeButtonAlertDialog
import helium314.keyboard.settings.painterResourceCompat
import helium314.keyboard.settings.rowIf

/**
 * The settings about hints that this screen hosts (they were on Preferences: one home, keys unchanged): "Show functional hints" (the "..." and the hint labels on functional keys
 * that open a menu) and "Show hints on number row"; the row that needs "Show key hints" and the number row is grayed with the reason while they are off.
 * The settings search derives the route of both from this list ([VbSearch.rowsOf]).
 */
fun popupHintRows(context: android.content.Context): List<Any> {
    val prefs = context.prefs()
    val hints = prefs.getBoolean(Settings.PREF_SHOW_HINTS, Defaults.PREF_SHOW_HINTS)
    val numberRow = prefs.getBoolean(Settings.PREF_SHOW_NUMBER_ROW, Defaults.PREF_SHOW_NUMBER_ROW)
    return listOf(
        Settings.PREF_SHOW_POPUP_HINTS,
        rowIf(hints && numberRow, Settings.PREF_SHOW_NUMBER_ROW_HINTS, if (hints) Settings.PREF_SHOW_NUMBER_ROW else Settings.PREF_SHOW_HINTS),
    )
}

/**
 * The special key that an icon entry is: the one added from the list (same spec), or a built-in entry of the comma key and others, whose icon names are the key's name with
 * "_normal" or "_action" and "_key" added (clipboard_normal_key, emoji_normal_key, settings_key, language_switch_key, start_onehanded_mode_key).
 */
private fun specialOf(spec: String): SpecialKeys.Special? {
    val all = SpecialKeys.all()
    all.firstOrNull { it.spec == spec }?.let { return it }
    val base = (KeySpecParser.getIconName(spec) ?: return null).removeSuffix("_key").removeSuffix("_normal").removeSuffix("_action")
    return all.firstOrNull { it.toolbar?.name?.lowercase() == base || it.icon?.removeSuffix("_key") == base || (base == "start_onehanded_mode" && it.toolbar == helium314.keyboard.latin.utils.ToolbarKey.ONE_HANDED) }
}

/** what the person reads for a menu entry: the text of a text entry; the name of the special key for an icon entry (the icon's own name when it is none of them) */
private fun entryName(ctx: android.content.Context, spec: String): String {
    val icon = KeySpecParser.getIconName(spec) ?: return PopupEdits.shown(spec)
    return specialOf(spec)?.name(ctx) ?: icon.removeSuffix("_key").replace('_', ' ')
}

/** the icon to draw for an icon entry: its own when the icon set has it, else that of the special key it is */
private fun entryIcon(spec: String): String? {
    val icon = KeySpecParser.getIconName(spec) ?: return null
    return if (KeyboardIconsSet.instance.iconIds[icon.lowercase()] != null) icon else specialOf(spec)?.icon ?: icon
}

@Composable
private fun TinyIcon(name: String?, size: Dp, tint: Color) {
    val id = KeyboardIconsSet.instance.iconIds[name?.lowercase()]
    if (id != null) Icon(painterResourceCompat(id), null, Modifier.size(size), tint = tint) else Spacer(Modifier.size(size))
}

/**
 * "Long-press menus" (Preferences): pick any key of a letter layout, see its long-press menu, add entries (any text, also several characters), remove them, move them,
 * and reset the key or the whole layout to the default. The menus are the keyboard's own ([PopupMenusModel], [PopupEdits]); a key that is not changed is not stored.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PopupMenusScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    // the page, layout, selected key and the open dialogs are saved (plain values), so that a rotation does not end the editing session; the text typed into a dialog is saved by the dialog
    var layoutIndex by rememberSaveable { mutableIntStateOf(0) }
    var pageIndex by rememberSaveable { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var changingLetter by rememberSaveable { mutableStateOf(false) }
    var pendingLetter by remember { mutableStateOf<KeyOverrides.Change?>(null) }
    var pickSpecial by rememberSaveable { mutableStateOf(false) }
    var resetAll by rememberSaveable { mutableStateOf(false) }
    var fnAction by rememberSaveable { mutableStateOf(false) }
    var fnText by rememberSaveable { mutableStateOf(false) }
    var fnIcon by rememberSaveable { mutableStateOf(false) }
    var fnRefused by remember { mutableStateOf<Set<FnKeys.Need>?>(null) }
    val layouts = remember(version) { PopupMenusModel.layouts(ctx) }
    val store = remember(version) { PopupMenusModel.readStore(ctx) }
    val overrides = remember(version) { PopupMenusModel.readOverrides(ctx) }
    val fnStore = remember(version) { PopupMenusModel.readFn(ctx) }

    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_popups_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(innerPadding).padding(bottom = 16.dp)) {
                Text(stringResource(R.string.vb_popups_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                if (layouts.isNullOrEmpty()) {
                    Text(stringResource(R.string.vb_popups_no_keyboard), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                    PopupHintSection(ctx)   // the hint settings live on this screen and do not need a keyboard: they stay when its layouts cannot be read yet
                    return@Column
                }
                val letterLayout = layouts[layoutIndex.coerceIn(0, layouts.size - 1)]
                // the page: the letters of a layout (below), the symbols page, the shifted symbols page (the keys of the pages other than the letters, and their menus)
                val pages = remember(version) { PopupMenusModel.pages(ctx) }
                val pageLayout = if (pageIndex > 0) pages.getOrNull(pageIndex - 1) else null
                val layout = pageLayout ?: letterLayout
                if (pages.isNotEmpty()) {
                    Text(stringResource(R.string.vb_pages_title), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleSmall)
                    FlowRow(Modifier.padding(horizontal = 8.dp)) {
                        val names = listOf(R.string.vb_pages_letters) + pages.map { pageTitle(it.name) }
                        for ((i, n) in names.withIndex()) {
                            val shown = stringResource(n)
                            TextButton(onClick = { pageIndex = i; selected = null }, modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.vb_pages_button, shown) }) {
                                Text(shown, fontWeight = if ((pageLayout == null && i == 0) || (pageLayout != null && i == pageIndex)) androidx.compose.ui.text.font.FontWeight.Bold else null)
                            }
                        }
                    }
                }
                if (pageLayout != null) {
                    Text(stringResource(R.string.vb_pages_note), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                } else if (layouts.size > 1) {
                    Text(stringResource(R.string.vb_popups_pick_layout), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleSmall)
                    FlowRow(Modifier.padding(horizontal = 8.dp)) {
                        for ((i, l) in layouts.withIndex())
                            TextButton(onClick = { layoutIndex = i; selected = null }) {
                                Text(stringResource(R.string.vb_popups_layout_choice, l.name, l.languages), fontWeight = if (l === layout) androidx.compose.ui.text.font.FontWeight.Bold else null)
                            }
                    }
                } else {
                    Text(stringResource(R.string.vb_popups_layout_single, layout.name, layout.languages), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleSmall)
                }
                if (pageLayout == null) Text(stringResource(R.string.vb_popups_layout_note), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                KeyPicture(layout, store, fnStore, selected) { selected = it }
                val key = layout.rows.flatten().firstOrNull { it.id == selected }
                val tint = MaterialTheme.colorScheme.onSurface
                if (key == null) {
                    Text(stringResource(R.string.vb_popups_pick_key), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                } else {
                    val edited = store.edit(layout.name, key.label) != null
                    val menu = key.current
                    fun change(wanted: List<String>) {
                        PopupMenusModel.save(ctx, PopupMenusModel.withMenu(store, layout.name, key, wanted))
                        version++
                    }
                    // "Function keys": what Shift, Backspace, ?123, language, emoji, comma, period, space and Enter DO and SHOW (never leaves the keyboard without symbols, Enter, Backspace or a space bar)
                    val fn = key.fn
                    if (fn != null) {
                        val fnEdit = fnStore.editOn(layout.fnScope, fn)
                        fun saveFn(e: FnKeys.Edit?) {
                            val next = FnKeys.withOn(fnStore, layout.fnScope, fn, e)
                            val need = PopupMenusModel.fnRefusal(layout, next)
                            if (need.isNotEmpty()) fnRefused = need else { PopupMenusModel.saveFn(ctx, next); version++ }
                        }
                        val fnName = fnName(ctx, fn)
                        Text(stringResource(R.string.vb_fn_title, fnName), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.vb_fn_action_line, fnEdit?.action?.let { fnActionName(ctx, it) } ?: stringResource(R.string.vb_fn_action_default)), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            when {
                                fnEdit?.text != null -> stringResource(R.string.vb_fn_label_text, fnEdit.text)
                                fnEdit?.icon != null -> stringResource(R.string.vb_fn_label_icon, fnEdit.icon.removeSuffix("_key").replace('_', ' '))
                                else -> stringResource(R.string.vb_fn_label_default)
                            }, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
                        FlowRow(Modifier.padding(horizontal = 8.dp)) {
                            TextButton(onClick = { fnAction = true }) { Text(stringResource(R.string.vb_fn_change_action)) }
                            TextButton(enabled = fnEdit?.action != null, onClick = { saveFn(fnEdit?.copy(action = null)) }) { Text(stringResource(R.string.vb_fn_reset_action)) }
                            TextButton(onClick = { fnText = true }) { Text(stringResource(R.string.vb_fn_text)) }
                            TextButton(onClick = { fnIcon = true }) { Text(stringResource(R.string.vb_fn_icon)) }
                            TextButton(enabled = fnEdit?.text != null || fnEdit?.icon != null, onClick = { saveFn(fnEdit?.copy(text = null, icon = null)) }) { Text(stringResource(R.string.vb_fn_reset_label)) }
                        }
                        Text(stringResource(R.string.vb_fn_note), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                        if (fnAction) FnActionDialog(fn, fnEdit?.action, tint, onDismiss = { fnAction = false }) { a -> saveFn((fnEdit ?: FnKeys.Edit()).copy(action = a)) }
                        if (fnText) TextInputDialog(
                            onDismissRequest = { fnText = false },
                            onConfirmed = { text -> saveFn((fnEdit ?: FnKeys.Edit()).copy(text = text, icon = null)) },
                            title = { Text(stringResource(R.string.vb_fn_text_dialog_title, fnName)) },
                            description = { Text(stringResource(R.string.vb_fn_text_dialog_desc)) },
                            textInputLabel = { Text(stringResource(R.string.vb_fn_text_dialog_hint)) },
                            checkTextValid = { FnKeys.validText(it) },
                        )
                        if (fnIcon) FnIconDialog(fnName, tint, onDismiss = { fnIcon = false }) { name -> saveFn((fnEdit ?: FnKeys.Edit()).copy(icon = name, text = null)) }
                        fnRefused?.let { need ->
                            val what = need.joinToString(", ") { ctx.getString(fnNeedName(it)) }
                            ThreeButtonAlertDialog(
                                onDismissRequest = { fnRefused = null },
                                cancelButtonText = stringResource(R.string.dialog_close),
                                confirmButtonText = null,
                                onConfirmed = { },
                                title = { Text(stringResource(R.string.vb_fn_refuse_title)) },
                                content = { Text(stringResource(R.string.vb_fn_refuse_text, what)) },
                            )
                        }
                    }
                    if (!key.fnOnly) {
                    // "Key layout": the letter of a letter key (label and output change together; what was learned about the key's place stays with the place)
                    val original = key.originalLetter
                    val anyChar = layout.page || key.numberRow // any printable character (a page's key, a digit of the number row), not only a letter
                    if (original != null) {
                        val now = key.letter ?: original
                        val changedKey = now != original
                        fun applyLetter(newLetter: Int) {
                            val ch = PopupMenusModel.changeLetter(overrides, layout, key, newLetter) ?: return
                            val gone = ch.removed
                            if (!anyChar && gone != null && gone in PopupMenusModel.shownLetters(layout).keys) pendingLetter = ch // a letter of the layout is on no key any more: ask first
                            else { PopupMenusModel.saveOverrides(ctx, ch.store); version++ }
                        }
                        Text(stringResource(R.string.vb_keyl_title), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (changedKey) stringResource(R.string.vb_keyl_changed, String(Character.toChars(now)), String(Character.toChars(original)))
                            else stringResource(R.string.vb_keyl_default, String(Character.toChars(now))),
                            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                        FlowRow(Modifier.padding(horizontal = 8.dp)) {
                            TextButton(onClick = { changingLetter = true }) { Text(stringResource(R.string.vb_keyl_change)) }
                            TextButton(enabled = changedKey, onClick = { applyLetter(original) }) { Text(stringResource(R.string.vb_keyl_reset)) }
                        }
                        Text(stringResource(if (key.numberRow) R.string.vb_keyl_note_numbers else if (layout.page) R.string.vb_keyl_note_page else R.string.vb_keyl_note), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                        if (changingLetter) TextInputDialog(
                            onDismissRequest = { changingLetter = false },
                            onConfirmed = { text -> applyLetter(if (anyChar) text.codePointAt(0) else Character.toLowerCase(text.codePointAt(0))) },
                            title = { Text(stringResource(R.string.vb_keyl_dialog_title, key.shown)) },
                            description = { Text(stringResource(if (anyChar) R.string.vb_keyl_dialog_desc_page else R.string.vb_keyl_dialog_desc)) },
                            textInputLabel = { Text(stringResource(R.string.vb_keyl_dialog_hint)) },
                            checkTextValid = { it.isNotEmpty() && it.codePointCount(0, it.length) == 1 && (if (anyChar) KeyOverrides.isPageChar(it.codePointAt(0)) else Character.isLetter(it.codePointAt(0))) },
                        )
                    }
                    Text(stringResource(R.string.vb_popups_key_menu, key.shown), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(if (edited) R.string.vb_popups_edited_menu else R.string.vb_popups_default_menu), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    if (menu.isEmpty()) Text(stringResource(R.string.vb_popups_empty), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                    for ((i, spec) in menu.withIndex()) {
                        val shown = PopupEdits.shown(spec)
                        val icon = entryIcon(spec)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", Modifier.widthIn(min = 28.dp), style = MaterialTheme.typography.bodyMedium)
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                if (icon != null) { TinyIcon(icon, 24.dp, tint); Spacer(Modifier.size(8.dp)) }
                                Text(entryName(ctx, spec), style = MaterialTheme.typography.titleMedium)
                            }
                            TextButton(enabled = i > 0, onClick = { change(menu.toMutableList().also { it.add(i - 1, it.removeAt(i)) }) },
                                modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.vb_popups_up, shown) }) { Text("↑") }
                            TextButton(enabled = i < menu.size - 1, onClick = { change(menu.toMutableList().also { it.add(i + 1, it.removeAt(i)) }) },
                                modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.vb_popups_down, shown) }) { Text("↓") }
                            TextButton(onClick = { change(menu.filterIndexed { j, _ -> j != i }) },
                                modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.vb_popups_remove, shown) }) { Text("✕") }
                        }
                    }
                    // "Default entry": the one under the finger when the menu opens: the first (the others around it), or any entry (the menu then goes from left to right)
                    if (menu.size > 1) {
                        val chosen = store.edit(layout.name, key.label)?.default?.takeIf { it in menu }
                        fun setDefault(d: String?) { PopupMenusModel.save(ctx, PopupMenusModel.withMenu(store, layout.name, key, menu, default = d)); version++ }
                        Text(stringResource(R.string.vb_popups_default_title), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleSmall)
                        FlowRow(Modifier.padding(horizontal = 8.dp)) {
                            for ((value, text) in listOf<Pair<String?, String>>(null to stringResource(R.string.vb_popups_default_first)) + menu.map { it to entryName(ctx, it) }) {
                                val desc = stringResource(R.string.vb_popups_default_button, text)
                                TextButton(onClick = { setDefault(value) }, modifier = Modifier.semantics { contentDescription = desc }) {
                                    Text(if (chosen == value) "✓ $text" else text, fontWeight = if (chosen == value) androidx.compose.ui.text.font.FontWeight.Bold else null)
                                }
                            }
                        }
                        Text(stringResource(R.string.vb_popups_default_note), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    // "Hint shown on the key": Default (what "Select hint source" gives), None, or one entry of this menu
                    val choice = store.edit(layout.name, key.label)?.let { PopupEdits.hintChoice(it, menu.toTypedArray()) }
                    fun setHint(h: String?) { PopupMenusModel.save(ctx, PopupMenusModel.withMenu(store, layout.name, key, menu, h)); version++ }
                    Text(stringResource(R.string.vb_popups_hint_title), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleSmall)
                    FlowRow(Modifier.padding(horizontal = 8.dp)) {
                        val defaultShown = key.defaultHint ?: stringResource(R.string.vb_popups_hint_nothing)
                        val choices = listOf<Pair<String?, String>>(null to stringResource(R.string.vb_popups_hint_default, defaultShown), PopupEdits.HINT_NONE to stringResource(R.string.vb_popups_hint_none)) +
                            menu.map { it to entryName(ctx, it) }
                        for ((value, text) in choices) {
                            val desc = stringResource(R.string.vb_popups_hint_button, text)
                            TextButton(onClick = { setHint(value) }, modifier = Modifier.semantics { contentDescription = desc }) {
                                Text(if (choice == value) "✓ $text" else text, fontWeight = if (choice == value) androidx.compose.ui.text.font.FontWeight.Bold else null)
                            }
                        }
                    }
                    Text(stringResource(R.string.vb_popups_hint_note), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    if (!PopupMenusModel.hintsOn()) Text(stringResource(R.string.vb_popups_hint_off), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                    FlowRow(Modifier.padding(horizontal = 8.dp)) {
                        TextButton(onClick = { adding = true }) { Text(stringResource(R.string.vb_popups_add)) }
                        TextButton(enabled = edited, onClick = { PopupMenusModel.save(ctx, PopupEdits.with(store, layout.name, key.label, null)); version++ }) {
                            Text(stringResource(R.string.vb_popups_reset_key))
                        }
                    }
                    if (adding) TextInputDialog(
                        onDismissRequest = { adding = false },
                        onConfirmed = { text -> change(menu + PopupEdits.literal(text)) },
                        title = { Text(stringResource(R.string.vb_popups_add_title, key.shown)) },
                        description = { Text(stringResource(R.string.vb_popups_add_desc)) },
                        textInputLabel = { Text(stringResource(R.string.vb_popups_add_hint)) },
                        neutralButtonText = stringResource(R.string.vb_popups_add_special),
                        onNeutral = { pickSpecial = true },
                        checkTextValid = { PopupEdits.valid(it) && PopupEdits.literal(it) !in menu },
                    )
                    if (pickSpecial) SpecialKeyDialog(menu, tint, onDismiss = { pickSpecial = false }) { spec -> change(menu + spec) }
                    } // !key.fnOnly
                }
                pendingLetter?.let { ch ->
                    val gone = ch.removed?.let { String(Character.toChars(it)) } ?: ""
                    ConfirmationDialog(
                        onDismissRequest = { pendingLetter = null },
                        onConfirmed = { PopupMenusModel.saveOverrides(ctx, ch.store); version++ },
                        title = { Text(stringResource(R.string.vb_keyl_warn_title)) },
                        content = { Text(stringResource(R.string.vb_keyl_warn_text, gone)) },
                    )
                }
                FlowRow(Modifier.padding(horizontal = 8.dp)) {
                    TextButton(enabled = store.layouts.containsKey(layout.name) || overrides.layouts.containsKey(layout.name) || (layout.page && fnStore.pages.containsKey(layout.name)), onClick = { resetAll = true }) {
                        Text(stringResource(if (layout.page) R.string.vb_pages_reset_all else R.string.vb_popups_reset_all))
                    }
                    if (!layout.page) TextButton(enabled = !fnStore.isEmpty(), onClick = { PopupMenusModel.saveFn(ctx, FnKeys.EMPTY); version++ }) { Text(stringResource(R.string.vb_fn_reset_all)) }
                    // the digits of the number row are one scope for every page: their own reset
                    if (layout.hasNumberRow) TextButton(enabled = overrides.layouts.containsKey(KeyOverrides.PAGE_NUMBER_ROW), onClick = {
                        PopupMenusModel.saveOverrides(ctx, KeyOverrides.withoutLayout(overrides, KeyOverrides.PAGE_NUMBER_ROW)); version++
                    }) { Text(stringResource(R.string.vb_pages_reset_number_row)) }
                }
                if (resetAll) ConfirmationDialog(
                    onDismissRequest = { resetAll = false },
                    onConfirmed = {
                        if (overrides.layouts.containsKey(layout.name)) PopupMenusModel.saveOverrides(ctx, KeyOverrides.withoutLayout(overrides, layout.name))
                        if (layout.page && fnStore.pages.containsKey(layout.name)) PopupMenusModel.saveFn(ctx, FnKeys.withoutPage(fnStore, layout.name)) // the function keys of the page too
                        PopupMenusModel.save(ctx, PopupEdits.withoutLayout(store, layout.name)); version++
                    },
                    title = { Text(stringResource(if (layout.page) R.string.vb_pages_reset_all else R.string.vb_popups_reset_all)) },
                    content = { Text(if (layout.page) stringResource(R.string.vb_pages_reset_all_confirm) else stringResource(R.string.vb_popups_reset_all_confirm, layout.name)) },
                )
                Text(stringResource(R.string.vb_popups_own_note), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
                PopupHintSection(ctx)
            }
        }
    }
}

/** the settings about hints (moved here from Preferences): "Show functional hints" and "Show hints on number row" */
@Composable
private fun PopupHintSection(ctx: android.content.Context) {
    var urlSame by remember { mutableStateOf(dev.vibeboard.typing.UrlKeys.sameMenus(ctx.prefs().getBoolean(Settings.PREF_VB_URL_FIELD_KEYS, Defaults.PREF_VB_URL_FIELD_KEYS))) }
    SwitchRow(urlSame, { on ->
        urlSame = on
        ctx.prefs().edit().putBoolean(Settings.PREF_VB_URL_FIELD_KEYS, dev.vibeboard.typing.UrlKeys.sameMenus(on)).apply()
        helium314.keyboard.keyboard.KeyboardSwitcher.getInstance().setThemeNeedsReload()
    }, helium314.keyboard.settings.jumpModifier(stringResource(R.string.vb_url_same_title)).padding(horizontal = 16.dp, vertical = 4.dp)) { // (jumpModifier: "show in settings" lights this row up)
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.vb_url_same_title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.vb_url_same_summary), style = MaterialTheme.typography.bodySmall)
        }
    }
    Text(stringResource(R.string.vb_popups_hints_title), Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
    for (row in popupHintRows(ctx)) when (row) {
        is String -> SettingsActivity.settingsContainer[row]?.Preference()
        is RowIf -> ConditionalRow(row)
    }
}

/**
 * "Add special key...": the functional keys that HeliBoard's popup syntax supports ([SpecialKeys]), each with its icon and name; a tap adds it to the menu in the exact form
 * HeliBoard uses for the same key in a layout, so it behaves like the built-in "settings", "clipboard" or "emoji" entries of the comma key. A key already in the menu is grayed.
 */
@Composable
internal fun SpecialKeyDialog(menu: List<String>, tint: Color, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    val specials = remember { SpecialKeys.all() }
    val unavailable = remember { SpecialKeys.unavailable() }
    ThreeButtonAlertDialog(
        onDismissRequest = onDismiss,
        cancelButtonText = stringResource(R.string.dialog_close),
        confirmButtonText = null,
        onConfirmed = { },
        title = { Text(stringResource(R.string.vb_popups_special_title)) },
        content = {
            Column {
                Text(stringResource(R.string.vb_popups_special_note), style = MaterialTheme.typography.bodySmall)
                LazyColumn {
                    items(specials) { s ->
                        val have = s.spec in menu
                        val name = s.name(ctx)
                        val desc = stringResource(R.string.vb_popups_special_button, name)
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !have, role = Role.Button) { onDismiss(); onPick(s.spec) }.padding(vertical = 4.dp).semantics { contentDescription = desc },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (s.icon != null) TinyIcon(s.icon, 28.dp, if (have) tint.copy(alpha = 0.38f) else tint)
                            else Text(s.label ?: "", Modifier.widthIn(min = 28.dp), color = if (have) tint.copy(alpha = 0.38f) else tint, fontSize = 12.sp)
                            Spacer(Modifier.size(12.dp))
                            Text(if (have) stringResource(R.string.vb_popups_special_have, name) else name, color = if (have) tint.copy(alpha = 0.38f) else tint)
                        }
                    }
                    // the keys that cannot work from a menu are listed with the reason, grayed and not tappable
                    item {
                        Text(stringResource(R.string.vb_popups_special_unavailable_title), Modifier.padding(top = 12.dp, bottom = 2.dp), color = tint, style = MaterialTheme.typography.titleSmall)
                    }
                    items(unavailable) { u ->
                        val name = u.name(ctx)
                        val reason = stringResource(u.reason)
                        val desc = stringResource(R.string.vb_popups_special_unavailable_row, name, reason)
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { contentDescription = desc }) {
                            Text(name, color = tint.copy(alpha = 0.5f))
                            Text(reason, color = tint.copy(alpha = 0.5f), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
    )
}

/** the title of a page of the page chooser */
private fun pageTitle(scope: String): Int = when (scope) {
    KeyOverrides.PAGE_SYMBOLS -> R.string.vb_pages_symbols
    KeyOverrides.PAGE_MORE_SYMBOLS -> R.string.vb_pages_more_symbols
    KeyOverrides.PAGE_NUMPAD -> R.string.vb_pages_numpad
    KeyOverrides.PAGE_PHONE -> R.string.vb_pages_phone
    KeyOverrides.PAGE_PHONE_SYMBOLS -> R.string.vb_pages_phone_symbols
    else -> R.string.vb_pages_number
}

/** the name of a function key ([FnKeys.IDS]) */
private fun fnName(ctx: android.content.Context, id: String): String = ctx.getString(when (id) {
    "shift" -> R.string.vb_fn_name_shift
    "delete" -> R.string.vb_fn_name_delete
    "symbol_alpha" -> R.string.vb_fn_name_symbol_alpha
    "comma" -> R.string.vb_fn_name_comma
    "alpha" -> R.string.vb_fn_name_alpha
    "symbol" -> R.string.vb_fn_name_symbol
    "numpad" -> R.string.vb_fn_name_numpad
    "dpad" -> R.string.vb_fn_name_dpad
    "language_switch" -> R.string.vb_fn_name_language_switch
    "emoji" -> R.string.vb_fn_name_emoji
    "space" -> R.string.vb_fn_name_space
    "period" -> R.string.vb_fn_name_period
    else -> R.string.vb_fn_name_action
})

/** what the person reads for an action: the name of a function key, or of the special key */
private fun fnActionName(ctx: android.content.Context, action: String): String = if (FnKeys.isFunctionAction(action)) fnName(ctx, action) else entryName(ctx, action)

private fun fnNeedName(need: FnKeys.Need): Int = when (need) {
    FnKeys.Need.SYMBOLS -> R.string.vb_fn_need_symbols
    FnKeys.Need.ENTER -> R.string.vb_fn_need_enter
    FnKeys.Need.BACKSPACE -> R.string.vb_fn_need_backspace
    FnKeys.Need.SPACE -> R.string.vb_fn_need_space
}

/** the icon of a function key in the list, null when it reads as text */
private fun fnIconOf(id: String): String? = when (id) {
    "shift" -> "shift_key"
    "delete" -> "delete_key"
    "language_switch" -> "language_switch_key"
    "space" -> "space_key_for_number_layout"
    "action" -> "enter_key"
    else -> null
}

/**
 * "Change action...": what a function key does. First the function keys (the one picked does what that key does, with its own behavior: Backspace repeats, Shift follows the shift state),
 * then the special keys of "Add special key..." (the ones that are a function key's own are not listed twice). A tap on the key's own entry is the default.
 */
@Composable
internal fun FnActionDialog(self: String, current: String?, tint: Color, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val ctx = LocalContext.current
    val functionCodes = remember { FnKeys.IDS.mapNotNull { FnKeys.defaultCode(it) }.toSet() }
    val specials = remember { SpecialKeys.all().filter { s -> (FnKeys.codeOf(s.spec) ?: 0) !in functionCodes } }
    ThreeButtonAlertDialog(
        onDismissRequest = onDismiss,
        cancelButtonText = stringResource(R.string.dialog_close),
        confirmButtonText = null,
        onConfirmed = { },
        title = { Text(stringResource(R.string.vb_fn_action_dialog_title, fnName(ctx, self))) },
        content = {
            LazyColumn {
                item { Text(stringResource(R.string.vb_fn_action_functions), Modifier.padding(bottom = 2.dp), color = tint, style = MaterialTheme.typography.titleSmall) }
                items(FnKeys.IDS) { id ->
                    val name = fnName(ctx, id)
                    val on = (current ?: self) == id
                    val desc = stringResource(R.string.vb_fn_action_button, name)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onDismiss(); onPick(if (id == self) null else id) }.padding(vertical = 6.dp).semantics { contentDescription = desc }, verticalAlignment = Alignment.CenterVertically) {
                        val icon = fnIconOf(id)
                        if (icon != null) TinyIcon(icon, 28.dp, tint) else Text(PopupMenusModel.fnGlyph(id), Modifier.widthIn(min = 28.dp), color = tint, fontSize = 14.sp)
                        Spacer(Modifier.size(12.dp))
                        Text(if (on) "✓ $name" else name, color = tint, fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.Bold else null)
                    }
                }
                item { Text(stringResource(R.string.vb_fn_action_specials), Modifier.padding(top = 10.dp, bottom = 2.dp), color = tint, style = MaterialTheme.typography.titleSmall) }
                items(specials) { s ->
                    val name = s.name(ctx)
                    val on = current == s.spec
                    val desc = stringResource(R.string.vb_fn_action_button, name)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onDismiss(); onPick(s.spec) }.padding(vertical = 6.dp).semantics { contentDescription = desc }, verticalAlignment = Alignment.CenterVertically) {
                        if (s.icon != null) TinyIcon(s.icon, 28.dp, tint) else Text(s.label ?: "", Modifier.widthIn(min = 28.dp), color = tint, fontSize = 12.sp)
                        Spacer(Modifier.size(12.dp))
                        Text(if (on) "✓ $name" else name, color = tint, fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.Bold else null)
                    }
                }
            }
        },
    )
}

/** "Icon...": the icons of the keyboard that a function key can show */
@Composable
internal fun FnIconDialog(keyName: String, tint: Color, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val icons = remember {
        (listOf("shift_key", "delete_key", "enter_key", "space_key_for_number_layout", "tab_key", "language_switch_key", "search_key", "zwnj_key") +
            SpecialKeys.all().mapNotNull { it.icon }).map { it.lowercase() }.distinct().filter { KeyboardIconsSet.instance.iconIds[it] != null }
    }
    ThreeButtonAlertDialog(
        onDismissRequest = onDismiss,
        cancelButtonText = stringResource(R.string.dialog_close),
        confirmButtonText = null,
        onConfirmed = { },
        title = { Text(stringResource(R.string.vb_fn_icon_dialog_title, keyName)) },
        content = {
            LazyColumn {
                items(icons) { name ->
                    val shown = name.removeSuffix("_key").replace('_', ' ')
                    val desc = stringResource(R.string.vb_fn_icon_button, shown)
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onDismiss(); onPick(name) }.padding(vertical = 6.dp).semantics { contentDescription = desc }, verticalAlignment = Alignment.CenterVertically) {
                        TinyIcon(name, 28.dp, tint)
                        Spacer(Modifier.size(12.dp))
                        Text(shown, color = tint)
                    }
                }
            }
        },
    )
}

/** the layout as rows of keys, each as wide as on the keyboard; a tap picks the key; a key whose menu or function was changed has the accent color */
@Composable
private fun KeyPicture(layout: PopupMenusModel.MenuLayout, store: PopupEdits.Store, fnStore: FnKeys.Store, selected: String?, onPick: (String) -> Unit) {
    val fnScope = layout.fnScope
    val total = layout.width.toFloat()
    val hintsOn = PopupMenusModel.hintsOn()
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
        for (row in layout.rows) {
            Row(Modifier.fillMaxWidth()) {
                var cursor = 0f
                for (k in row) {
                    val gap = k.x - cursor
                    if (gap > 1f) Spacer(Modifier.weight(gap))
                    val edited = store.edit(layout.name, k.label) != null || (k.fn != null && fnStore.editOn(fnScope, k.fn) != null)
                    val bg = when {
                        k.id == selected -> MaterialTheme.colorScheme.primary
                        edited -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val fg = if (k.id == selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                    val shownHint = (k.hint ?: k.hintIcon?.removeSuffix("_key")?.replace('_', ' '))?.takeIf { hintsOn }
                    val desc = if (k.fnOnly) stringResource(R.string.vb_fn_key_button, fnName(LocalContext.current, k.fn ?: ""))
                        else if (shownHint == null) stringResource(R.string.vb_popups_key_button, k.label) else stringResource(R.string.vb_popups_key_button_hint, k.label, shownHint)
                    Box(
                        Modifier.weight(k.w.toFloat()).padding(1.5.dp).height(48.dp)
                            .background(bg, RoundedCornerShape(6.dp))
                            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(6.dp))
                            .clickable { onPick(k.id) }
                            .semantics { contentDescription = desc },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(k.shown, color = fg, fontSize = 16.sp, textAlign = TextAlign.Center)
                        // the hint the key shows (the chosen one, or the default), as the keyboard draws it; nothing while hints are off
                        if (shownHint != null && k.hint != null) Text(k.hint, color = fg, fontSize = 10.sp, modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 4.dp), maxLines = 1)
                        else if (shownHint != null) Box(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 3.dp)) { TinyIcon(k.hintIcon, 12.dp, fg) }
                    }
                    cursor = (k.x + k.w).toFloat()
                }
                if (total - cursor > 1f) Spacer(Modifier.weight(total - cursor))
            }
        }
    }
}
