// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import android.content.Context
import android.content.SharedPreferences
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The hidden switch of the previous-message shadow comparison (vb_prevmsg_shadow): with it off no request is ever drawn, whatever the sampling rate. */
@RunWith(RobolectricTestRunner::class)
class ShadowSwitchTest {
    private fun prefs(): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("shadow_switch_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test fun withTheSwitchOffNoRequestIsEverDrawn() {
        val p = prefs()
        p.edit().putBoolean(VbPredict.PREF_PREVMSG_SHADOW, false).putString("vb_shadow_sample_every", "1").commit()
        repeat(200) { assertFalse(VbPredict.shadowDraw(p) { 0 }, "even at one in one, even if the coin says yes") }
        p.edit().putString("vb_shadow_sample_every", "4").commit()
        repeat(50) { assertFalse(VbPredict.shadowDraw(p) { 0 }) }
    }

    @Test fun withTheSwitchOnTheSamplingRateDecides() {
        val p = prefs()
        assertFalse(VbPredict.shadowDraw(p) { 0 }, "absent: off since generation 1 (it only measures), whatever the coin says")
        p.edit().putBoolean(VbPredict.PREF_PREVMSG_SHADOW, true).commit()
        assertTrue(VbPredict.shadowDraw(p) { 0 }, "on: the coin says yes")
        assertFalse(VbPredict.shadowDraw(p) { 1 }, "on: the coin says no (the default is one in several)")
        p.edit().putBoolean(VbPredict.PREF_PREVMSG_SHADOW, true).putString("vb_shadow_sample_every", "1").commit()
        assertTrue(VbPredict.shadowDraw(p) { 3 }, "one in one: every request")
        var asked = 0
        p.edit().putString("vb_shadow_sample_every", "4").commit()
        assertTrue(VbPredict.shadowDraw(p) { asked = it; 0 }); assertEquals(4, asked)
        assertFalse(VbPredict.shadowDraw(p) { 2 })
    }

    @Test fun aSwitchThatIsNotABooleanCountsAsOffAndNoPreferencesAtAllIsTheDefault() {
        val p = prefs()
        p.edit().putString(VbPredict.PREF_PREVMSG_SHADOW, "false").putString("vb_shadow_sample_every", "1").commit()   // written with the wrong type by hand
        assertFalse(VbPredict.shadowDraw(p) { 0 })
        assertFalse(VbPredict.shadowDraw(null) { 0 }, "no preferences yet: the default (off)")
    }
}
