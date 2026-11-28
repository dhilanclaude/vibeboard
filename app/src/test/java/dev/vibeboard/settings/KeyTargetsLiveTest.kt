// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.TapMode
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A change of the key-target switches in the settings must reach the live decision at once (the settings rows call VbCollect.refreshConfig, the same function
 * that every field start runs): every order of toggling ends in the mode the rows show, and KeyPriors.mode / enabled follow it.
 */
@RunWith(RobolectricTestRunner::class)
class KeyTargetsLiveTest {
    private val ctx = RuntimeEnvironment.getApplication()

    private fun live(): String = if (!KeyPriors.enabled) "off" else KeyPriors.mode.pref

    @Test
    fun everyOrderOfTogglingReachesTheLiveMode() {
        VbCollect.init(ctx)
        val prefs = ctx.prefs()
        prefs.edit().clear().commit()
        KeyPriors.setMode(TapMode.PROTECTED)
        fun after(step: String, change: () -> Unit, rowsShow: Pair<Boolean, String>, live: String) {
            change(); VbCollect.refreshConfig(ctx)
            assertEquals(rowsShow, KeyTargetsRow.master(prefs) to KeyTargetsRow.choice(prefs), "rows after $step")
            assertEquals(live, live(), "live mode after $step")
            assertEquals(live, KeyPriors.modeFrom(prefs).let { if (it == TapMode.OFF) "off" else it.pref }, "stored mode after $step")
        }
        after("start", {}, false to "protected", "off")
        after("master on", { KeyTargetsRow.setMaster(prefs, true) }, true to "protected", "protected")
        after("Protected off", { KeyTargetsRow.setChoice(prefs, "free") }, true to "free", "free")
        after("master off", { KeyTargetsRow.setMaster(prefs, false) }, false to "free", "off")
        after("Protected on while off", { KeyTargetsRow.setChoice(prefs, "protected") }, false to "protected", "off")
        after("master on again", { KeyTargetsRow.setMaster(prefs, true) }, true to "protected", "protected")
        after("Protected off", { KeyTargetsRow.setChoice(prefs, "free") }, true to "free", "free")
        after("Protected on", { KeyTargetsRow.setChoice(prefs, "protected") }, true to "protected", "protected")
        after("master off from protected", { KeyTargetsRow.setMaster(prefs, false) }, false to "protected", "off")
        after("master on", { KeyTargetsRow.setMaster(prefs, true) }, true to "protected", "protected")
    }
}
