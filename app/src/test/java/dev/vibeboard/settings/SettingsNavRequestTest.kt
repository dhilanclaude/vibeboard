// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The request to open a settings screen ("Show in settings", a row that opens a screen) waits until the navigation host has taken it: it used to be a 50 ms pulse that a timer reset, so a
 * host that did not compose within those 50 ms (a stalled main thread) never saw it. And a request that nobody took is gone when settings are left, so it cannot fire the next time they open.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsNavRequestTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun texts(): Set<String> {
        val out = HashSet<String>()
        fun walk(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { out.add(it.text) }
            n.children.forEach(::walk)
        }
        walk(rule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        return out
    }

    @BeforeTest fun setUp() {
        context.prefs().edit().clear().commit()
        SettingsActivity.settingsContainer = SettingsContainer(context)
        SettingsDestination.clearPending()
    }

    @AfterTest fun leaveNothingRunning() {
        SettingsDestination.clearPending()
        SettingsJump.litHook = null
        try { context.prefs().edit().clear().commit(); dev.vibeboard.collect.VbCollect.refreshConfig(context) } catch (_: Throwable) {}
        dev.vibeboard.shadow.DecoderShadow.awaitBuilderForTest()
        dev.vibeboard.shadow.DecoderShadow.nowForTest = null
        dev.vibeboard.shadow.DecoderShadow.resetRetryForTest()
        dev.vibeboard.shadow.DecoderShadow.setAppForTest(null)
        dev.vibeboard.shadow.DecoderShadow.reset()
        dev.vibeboard.collect.Timing.log = null
    }

    @Test fun aRequestWaitsForAHostThatDoesNotComposeForFarLongerThanTheOldPulse() {
        rule.setContent { MaterialTheme { SettingsNavHost(onClickBack = {}) } }
        rule.waitForIdle()
        val main = texts()
        rule.mainClock.autoAdvance = false          // no frame runs: the host cannot take the request
        SettingsDestination.navigateTo(SettingsDestination.About)
        Thread.sleep(500)                           // ten times the old pulse (the request used to be reset after 50 ms, before any frame saw it)
        assertTrue(SettingsDestination.navRequest.value != null, "still waiting for the host")
        rule.mainClock.autoAdvance = true
        rule.waitUntil(timeoutMillis = 60_000) { texts() != main }
        rule.waitForIdle()
        assertTrue(texts() != main, "the screen opened")
        assertNull(SettingsDestination.navRequest.value, "and the request was taken")
    }

    @Test fun twoRequestsForTheSameScreenAreTwoRequests() {
        rule.setContent { MaterialTheme { SettingsNavHost(onClickBack = {}) } }
        rule.waitForIdle()
        SettingsDestination.navigateTo(SettingsDestination.About)
        rule.waitUntil(timeoutMillis = 60_000) { SettingsDestination.navRequest.value == null }
        val first = SettingsDestination.navRequest.value
        SettingsDestination.navigateTo(SettingsDestination.About)
        val second = SettingsDestination.navRequest.value
        assertTrue(second != null && second !== first, "a new request object each time")
        rule.waitUntil(timeoutMillis = 60_000) { SettingsDestination.navRequest.value == null }
    }

    @Test fun aRequestNobodyTookIsGoneWhenSettingsAreLeft() {
        var shown by mutableStateOf(true)
        rule.setContent { MaterialTheme { if (shown) SettingsNavHost(onClickBack = {}) } }
        rule.waitForIdle()
        val main = texts()
        rule.mainClock.autoAdvance = false
        SettingsDestination.navigateTo(SettingsDestination.About, "Version")   // pending, with a jump to a row
        assertTrue(SettingsDestination.navRequest.value != null)
        shown = false                                                           // settings are left before the host took it
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertNull(SettingsDestination.navRequest.value, "nothing is left waiting")
        assertNull(SettingsJump.target.value, "and no jump to a row either")
        shown = true                                                            // the next time settings open, normally
        rule.waitForIdle()
        assertEquals(main, texts(), "they open on the main screen: the old request did not fire")
        assertNull(SettingsDestination.navRequest.value)
    }
}
