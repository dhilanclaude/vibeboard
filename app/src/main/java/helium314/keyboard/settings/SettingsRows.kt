// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vibeboard.settings.VbSearch
import dev.vibeboard.settings.VbScreen
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.settings.screens.aboutItems
import helium314.keyboard.settings.screens.advancedItems
import helium314.keyboard.settings.screens.appearanceItems
import helium314.keyboard.settings.screens.correctionItems
import helium314.keyboard.settings.screens.gestureTypingItems
import helium314.keyboard.settings.screens.layoutItems
import helium314.keyboard.settings.screens.preferencesItems
import helium314.keyboard.settings.screens.toolbarItems
import dev.vibeboard.settings.swipeTypingItems

/**
 * The rows of the settings screens, declared ONCE, by the screens: the settings search and "show in settings" are derived from these lists (nothing is registered
 * anywhere else), so the screen a search result opens is the screen that shows the row, by construction.
 *
 * An item of a screen's list is one of
 *  - an `Int`: a category title;
 *  - a `String`: the key of a setting that the screen shows in every state;
 *  - a [RowIf]: a row that the screen ALWAYS shows too, grayed with a "Needs ..." line while its parent setting does not allow it ([rowIf]), or a row that this device or build
 *    does not have at all ([rowOnlyIf]: it is on no screen and the search does not list it).
 * There is no "null: left out": a row that a parent switch hides cannot be found by a jump (SettingsJumpTest composes the real screens in every state and fails for it).
 */
class RowIf(
    val key: String,
    /** the parent setting allows the row: false = shown grayed with the reason */
    val met: Boolean = true,
    /** the key of the setting that must be on (its title is in the "Needs ..." line) */
    val parent: String? = null,
    /** the parent must be OFF (the title in the line says so) */
    val parentOff: Boolean = false,
    /** a text of its own for the "Needs ..." line (when the parent is not a single switch) */
    @StringRes val reason: Int? = null,
    /** false: this device, Android version or build does not have the row: nowhere shown, not searchable */
    val available: Boolean = true,
)

/** the row [key] is shown always; grayed with the reason while [met] is false. [parent]: the setting whose title the "Needs" line names. */
fun rowIf(met: Boolean, key: String, parent: String? = null, parentOff: Boolean = false, @StringRes reason: Int? = null, available: Boolean = true) =
    RowIf(key, met, parent, parentOff, reason, available)

/** the row [key] exists only when [available] (hardware, Android version, build type): when not, no screen shows it and the search does not list it */
fun rowOnlyIf(available: Boolean, key: String) = RowIf(key, available = available)

/** the key of an item of a screen's list, null for a category title */
fun itemKey(item: Any?): String? = when (item) { is String -> item; is RowIf -> item.key; else -> null }

/** a screen whose rows come from a list ([items], all rows in every state), shown at [route] */
class ScreenRows(val route: String, val items: (Context) -> List<Any>, val exists: () -> Boolean = { true })

object SettingsScreens {
    /**
     * Every screen with searchable rows, with the function that lists its rows: the screen shows exactly this list ([itemsOf]), and the container derives the route of every
     * result from it. Vibeboard's screens that build their rows by hand list theirs through [VbSearch.rowsOf].
     */
    val all: List<ScreenRows> = listOf(
        ScreenRows(SettingsDestination.About, ::aboutItems),
        ScreenRows(SettingsDestination.Appearance, ::appearanceItems),
        ScreenRows(SettingsDestination.TextCorrection, ::correctionItems),
        ScreenRows(SettingsDestination.Preferences, ::preferencesItems),
        ScreenRows(SettingsDestination.Toolbar, ::toolbarItems),
        ScreenRows(SettingsDestination.Layouts, ::layoutItems),
        ScreenRows(SettingsDestination.Advanced, ::advancedItems),
        ScreenRows(SettingsDestination.GestureTyping, ::gestureTypingItems) { JniUtils.sHaveGestureLib },
        ScreenRows(SettingsDestination.SwipeTyping, ::swipeTypingItems),
    ) + VbScreen.values().filter { it != VbScreen.SWIPE }.map { s -> ScreenRows(s.route, { c -> VbSearch.rowsOf(s, c) }) }

    private val byRoute = all.associateBy { it.route }

    /** the rows of the screen at [route] (every row, in every state): what the screen shows and what the search derives its results from */
    fun itemsOf(route: String, context: Context): List<Any> = (byRoute[route] ?: error("no row list for the screen $route")).items(context)
}

/** The "Needs ..." line of a grayed row. */
@Composable
private fun needsLine(row: RowIf): String {
    row.reason?.let { return stringResource(it) }
    val title = row.parent?.let { SettingsActivity.settingsContainer[it]?.title }
    return when {
        title == null -> stringResource(R.string.vb_needs_setting, "")
        row.parentOff -> stringResource(R.string.vb_needs_setting_off, title)
        else -> stringResource(R.string.vb_needs_setting, title)
    }
}

/** A row of a screen's list: as the setting itself when it applies, otherwise grayed, not operable, with what it needs. */
@Composable
fun ConditionalRow(row: RowIf) {
    val setting = SettingsActivity.settingsContainer[row.key] ?: return
    if (row.met) { setting.Preference(); return }
    Column {
        Box(Modifier.alpha(0.38f)) {
            setting.Preference()
            // taps on the grayed row do nothing (a drag still scrolls the screen)
            Box(Modifier.matchParentSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {})
        }
        Text(
            needsLine(row), Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
