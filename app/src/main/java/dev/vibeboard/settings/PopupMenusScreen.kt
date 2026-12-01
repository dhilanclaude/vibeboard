// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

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
import dev.vibeboard.layout.PopupEdits
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.TextInputDialog

/**
 * "Long-press menus" (Preferences): pick any key of a letter layout, see its long-press menu, add entries (any text, also several characters), remove them, move them,
 * and reset the key or the whole layout to the default. The menus are the keyboard's own ([PopupMenusModel], [PopupEdits]); a key that is not changed is not stored.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PopupMenusScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var layoutIndex by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var resetAll by remember { mutableStateOf(false) }
    val layouts = remember(version) { PopupMenusModel.layouts(ctx) }
    val store = remember(version) { PopupMenusModel.readStore(ctx) }

    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_popups_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).padding(innerPadding).padding(bottom = 16.dp)) {
                Text(stringResource(R.string.vb_popups_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                if (layouts.isNullOrEmpty()) {
                    Text(stringResource(R.string.vb_popups_no_keyboard), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                    return@Column
                }
                val layout = layouts[layoutIndex.coerceIn(0, layouts.size - 1)]
                if (layouts.size > 1) {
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
                Text(stringResource(R.string.vb_popups_layout_note), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                KeyPicture(layout, store, selected) { selected = it }
                val key = layout.rows.flatten().firstOrNull { it.label == selected }
                if (key == null) {
                    Text(stringResource(R.string.vb_popups_pick_key), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                } else {
                    val edited = store.edit(layout.name, key.label) != null
                    val menu = key.current
                    fun change(wanted: List<String>) {
                        PopupMenusModel.save(ctx, PopupMenusModel.withMenu(store, layout.name, key, wanted))
                        version++
                    }
                    Text(stringResource(R.string.vb_popups_key_menu, key.label), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(if (edited) R.string.vb_popups_edited_menu else R.string.vb_popups_default_menu), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                    if (menu.isEmpty()) Text(stringResource(R.string.vb_popups_empty), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                    for ((i, spec) in menu.withIndex()) {
                        val shown = PopupEdits.shown(spec)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}", Modifier.widthIn(min = 28.dp), style = MaterialTheme.typography.bodyMedium)
                            Text(shown, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            TextButton(enabled = i > 0, onClick = { change(menu.toMutableList().also { it.add(i - 1, it.removeAt(i)) }) },
                                modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.vb_popups_up, shown) }) { Text("↑") }
                            TextButton(enabled = i < menu.size - 1, onClick = { change(menu.toMutableList().also { it.add(i + 1, it.removeAt(i)) }) },
                                modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.vb_popups_down, shown) }) { Text("↓") }
                            TextButton(onClick = { change(menu.filterIndexed { j, _ -> j != i }) },
                                modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.vb_popups_remove, shown) }) { Text("✕") }
                        }
                    }
                    // "Hint shown on the key": Default (what "Select hint source" gives), None, or one entry of this menu
                    val choice = store.edit(layout.name, key.label)?.let { PopupEdits.hintChoice(it, menu.toTypedArray()) }
                    fun setHint(h: String?) { PopupMenusModel.save(ctx, PopupMenusModel.withMenu(store, layout.name, key, menu, h)); version++ }
                    Text(stringResource(R.string.vb_popups_hint_title), Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleSmall)
                    FlowRow(Modifier.padding(horizontal = 8.dp)) {
                        val defaultShown = key.defaultHint ?: stringResource(R.string.vb_popups_hint_nothing)
                        val choices = listOf<Pair<String?, String>>(null to stringResource(R.string.vb_popups_hint_default, defaultShown), PopupEdits.HINT_NONE to stringResource(R.string.vb_popups_hint_none)) +
                            menu.map { it to PopupEdits.shown(it) }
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
                        title = { Text(stringResource(R.string.vb_popups_add_title, key.label)) },
                        description = { Text(stringResource(R.string.vb_popups_add_desc)) },
                        textInputLabel = { Text(stringResource(R.string.vb_popups_add_hint)) },
                        checkTextValid = { PopupEdits.valid(it) && PopupEdits.literal(it) !in menu },
                    )
                }
                TextButton(enabled = store.layouts.containsKey(layout.name), onClick = { resetAll = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(stringResource(R.string.vb_popups_reset_all))
                }
                if (resetAll) ConfirmationDialog(
                    onDismissRequest = { resetAll = false },
                    onConfirmed = { PopupMenusModel.save(ctx, PopupEdits.withoutLayout(store, layout.name)); version++ },
                    title = { Text(stringResource(R.string.vb_popups_reset_all)) },
                    content = { Text(stringResource(R.string.vb_popups_reset_all_confirm, layout.name)) },
                )
                Text(stringResource(R.string.vb_popups_own_note), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** the layout as rows of keys, each as wide as on the keyboard; a tap picks the key; a key whose menu was changed has the accent color */
@Composable
private fun KeyPicture(layout: PopupMenusModel.MenuLayout, store: PopupEdits.Store, selected: String?, onPick: (String) -> Unit) {
    val total = layout.width.toFloat()
    val hintsOn = PopupMenusModel.hintsOn()
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
        for (row in layout.rows) {
            Row(Modifier.fillMaxWidth()) {
                var cursor = 0f
                for (k in row) {
                    val gap = k.x - cursor
                    if (gap > 1f) Spacer(Modifier.weight(gap))
                    val edited = store.edit(layout.name, k.label) != null
                    val bg = when {
                        k.label == selected -> MaterialTheme.colorScheme.primary
                        edited -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    }
                    val fg = if (k.label == selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                    val shownHint = k.hint?.takeIf { hintsOn }
                    val desc = if (shownHint == null) stringResource(R.string.vb_popups_key_button, k.label) else stringResource(R.string.vb_popups_key_button_hint, k.label, shownHint)
                    Box(
                        Modifier.weight(k.w.toFloat()).padding(1.5.dp).height(48.dp)
                            .background(bg, RoundedCornerShape(6.dp))
                            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(6.dp))
                            .clickable { onPick(k.label) }
                            .semantics { contentDescription = desc },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(k.label, color = fg, fontSize = 16.sp, textAlign = TextAlign.Center)
                        // the hint the key shows (the chosen one, or the default), as the keyboard draws it; nothing while hints are off
                        val hint = shownHint
                        if (hint != null) Text(hint, color = fg, fontSize = 10.sp, modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 4.dp), maxLines = 1)
                    }
                    cursor = (k.x + k.w).toFloat()
                }
                if (total - cursor > 1f) Spacer(Modifier.weight(total - cursor))
            }
        }
    }
}
