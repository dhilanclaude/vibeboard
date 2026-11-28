// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.KeyLabels
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.TapMode
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The key targets rows: a change of the mode in the settings reaches the live decision at once (the row calls VbCollect.refreshConfig, the function that every
 * field start runs too), and the one "Move key labels" switch maps onto the two stored label switches without changing anybody's picture.
 */
@RunWith(RobolectricTestRunner::class)
class KeyTargetsLiveTest {
    private val ctx = RuntimeEnvironment.getApplication()

    private fun live(): String = if (!KeyPriors.enabled) "off" else KeyPriors.mode.pref

    @Test
    fun everyOrderOfChangingTheModeReachesTheLiveMode() {
        VbCollect.init(ctx)
        val prefs = ctx.prefs()
        prefs.edit().clear().commit()
        assertTrue(KeyTargets.modes().first() == "off" && KeyTargets.modes()[1] == "protected" && KeyTargets.modes().last() == "free", "${KeyTargets.modes()}")
        val order = listOf("protected", "free", "off", "protected", "off", "free", "protected", "free", "free", "off")
        for (m in order) {
            prefs.edit().putString(KeyPriors.MODE_PREF, m).commit()   // what the selector writes
            VbCollect.refreshConfig(ctx)
            assertEquals(m, live(), "live mode after choosing $m")
            assertEquals(m, KeyTargets.mode(prefs), "stored mode after choosing $m")
        }
    }

    @Test
    fun oneMoveKeyLabelsSwitchOverTheTwoStoredOnes() {
        VbCollect.init(ctx)
        val prefs = ctx.prefs()
        // an upgrade: the stored switches are whatever the old rows left; the one row shows the value of the active mode's key, so the picture is unchanged
        for (pro in listOf(false, true)) for (free in listOf(false, true)) for (m in listOf("protected", "free")) {
            prefs.edit().clear().putString(KeyPriors.MODE_PREF, m).putBoolean(KeyPriors.LABELS_PROTECTED_PREF, pro).putBoolean(KeyPriors.LABELS_FREE_PREF, free).commit()
            VbCollect.refreshConfig(ctx)
            val expected = if (m == "protected") pro else free
            assertEquals(expected, KeyTargets.labelsOn(prefs), "row at an upgrade: mode $m protected=$pro free=$free")
            assertEquals(expected, KeyLabels.enabled, "labels drawn: mode $m protected=$pro free=$free")
        }
        // nothing stored: Balanced (generation 1), labels on in every mode
        prefs.edit().clear().commit(); assertEquals(true, KeyTargets.labelsOn(prefs))
        prefs.edit().putString(KeyPriors.MODE_PREF, "protected").commit(); assertEquals(true, KeyTargets.labelsOn(prefs))
        prefs.edit().putString(KeyPriors.MODE_PREF, "free").commit(); assertEquals(true, KeyTargets.labelsOn(prefs))
        // the switch writes both stored keys: the mode can change afterwards and the labels stay as the user chose
        prefs.edit().putString(KeyPriors.MODE_PREF, "protected").commit()
        KeyTargets.setLabels(prefs, true)
        assertEquals(true, prefs.getBoolean(KeyPriors.LABELS_PROTECTED_PREF, false)); assertEquals(true, prefs.getBoolean(KeyPriors.LABELS_FREE_PREF, false))
        prefs.edit().putString(KeyPriors.MODE_PREF, "free").commit(); assertEquals(true, KeyTargets.labelsOn(prefs))
        KeyTargets.setLabels(prefs, false); prefs.edit().putString(KeyPriors.MODE_PREF, "protected").commit(); assertEquals(false, KeyTargets.labelsOn(prefs))
        // off: nothing moves
        prefs.edit().putString(KeyPriors.MODE_PREF, "off").commit(); KeyTargets.setLabels(prefs, true); assertEquals(false, KeyTargets.labelsOn(prefs))
    }
}
