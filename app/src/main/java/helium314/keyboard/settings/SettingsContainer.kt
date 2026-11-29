// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import dev.vibeboard.settings.VbSearch // vibeboard
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.settings.screens.createAboutSettings
import helium314.keyboard.settings.screens.createAdvancedSettings
import helium314.keyboard.settings.screens.createAppearanceSettings
import helium314.keyboard.settings.screens.createCorrectionSettings
import helium314.keyboard.settings.screens.createGestureTypingSettings
import helium314.keyboard.settings.screens.createLayoutSettings
import helium314.keyboard.settings.screens.createPreferencesSettings
import helium314.keyboard.settings.screens.createToolbarSettings

class SettingsContainer(context: Context) {
    // vibeboard: the settings by the screen that shows them, so that a search result can be opened there ("show in settings")
    private val groups = createGroups(context)
    private val list = groups.flatMap { it.second }
    private val routes: Map<String, String> = HashMap<String, String>().apply {
        groups.forEach { (route, settings) -> settings.forEach { put(it.key, route) } }
        VbSearch.entries.forEach { put(it.key, it.screen.route) }
        putAll(VbSearch.routeOverrides) // Vibeboard rows that HeliBoard's screen code defines but a Vibeboard screen shows
    }

    /** the route of the screen that shows the setting [key], null when unknown */
    fun routeOf(key: String): String? = routes[key]
    private val map: Map<String, Setting> = HashMap<String, Setting>(list.size).apply {
        list.forEach {
            if (put(it.key, it) != null)
                throw IllegalArgumentException("key $it added twice")
        }
    }

    operator fun get(key: Any): Setting? = map[key]

    /** keys of all searchable settings */ // vibeboard
    val keys: Set<String> get() = map.keys

    // filtering could be more elaborate, but should be good enough for a start
    // always have all settings in search, because:
    //  don't show disabled settings -> users confused
    //  show as disabled (i.e. no interaction possible) -> users confused
    //  show, but change will not do anything because another setting needs to be enabled first -> probably best
    fun filter(searchTerm: String): List<Setting> {
        val shown = list.filter { it.visibleWhen?.invoke() != false }   // vibeboard: state rows only while they apply
        val term = searchTerm.lowercase()
        val results = LinkedHashSet<Setting>()
        shown.forEach { setting -> if (setting.title.lowercase().startsWith(term)) results.add(setting) }
        shown.forEach { setting -> if (setting.title.lowercase().split(' ').any { it.startsWith(term) }) results.add(setting) }
        // vibeboard: several words ("key targets") match when each starts a word of the title, then of title, description or keywords
        val words = splitWords(term)
        shown.forEach { setting -> if (words.all { w -> setting.titleWords.any { it.startsWith(w) } }) results.add(setting) }
        shown.forEach { setting -> if (words.all { w -> setting.allWords.any { it.startsWith(w) } }) results.add(setting) }
        return results.toList()
    }
}

private val wordSeparators = Regex("[^\\p{L}\\p{N}]+")
private fun splitWords(text: String) = text.lowercase().split(wordSeparators).filter { it.isNotEmpty() } // vibeboard

@Immutable
class Setting(
    context: Context,
    val key: String,
    @StringRes titleId: Int,
    @StringRes descriptionId: Int? = null,
    /** vibeboard: extra words that find this setting in the search (synonyms, the screen it is on) */
    val keywords: String = "",
    /** vibeboard: false hides the setting from the search results (a state row that is on its screen only in some states); null: always */
    val visibleWhen: (() -> Boolean)? = null,
    private val content: @Composable (Setting) -> Unit
) {
    val title = context.getString(titleId)
    val description = descriptionId?.let { context.getString(it) }
    internal val titleWords = splitWords(title)
    internal val allWords = titleWords + splitWords(description.orEmpty()) + splitWords(keywords) + splitWords(dev.vibeboard.settings.VbSearch.newcomerWords[key].orEmpty()) // vibeboard

    @Composable
    fun Preference() {
        content(this)
    }
}

// intentionally not putting individual debug settings in here so user knows the context
private fun createGroups(context: Context): List<Pair<String, List<Setting>>> = listOf(
    SettingsDestination.About to createAboutSettings(context),
    SettingsDestination.Appearance to createAppearanceSettings(context),
    SettingsDestination.TextCorrection to createCorrectionSettings(context),
    SettingsDestination.Preferences to createPreferencesSettings(context),
    SettingsDestination.Toolbar to createToolbarSettings(context),
    SettingsDestination.Layouts to createLayoutSettings(context),
    SettingsDestination.Advanced to createAdvancedSettings(context),
    SettingsDestination.GestureTyping to (if (JniUtils.sHaveGestureLib) createGestureTypingSettings(context) else emptyList()),
    SettingsDestination.Settings to VbSearch.createSettings(context), // vibeboard: the settings that live on Vibeboard's own screens (their routes are in [routes])
)

object SettingsWithoutKey {
    const val EDIT_PERSONAL_DICTIONARY = "edit_personal_dictionary"
    const val APP = "app"
    const val VERSION = "version"
    const val LICENSE = "license"
    const val NOTICES = "notices" // vibeboard
    const val HIDDEN_FEATURES = "hidden_features"
    const val GITHUB = "github"
    const val SAVE_LOG = "save_log"
    const val BACKUP_RESTORE = "backup_restore"
    const val DEBUG_SETTINGS = "screen_debug"
    const val LOAD_GESTURE_LIB = "load_gesture_library"
    const val BACKGROUND_IMAGE = "background_image"
    const val BACKGROUND_IMAGE_LANDSCAPE = "background_image_landscape"
    const val CUSTOM_FONT = "custom_font"
    const val CUSTOM_EMOJI_FONT = "custom_emoji_font"
}
