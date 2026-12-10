// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.personal.ClipRetention
import dev.vibeboard.personal.ClipRetention.Retention
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.preferences.ClipRetentionPreference
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The "History retention time" row: a number box with a unit drop-down (min, hr, d, wk, no limit) in a dialog; the number is grayed out for no limit. */
@RunWith(RobolectricTestRunner::class)
class ClipRetentionPreferenceTest {
    @get:Rule val rule = createComposeRule()
    private val prefs by lazy { ApplicationProvider.getApplicationContext<Context>().prefs() }
    private var confirmed = 0

    @BeforeTest fun clean() { prefs.edit { clear() } }

    private fun show() {
        rule.setContent { MaterialTheme { ClipRetentionPreference("History retention time") { confirmed++ } } }
        rule.onNodeWithText("10 min").assertExists("the row shows the time")
        rule.onNodeWithText("History retention time").performClick()
    }
    private fun pickUnit(from: String, to: String) {
        rule.onNodeWithText(from, useUnmergedTree = true).performClick()
        rule.onNodeWithText(to).performClick()
    }

    @Test fun aNumberAndAUnitAreStoredOnOk() {
        show()
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNode(hasSetTextAction()).performTextInput("3")
        pickUnit("min", "d")
        rule.onNodeWithText("OK").performClick()
        assertEquals(Retention(3, ClipRetention.DAYS), ClipRetention.read(prefs))
        assertEquals(121, prefs.getInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, 0))
        assertEquals(1, confirmed)
        rule.onNodeWithText("3 d").assertExists("the row shows the new time")
    }

    @Test fun noLimitGraysOutTheNumber() {
        show()
        rule.onNodeWithTag("vb_clip_retention_amount").assertIsEnabled()
        pickUnit("min", "∞")
        rule.onNodeWithTag("vb_clip_retention_amount").assertIsNotEnabled()
        rule.onNodeWithText("OK").performClick()
        assertEquals(Retention(10, ClipRetention.FOREVER), ClipRetention.read(prefs))
        rule.onNodeWithText("No limit").assertExists()
    }

    @Test fun anEmptyOrZeroNumberCannotBeConfirmedAndNothingIsStoredBeforeOk() {
        show()
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNodeWithText("OK").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextInput("0")
        rule.onNodeWithText("OK").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNode(hasSetTextAction()).performTextInput("1")
        assertEquals(false, prefs.contains(ClipRetention.PREF_AMOUNT), "a number half typed removes no clips")
        assertEquals(0, confirmed)
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(Retention(10, ClipRetention.MINUTES), ClipRetention.read(prefs))
    }

    @Test fun anOldNoLimitShowsAsNoLimitAndDefaultGoesBackToTenMinutes() {
        prefs.edit { putInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, 121) }
        rule.setContent { MaterialTheme { ClipRetentionPreference("History retention time") { confirmed++ } } }
        rule.onNodeWithText("No limit").assertExists("HeliBoard's 121 is no limit, not 121 minutes")
        rule.onNodeWithText("History retention time").performClick()
        rule.onNodeWithTag("vb_clip_retention_amount").assertIsNotEnabled()
        rule.onNodeWithText("Default").performClick()
        assertEquals(Retention(10, ClipRetention.MINUTES), ClipRetention.read(prefs))
        assertEquals(false, prefs.contains(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME))
        assertEquals(1, confirmed)
    }
}
