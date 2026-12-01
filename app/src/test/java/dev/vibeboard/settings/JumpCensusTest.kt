// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsContainer
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.SettingsJump
import helium314.keyboard.settings.SettingsNavHost
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The jump of a search result ("show in settings") for EVERY searchable entry, performed on the real navigation graph with the real screens:
 * the result's route is asked from the container, the jump request is made exactly as the result makes it, and the row must light up
 * (SettingsJump.litHook: the row that consumed the request). Done in three states of the stored switches (as installed, every
 * switch on, every switch off), so that a row that a parent switch hides is found too. The table of what happened to each entry is
 * written to the file named by VB_JUMP_TABLE (entry, title, route, outcome per state) and printed.
 */
@RunWith(RobolectricTestRunner::class)
class JumpCensusTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()
    private var generation by mutableIntStateOf(0)
    private val lit = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun texts(): Set<String> {
        val out = HashSet<String>()
        fun walk(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { out.add(it.text) }
            n.children.forEach(::walk)
        }
        walk(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        return out
    }

    private fun setAllBooleans(on: Boolean?) {
        val e = context.prefs().edit().clear()
        if (on != null) for ((k, f) in SettingKeyForms.current()) if (f.type == "bool") e.putBoolean(k, on)
        e.commit()
    }

    /** every screen of the navigation graph that needs no argument */
    private fun allRoutes(): List<String> =
        Regex("""const val \w+ = "([^"]+)"""").findAll(File(File("src/main/java").takeIf { it.isDirectory } ?: File("app/src/main/java"), "helium314/keyboard/settings/SettingsNavHost.kt").readText().substringAfter("object SettingsDestination").substringBefore("val navTarget"))
            .map { it.groupValues[1] }.filter { !it.endsWith("/") && it != SettingsDestination.Settings }.toList()

    private fun jump(route: String, title: String?): Boolean {
        lit.clear()
        generation++
        rule.waitForIdle()
        SettingsDestination.navigateTo(route, title)
        return try { rule.waitUntil(timeoutMillis = 4000) { title == null || title in lit }; true } catch (_: Throwable) { false }
    }

    @Test
    fun everyEntryJumpsToItsRow() {
        VbSearch.showStateRowsForTest = true
        helium314.keyboard.latin.utils.JniUtils.sHaveGestureLib = true // as on a phone: the gesture typing screen exists
        SettingsJump.litHook = { lit.add(it) }
        val container = SettingsContainer(context)
        SettingsActivity.settingsContainer = container
        rule.setContent { MaterialTheme { key(generation) { SettingsNavHost(onClickBack = {}) } } }
        val rows = ArrayList<String>()
        val bad = ArrayList<String>()
        val entries = container.keys.sorted().map { k -> Triple(k, container[k]!!.title, container.routeOf(k)) }
        val states = listOf<Pair<String, Boolean?>>("asInstalled" to null, "allOn" to true, "allOff" to false)
            .filter { System.getenv("VB_JUMP_STATES")?.split(",")?.contains(it.first) ?: true }
        val outcome = HashMap<String, MutableList<String>>()
        val onScreen = HashMap<String, HashMap<String, Set<String>>>() // state -> route -> texts shown
        for ((state, on) in states) {
            setAllBooleans(on)
            val routes = (entries.mapNotNull { it.third } + allRoutes()).toSet()
            val shown = HashMap<String, Set<String>>()
            for (route in routes) { jump(route, null); shown[route] = texts() }
            onScreen[state] = shown
            for ((k, title, route) in entries) {
                val r = when {
                    route == null -> "no route"
                    jump(route, title) -> "found"
                    title in shown.getValue(route) -> "on screen but not lit"
                    else -> {
                        val elsewhere = shown.filter { title in it.value }.keys
                        if (elsewhere.isNotEmpty()) "WRONG SCREEN (the row is on ${elsewhere.joinToString("/")})" else "NOT FOUND (on no screen)"
                    }
                }
                outcome.getOrPut(k) { ArrayList() }.add("$state: $r")
            }
        }
        for ((k, title, route) in entries) {
            val o = outcome.getValue(k)
            rows.add("$k\t$title\t$route\t${o.joinToString(" | ")}")
            if (o.any { !it.endsWith(": found") }) bad.add("$k ($title, route $route): ${o.filter { !it.endsWith(": found") }.joinToString("; ")}")
        }
        System.getenv("VB_JUMP_TABLE")?.let { File(it).writeText(rows.joinToString("\n") + "\n") }
        System.getenv("VB_JUMP_ENTRIES")?.let { f -> File(f).writeText(entries.joinToString("") { "${it.first}\t${it.second}\n" }) }
        System.getenv("VB_JUMP_SCREENS")?.let { f -> File(f).writeText(onScreen.entries.joinToString("") { (s, m) -> m.entries.joinToString("") { (r, t) -> "$s\t$r\t${t.sorted().joinToString("\u001f")}\n" } }) }
        println("JUMP CENSUS entries ${entries.size}, mismatches ${bad.size}")
        bad.forEach { println("JUMP BAD $it") }
        assertTrue(bad.isEmpty(), "jumps that do not land on their row: ${bad.size}\n" + bad.joinToString("\n"))
    }
}
