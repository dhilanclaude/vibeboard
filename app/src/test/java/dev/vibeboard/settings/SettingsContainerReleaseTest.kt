// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import android.content.ContextWrapper
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsContainer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** The static settings container lets go of a destroyed activity, and only of that one. */
@RunWith(RobolectricTestRunner::class)
class SettingsContainerReleaseTest {
    private val app: Context = RuntimeEnvironment.getApplication()

    @Test fun onlyTheContainerBuiltFromTheDestroyedOwnerIsReleased() {
        val first: Context = ContextWrapper(app); val second: Context = ContextWrapper(app)
        val a = SettingsContainer(first)
        SettingsActivity.settingsContainer = a
        SettingsActivity.releaseContainer(second)
        assertSame(a, SettingsActivity.settingsContainer, "another owner's destroy leaves it")
        val b = SettingsContainer(second)
        SettingsActivity.settingsContainer = b
        SettingsActivity.releaseContainer(first)   // the old activity is destroyed after the new one built its own
        assertSame(b, SettingsActivity.settingsContainer)
        SettingsActivity.releaseContainer(second)
        assertFailsWith<UninitializedPropertyAccessException> { SettingsActivity.settingsContainer }
    }
}
