// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import helium314.keyboard.latin.utils.prefs
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The setup step "Let the keyboard choose" opens on what the person stored. */
@RunWith(RobolectricTestRunner::class)
class AutoSetupPreselectTest {
    private lateinit var prefs: android.content.SharedPreferences

    @Before fun fresh() {
        prefs = RuntimeEnvironment.getApplication().prefs()
        prefs.edit().clear().commit()
    }

    @Test fun firstTimeDefaultIsYes() {
        assertEquals(AutoSetup.YES, AutoSetup.initial(prefs))
    }

    @Test fun anExplicitOffStaysOffAndContinueDoesNotTurnItOn() {
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit()
        assertEquals(AutoSetup.NO, AutoSetup.initial(prefs))
        AutoSetup.apply(prefs, AutoSetup.initial(prefs))   // Continue with the preselected answer
        assertFalse(AutoSettings.enabled(prefs), "still off after Continue")
    }

    @Test fun aStoredOnIsYes() {
        prefs.edit().putBoolean(AutoSettings.PREF_ON, true).commit()
        assertEquals(AutoSetup.YES, AutoSetup.initial(prefs))
    }
}
