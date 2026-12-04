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
 * THE INVARIANT OF "SHOW IN SETTINGS": every result the settings search lists jumps to its row, and the row lights up.
 *
 * Done on the real navigation graph with the real screens (SettingsNavHost composed in a unit test), for every result of an empty search, in three states of the stored
 * switches: as installed, every switch on, every switch off. A result's jump is made exactly as the result makes it (the route the container gives it, the title of the setting);
 * it passes when a row took the request and started to highlight (SettingsJump.litHook). A result of one of Vibeboard's screens (the result that opens the screen) passes when that
 * screen opens. Everything else is a mismatch, whatever its cause: a row that a parent switch hides, a row the screen does not have, a title that differs between the result and the
 * row, a row that is not a jump target, a route that names another screen.
 *
 * Nothing in this test lists screens or rows: a new setting, or a new screen with its list of rows (helium314.keyboard.settings.SettingsScreens), is covered by being in the search.
 * The table of what happened to each entry (entry, title, route, outcome per state) is written to the file named by VB_JUMP_TABLE; VB_JUMP_ENTRIES gets "key, title" per entry (for the
 * emulator sweep, scripts/acceptance/tools/jumpsweep.py); VB_JUMP_STATES limits the states (comma separated names).
 */
@RunWith(RobolectricTestRunner::class)
abstract class SettingsJumpTest(private val only: String?) {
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

    /**
     * How long one jump may take before it counts as "no row took the request": 8 s on an idle machine, times how much slower the machine runs right now (LoadScale). The jump
     * itself needs a few hundred milliseconds of the compose clock; on a machine that runs four test JVMs next to other builds the same frames take several times longer in
     * wall time, and a fixed 8 s ended a wait for a row that was about to light up. The limit only decides how long a real mismatch takes to show.
     */
    private fun limit(): Long = dev.vibeboard.testing.LoadScale.bound(8_000L)

    /** a fresh navigation host (starting at the main screen), then the jump of a search result; true when a row took the request and lit up (always true when [title] is null) */
    private fun jump(route: String, title: String?): Boolean {
        lit.clear()
        generation++
        rule.waitForIdle()
        val main = texts()
        // SettingsDestination.navigateTo hands the target to the navigation host as a 50 ms pulse (a timer on a real-time thread resets it): on a machine so busy that the host
        // does not compose within those 50 ms the request is lost and no screen opens, whatever the row is (seen once at load average 23 as "NOT A JUMP TARGET" for a row that
        // is on its screen). That is not what this test is about, so a request after which the main screen is still showing is made once more; a screen that opened without
        // lighting the row is a failure at once.
        // (the limit is measured BEFORE the request: the calibration computes on this thread, which is the one that composes the navigation host, and a request made before it
        // would have to survive its 50 ms)
        val lim = limit()
        for (attempt in 1..2) {
            SettingsDestination.navigateTo(route, title)
            val ok = tryJump(title, main, lim)
            if (ok || texts() != main) return ok
            println("JUMP RETRY $route / $title: the navigation request was lost (the main screen is still showing)")
            lit.clear()
        }
        return false
    }

    private fun tryJump(title: String?, main: Set<String>, lim: Long): Boolean {
        // (wall-clock limits are generous: the gate runs this next to a whole test suite)
        return try {
            if (title == null) {
                rule.waitUntil(timeoutMillis = lim) { texts() != main }; rule.waitForIdle()   // the screen is open ...
                // ... and drawn: a screen can fill in after it opened (a status read on another thread, a title composed in a second pass), so it counts as drawn when what it
                // shows has not changed over three reads in a row, 40 ms apart (on a busy machine a read at the first moment found a screen without its title and called it "wrong")
                var shown = texts(); var steady = 0; var tries = 0
                while (steady < 3 && tries++ < 100) { Thread.sleep(40); rule.waitForIdle(); val now = texts(); if (now == shown) steady++ else { shown = now; steady = 0 } }
            }
            else rule.waitUntil(timeoutMillis = lim) { title in lit }
            true
        } catch (_: Throwable) { println("JUMP NOSHOW title=$title"); false }
    }

    /**
     * Composing the real screens starts what they start in the app (a screen's first composition calls VbCollect.init, which starts the decoder shadow's lexicon build on its own
     * thread, with the Timing log): leave none of it behind for the tests that run after this one in the same JVM (DecoderLexiconRetryTest saw a build in flight and did not start its own).
     */
    @kotlin.test.AfterTest
    fun leaveNothingRunning() {
        SettingsJump.litHook = null
        helium314.keyboard.latin.utils.JniUtils.sHaveGestureLib = false
        try { context.prefs().edit().clear().commit(); dev.vibeboard.collect.VbCollect.refreshConfig(context) } catch (_: Throwable) {} // the settings the states left in the live configuration
        dev.vibeboard.shadow.DecoderShadow.awaitBuilderForTest()
        dev.vibeboard.shadow.DecoderShadow.nowForTest = null
        dev.vibeboard.shadow.DecoderShadow.resetRetryForTest()
        dev.vibeboard.shadow.DecoderShadow.setAppForTest(null)
        dev.vibeboard.shadow.DecoderShadow.reset()
        dev.vibeboard.collect.Timing.log = null
    }

    @Test
    fun everySearchResultJumpsToItsRow() {
        helium314.keyboard.latin.utils.JniUtils.sHaveGestureLib = true // as on a phone: the gesture typing screen exists
        SettingsJump.litHook = { lit.add(it) }
        val container = SettingsContainer(context)
        SettingsActivity.settingsContainer = container
        rule.setContent { MaterialTheme { key(generation) { SettingsNavHost(onClickBack = {}) } } }
        val screenOfEntry = VbScreen.values().associateBy { it.entryKey }
        val states = listOf<Pair<String, Boolean?>>("asInstalled" to null, "allOn" to true, "allOff" to false)
            .filter { (only == null || it.first == only) && (System.getenv("VB_JUMP_STATES")?.split(",")?.contains(it.first) ?: true) }
        val results = container.filter("").map { Triple(it.key, it.title, container.routeOf(it.key)) }
        val outcome = HashMap<String, MutableList<String>>()
        val onScreen = HashMap<String, HashMap<String, Set<String>>>() // state -> route -> texts shown
        for ((state, on) in states) {
            setAllBooleans(on)
            val shown = HashMap<String, Set<String>>()
            for (route in results.mapNotNull { it.third }.toSet()) { jump(route, null); shown[route] = texts() }
            onScreen[state] = shown
            for ((k, title, route) in results) {
                val r = when {
                    route == null -> "NO ROUTE (no screen lists the row)"
                    jump(route, title) -> "found"
                    screenOfEntry[k]?.let { s -> s.route == route && context.getString(s.title) in shown.getValue(route) } == true -> "found" // the result that opens a screen
                    title in shown.getValue(route) -> "NOT A JUMP TARGET (the row is on the screen, nothing lit up)"
                    else -> {
                        val elsewhere = shown.filter { title in it.value }.keys
                        if (elsewhere.isNotEmpty()) "WRONG SCREEN (the row is on ${elsewhere.joinToString("/")})" else "NOT FOUND (on no screen)"
                    }
                }
                outcome.getOrPut(k) { ArrayList() }.add("$state: $r")
            }
        }
        val rows = ArrayList<String>()
        val bad = ArrayList<String>()
        for ((k, title, route) in results) {
            val o = outcome.getValue(k)
            rows.add("$k\t$title\t$route\t${o.joinToString(" | ")}")
            if (o.any { !it.endsWith(": found") }) bad.add("$k ($title, route $route): ${o.filter { !it.endsWith(": found") }.joinToString("; ")}")
        }
        System.getenv("VB_JUMP_TABLE")?.let { File(it).writeText(rows.joinToString("\n") + "\n") }
        System.getenv("VB_JUMP_ENTRIES")?.let { f -> File(f).writeText(results.joinToString("") { "${it.first}\t${it.second}\n" }) }
        println("JUMP TEST results ${results.size}, mismatches ${bad.size}")
        bad.forEach { println("JUMP BAD $it") }
        assertTrue(results.size > 250, "only ${results.size} search results: did the search change?")
        assertTrue(bad.isEmpty(), "jumps that do not land on their row: ${bad.size}\n" + bad.joinToString("\n"))
    }
}

// One class per state of the stored switches (the test above runs the states it is given): the three run in parallel test JVMs, 3.8 minutes each instead of 10.6 in a row.
// (VB_JUMP_STATES still limits the states inside a class.) A new state belongs in the list in the test body AND gets its class here.
@RunWith(RobolectricTestRunner::class)
class SettingsJumpAsInstalledTest : SettingsJumpTest("asInstalled")

@RunWith(RobolectricTestRunner::class)
class SettingsJumpAllOnTest : SettingsJumpTest("allOn")

@RunWith(RobolectricTestRunner::class)
class SettingsJumpAllOffTest : SettingsJumpTest("allOff")
