// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.activity.compose.setContent
import androidx.test.ext.junit.rules.ActivityScenarioRule
import helium314.keyboard.latin.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Turning the phone recreates the settings activity (it does not handle the configuration change itself). A typing test session of minutes must go on: found by bug hunt 18,
 * where the screen was back at its start page with the session gone after a turn in the middle of a phrase.
 */
@RunWith(RobolectricTestRunner::class)
class TypingTestRotationTest {
    @get:Rule val rule: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity> = createAndroidComposeRule<ComponentActivity>()
    private val context: Context = RuntimeEnvironment.getApplication()

    @After fun clean() { TypingTestHolder.state = null }

    private fun show() = rule.activity.setContent { MaterialTheme { TypingTestScreen(onClickBack = {}) } }

    @Test fun aSessionInProgressSurvivesTheActivityBeingMadeAgain() {
        TypingTestHolder.state = null
        show()
        rule.onNodeWithText(context.getString(R.string.vb_tt_start)).performClick()
        rule.waitForIdle()
        val st = TypingTestHolder.state!!
        assertEquals(1, st.phase); assertNotNull(st.run)
        val run = st.run
        rule.activityRule.scenario.recreate()       // the turn of the phone
        rule.waitForIdle()
        show()
        rule.waitForIdle()
        val after = TypingTestHolder.state!!
        assertEquals("the session must still be in progress", 1, after.phase)
        assertEquals("the same session", run, after.run)
        rule.onNodeWithText(context.getString(R.string.vb_tt_next)).assertExists()   // the typing page, not the start page
    }

    @Test fun leavingTheScreenEndsTheSession() {
        TypingTestHolder.state = null
        show()
        rule.onNodeWithText(context.getString(R.string.vb_tt_start)).performClick()
        rule.waitForIdle()
        assertNotNull(TypingTestHolder.state)
        rule.activity.setContent { }                // the screen is left (no configuration change)
        rule.waitForIdle()
        assertNull("a session of a screen that was left must not come back", TypingTestHolder.state)
    }
}
