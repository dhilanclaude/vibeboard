// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import dev.vibeboard.settings.VbScreen // vibeboard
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

class SettingsContainer(private val context: Context) {
    /** the context the container was built from (a destroyed Settings activity lets go of its container by this) */
    val builtFrom: Context get() = context
    private val list = createSettings(context)

    // vibeboard: the screen of every result is DERIVED from the screens' own row lists (SettingsScreens, see SettingsRows.kt), so that a search result can be opened
    // where the row is ("show in settings"): there is no table of routes and no override to keep in step with the screens
    private val duplicates = ArrayList<String>()
    private val routes: Map<String, String> by lazy { // (lazily: the lists read the preferences and the device, as the screens do when they are shown)
        val map = HashMap<String, String>()
        for (screen in SettingsScreens.all)
            for (item in screen.items(context)) {
                val key = itemKey(item) ?: continue
                val before = map.put(key, screen.route)
                if (before != null && before != screen.route) duplicates.add("$key: $before, ${screen.route}")
            }
        VbScreen.values().forEach { map.putIfAbsent(it.entryKey, it.route) } // the result of a screen opens that screen
        VbSearch.toolbarKeyKeys().forEach { map.putIfAbsent(it, SettingsDestination.Toolbar) } // the result of a toolbar key opens the toolbar keys list
        map
    }
    /** keys that more than one screen lists (a row has ONE home; SettingsScreensTest requires this to be empty) */
    val duplicateHomes: List<String> get() { routes.size; return duplicates }

    /** the route of the screen that shows the setting [key], null when no screen lists it */
    fun routeOf(key: String): String? = routes[key]

    /** keys of rows that this device or build does not have (RowIf.available = false) or whose screen does not exist here: not searchable */
    private fun absentKeys(): Set<String> {
        val absent = HashSet<String>()
        for (screen in SettingsScreens.all) {
            val exists = screen.exists()
            for (item in screen.items(context)) { val key = itemKey(item) ?: continue; if (!exists || (item is RowIf && !item.available)) absent.add(key) }
        }
        return absent
    }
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
        val absent = absentKeys()
        val shown = list.filter { it.key !in absent }   // vibeboard: a row is listed in every state of its parent settings (shown grayed on its screen), but not when this device or build does not have it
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
    /** vibeboard: the title of the row that "show in settings" lights up, when it is not the title of this result (a toolbar key is found by its name and shown by the toolbar keys list) */
    private val jumpTitle: String? = null,
    /** vibeboard: a description composed in code (the toolbar key hint names the key), used instead of [descriptionId] */
    descriptionText: String? = null,
    private val content: @Composable (Setting) -> Unit
) {
    val title = context.getString(titleId)
    val description = descriptionText ?: descriptionId?.let { context.getString(it) }
    /** the title of the row that a jump to this result lights up */
    val jumpTarget: String get() = jumpTitle ?: title
    internal val titleWords = splitWords(title)
    internal val allWords = titleWords + splitWords(description.orEmpty()) + splitWords(keywords) + splitWords(dev.vibeboard.settings.VbSearch.newcomerWords[key].orEmpty()) // vibeboard

    @Composable
    fun Preference() {
        content(this)
    }
}

// intentionally not putting individual debug settings in here so user knows the context
// the settings (objects that draw a row and are found by the search); WHERE a setting is shown is not said here but by the screens' row lists (SettingsScreens)
private fun createSettings(context: Context): List<Setting> =
    createAboutSettings(context) + createAppearanceSettings(context) + createCorrectionSettings(context) + createPreferencesSettings(context) +
        createToolbarSettings(context) + createLayoutSettings(context) + createAdvancedSettings(context) +
        (if (JniUtils.sHaveGestureLib) createGestureTypingSettings(context) else emptyList()) +
        VbSearch.createToolbarKeySettings(context) + // vibeboard: a toolbar key is found by its name and opens the list that adds it
        VbSearch.createSettings(context) // vibeboard: the settings that live on Vibeboard's own screens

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
