// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.vibeboard.typing.CapsStore
import dev.vibeboard.typing.CorrStore
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Like the learner: the learned capitals and corrections that found the device locked at start are read again at the next field start. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbLockedStartRetryStoresTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @AfterTest fun tearDown() { CapsStore.resetForTest(); CorrStore.resetForTest() }

    @Test fun capitalsAndCorrectionsStartedWhileLockedAreReadAtTheNextFieldStart() {
        CapsStore.drainForTest(); CorrStore.drainForTest()
        CapsStore.resetForTest(); CorrStore.resetForTest()
        CapsStore.lockedForTest = true; CorrStore.lockedForTest = true
        CapsStore.init(latinIME); CorrStore.init(latinIME)
        CapsStore.drainForTest(); CorrStore.drainForTest()
        assertEquals(dev.vibeboard.collect.SecureStore.State.LOCKED, CapsStore.stateForTest(), "caps locked at start")
        assertEquals(dev.vibeboard.collect.SecureStore.State.LOCKED, CorrStore.stateForTest(), "corrections locked at start")

        CapsStore.lockedForTest = false; CorrStore.lockedForTest = false
        val ei = EditorInfo().also { it.inputType = InputType.TYPE_CLASS_TEXT }
        VbCollect.startField(latinIME, ei, Settings.getValues())
        CapsStore.drainForTest(); CorrStore.drainForTest()
        assertEquals(dev.vibeboard.collect.SecureStore.State.READY, CapsStore.stateForTest(), "caps read at the field start")
        assertEquals(dev.vibeboard.collect.SecureStore.State.READY, CorrStore.stateForTest(), "corrections read at the field start")
    }
}
