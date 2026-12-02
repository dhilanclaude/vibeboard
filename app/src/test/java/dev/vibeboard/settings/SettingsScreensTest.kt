// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.RowIf
import helium314.keyboard.settings.SettingsContainer
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.SettingsScreens
import helium314.keyboard.settings.itemKey
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The structure behind "show in settings" (the behavior itself is SettingsJumpTest): the route of every search result is DERIVED from the screens' own row lists
 * (helium314.keyboard.settings.SettingsScreens), so these tests only check that the derivation is complete and unambiguous:
 *  - a row has ONE home (no key on two screens);
 *  - every row a screen lists is a setting of the search (a key without a setting would be left out of the screen silently), and every setting is on a screen;
 *  - every screen of the navigation graph that shows a list of settings takes the list from SettingsScreens (a screen with a list of its own is not derived);
 *  - a row is never left out: lists hold keys, category titles and RowIf only (no null), and a grayed row names what it needs;
 *  - a row that this device or build does not have is not searchable.
 * A new setting needs nothing registered: it is in the list of its screen, which is what the screen shows.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsScreensTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val container: SettingsContainer
    init {
        JniUtils.sHaveGestureLib = true // as on a phone
        container = SettingsContainer(context)
    }

    private val main: File = listOf("src/main/java", "app/src/main/java").map(::File).first { it.isDirectory }
    private fun source(path: String) = File(main, path).readText()

    /** all the lists of rows, in three states of the stored switches (as installed, all on, all off): route -> items */
    private fun allLists(): List<Pair<String, List<Any>>> {
        val out = ArrayList<Pair<String, List<Any>>>()
        for (on in listOf<Boolean?>(null, true, false)) {
            val e = context.prefs().edit().clear()
            if (on != null) for ((k, f) in SettingKeyForms.current()) if (f.type == "bool") e.putBoolean(k, on)
            e.commit()
            for (screen in SettingsScreens.all) out.add(screen.route to screen.items(context))
        }
        context.prefs().edit().clear().commit()
        return out
    }

    @Test
    fun aRowHasOneHome() {
        assertTrue(container.duplicateHomes.isEmpty(), "keys that more than one screen lists (a jump could not tell where to go): ${container.duplicateHomes}")
    }

    @Test
    fun everyRowOfEveryScreenIsASettingAndEverySettingIsOnAScreen() {
        val missing = ArrayList<String>()
        for ((route, items) in allLists())
            for (item in items) { val k = itemKey(item) ?: continue; if (k !in container.keys && "$k (screen $route)" !in missing) missing.add("$k (screen $route)") }
        assertTrue(missing.isEmpty(), "rows a screen lists that are no setting of the search (the screen leaves them out): $missing")
        val homeless = container.keys.filter { container.routeOf(it) == null }
        assertTrue(homeless.isEmpty(), "settings that no screen lists (a jump has no screen): $homeless")
    }

    @Test
    fun listsHoldKeysCategoriesAndRowIfOnly() {
        for ((route, items) in allLists())
            for (item in items) assertTrue(item is String || item is Int || item is RowIf, "screen $route: an item of type ${item::class.simpleName} (a row must be listed, never left out with null)")
    }

    @Test
    fun aGrayedRowSaysWhatItNeeds() {
        val bad = ArrayList<String>()
        for ((route, items) in allLists())
            for (item in items) if (item is RowIf && item.available && !item.met) {
                val ok = item.reason != null || (item.parent != null && item.parent in container.keys)
                if (!ok) bad.add("${item.key} (screen $route)")
            }
        assertTrue(bad.isEmpty(), "grayed rows without a reason or a parent setting for the \"Needs\" line: $bad")
    }

    @Test
    fun rowsThatThisDeviceDoesNotHaveAreNotSearchable() {
        val found = container.filter("").map { it.key }.toSet()
        for (screen in SettingsScreens.all)
            for (item in screen.items(context)) if (item is RowIf && !item.available) assertTrue(item.key !in found, "${item.key} is not available here but the search lists it")
    }

    @Test
    fun everyScreenWithAListTakesItFromSettingsScreens() {
        val dests = Regex("""const val (\w+) = "([^"]+)"""").findAll(source("helium314/keyboard/settings/SettingsNavHost.kt").substringAfter("object SettingsDestination"))
            .associate { it.groupValues[1] to it.groupValues[2] }
        val graph = Regex("""composable\(SettingsDestination\.(\w+)[^)]*\)\s*\{[^\n]*\n\s*([\w.]+)\(""").findAll(source("helium314/keyboard/settings/SettingsNavHost.kt"))
            .associate { dests.getValue(it.groupValues[1]) to it.groupValues[2].substringAfterLast('.') }
        for (screen in SettingsScreens.all) assertTrue(screen.route in graph, "SettingsScreens lists ${screen.route}, which is not in the navigation graph")
        val files = main.walkTopDown().filter { it.extension == "kt" }.map { it.readText() }.toList()
        val notSearchable = setOf(SettingsDestination.Debug) // HeliBoard keeps its debug settings out of the search on purpose
        val offenders = ArrayList<String>()
        for ((route, function) in graph) {
            val text = files.firstOrNull { it.contains(Regex("""fun $function\(""")) } ?: continue
            val body = text.substringAfter("fun $function(").substringBefore("\n}\n")
            if (!body.contains("SearchSettingsScreen(")) continue
            val settings = Regex("""settings\s*=\s*([^\n]+)""").find(body)?.groupValues?.get(1)?.trim() ?: continue
            val fromRegistry = settings.contains("SettingsScreens.itemsOf(")
            if (settings.startsWith("emptyList()")) continue
            if (route in notSearchable) continue
            if (!fromRegistry) offenders.add("$function ($route): settings = $settings")
            else assertTrue(SettingsScreens.all.any { it.route == route }, "$function ($route) asks SettingsScreens for a list it does not have")
        }
        assertTrue(offenders.isEmpty(), "screens that build their own list of rows (their rows are not derived: take the list from SettingsScreens.itemsOf and list the screen in SettingsScreens.all): $offenders")
    }

    @Test
    fun everyVibeboardEntryIsOnTheScreenThatListsIt() {
        for (entry in VbSearch.entries) {
            val route = container.routeOf(entry.key)
            if (VbScreen.values().any { it.entryKey == entry.key }) continue // the result that opens a screen (a row of the screen that lists it, else the screen)
            assertEquals(entry.screen.route, route, "entry ${entry.key}")
            assertTrue((entry.opens ?: entry.screen).route in VbScreen.values().map { it.route }, "entry ${entry.key} opens a screen that is not a Vibeboard screen")
        }
        for (screen in VbScreen.values()) assertTrue(container.routeOf(screen.entryKey) != null, "no screen for the result of ${screen.name}")
        assertEquals(SettingsDestination.Preferences, container.routeOf(VbScreen.POPUPS.entryKey), "Long-press menus is a row of Preferences")
        assertEquals(VbScreen.SWIPE.route, container.routeOf(dev.vibeboard.typing.VbTypingSettings.PREF_SWIPE_START_MS))
        assertEquals(VbScreen.DEVELOPER.route, container.routeOf(dev.vibeboard.typing.VbTypingSettings.PREF_CORRECT_IN_OVERRIDDEN))
    }
}
