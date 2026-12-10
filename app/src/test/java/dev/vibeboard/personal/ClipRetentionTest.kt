// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.personal.ClipRetention.Retention
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "History retention time" as a number and a unit (ClipRetention), and how HeliBoard's old minutes key (121: no limit) is read and kept. */
@RunWith(RobolectricTestRunner::class)
class ClipRetentionTest {
    private val prefs by lazy { ApplicationProvider.getApplicationContext<Context>().prefs() }
    private val old = Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME

    @BeforeTest fun clean() { prefs.edit { clear() } }

    @Test fun aFreshInstallHasTenMinutes() {
        assertEquals(Retention(10, ClipRetention.MINUTES), ClipRetention.read(prefs))
        assertEquals(10L, ClipRetention.minutes(prefs))
    }

    @Test fun theOldKeysNoLimitIsNoLimitNotTwoHoursAndAMinute() {
        prefs.edit { putInt(old, 121) }
        assertEquals(ClipRetention.FOREVER, ClipRetention.read(prefs).unit)
        assertEquals(ClipRetention.NO_LIMIT, ClipRetention.minutes(prefs))
        prefs.edit { putInt(old, 0) }   // what HeliBoard 3.0 stored for no limit, if the upgrade step never ran
        assertEquals(ClipRetention.NO_LIMIT, ClipRetention.minutes(prefs))
    }

    @Test fun theOldKeysMinutesStayMinutes() {
        for (m in listOf(1, 30, 120)) {
            prefs.edit { putInt(old, m) }
            assertEquals(Retention(m, ClipRetention.MINUTES), ClipRetention.read(prefs))
        }
    }

    @Test fun theNewKeysWinOverTheOldOne() {
        prefs.edit { putInt(old, 121); putInt(ClipRetention.PREF_AMOUNT, 3); putString(ClipRetention.PREF_UNIT, ClipRetention.DAYS) }
        assertEquals(3L * 24 * 60, ClipRetention.minutes(prefs))
    }

    @Test fun everyUnitInMinutes() {
        assertEquals(5L, Retention(5, ClipRetention.MINUTES).minutes)
        assertEquals(5L * 60, Retention(5, ClipRetention.HOURS).minutes)
        assertEquals(5L * 1440, Retention(5, ClipRetention.DAYS).minutes)
        assertEquals(5L * 10080, Retention(5, ClipRetention.WEEKS).minutes)
        assertEquals(ClipRetention.NO_LIMIT, Retention(5, ClipRetention.FOREVER).minutes)
        assertEquals(9999L * 10080, Retention(ClipRetention.MAX_AMOUNT, ClipRetention.WEEKS).minutes, "the largest time fits easily")
    }

    @Test fun aWriteAlsoStoresTheOldKeyForBuildsThatReadOnlyThat() {
        ClipRetention.write(prefs, 90, ClipRetention.MINUTES)
        assertEquals(90, prefs.getInt(old, -5))
        ClipRetention.write(prefs, 2, ClipRetention.HOURS)
        assertEquals(120, prefs.getInt(old, -5), "two hours is the old slider's last time")
        ClipRetention.write(prefs, 1, ClipRetention.DAYS)
        assertEquals(121, prefs.getInt(old, -5), "more than the old key can hold: no limit there, so it keeps rather than deletes")
        assertEquals(Retention(1, ClipRetention.DAYS), ClipRetention.read(prefs))
        ClipRetention.write(prefs, 7, ClipRetention.FOREVER)
        assertEquals(121, prefs.getInt(old, -5))
        assertEquals(Retention(7, ClipRetention.FOREVER), ClipRetention.read(prefs), "the number is kept for when a unit is picked again")
    }

    @Test fun theDefaultRemovesEveryKey() {
        ClipRetention.write(prefs, 2, ClipRetention.WEEKS)
        ClipRetention.reset(prefs)
        assertFalse(prefs.contains(old) || prefs.contains(ClipRetention.PREF_AMOUNT) || prefs.contains(ClipRetention.PREF_UNIT))
        assertEquals(10L, ClipRetention.minutes(prefs))
    }

    @Test fun whatIsValid() {
        assertTrue(ClipRetention.valid(1, ClipRetention.MINUTES))
        assertTrue(ClipRetention.valid(9999, ClipRetention.WEEKS))
        assertFalse(ClipRetention.valid(0, ClipRetention.HOURS))
        assertFalse(ClipRetention.valid(10000, ClipRetention.DAYS))
        assertFalse(ClipRetention.valid(null, ClipRetention.DAYS), "an empty box")
        assertTrue(ClipRetention.valid(null, ClipRetention.FOREVER), "no limit needs no number")
        assertFalse(ClipRetention.valid(5, "months"))
    }

    @Test fun strangeStoredValuesFallBackToTheDefaults() {
        prefs.edit { putString(ClipRetention.PREF_UNIT, "months"); putInt(ClipRetention.PREF_AMOUNT, 0) }
        assertEquals(Retention(1, ClipRetention.MINUTES), ClipRetention.read(prefs))
    }
}
