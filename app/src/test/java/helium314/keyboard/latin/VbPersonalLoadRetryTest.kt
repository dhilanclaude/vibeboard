// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.engine.predict.PersonalState
import dev.vibeboard.personal.PersonalPrefs
import dev.vibeboard.personal.VbPersonal
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The personal store's state as the next-word passes see it: not read yet (the keyboard started while the phone was still locked, or the file could not be read at
 * the first try) is "loading", not "empty", and it is read again when the next field starts instead of at the first save round, minutes later. Synthetic only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbPersonalLoadRetryTest : VbInputHarness() {
    @BeforeTest fun startedWhileLocked() {
        VbPersonal.resetForTest()
        latinIME.prefs().edit { putBoolean(PersonalPrefs.PREF, true); putBoolean(Settings.PREF_KEY_USE_PERSONALIZED_DICTS, true) }
        VbPersonal.inlineForTest = true
        VbPersonal.lockedForTest = true          // the keyboard starts while the phone is locked: the store file cannot be opened
        VbPersonal.init(latinIME)
        VbPersonal.lockedForTest = false         // then the phone is unlocked and a field starts; the retry is not made yet (in the app it is asynchronous)
        VbPersonal.loadRetryOffForTest = true
        setText("")
    }

    @AfterTest fun off() { VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest() }

    @Test fun aStoreNotReadAtStartIsLoadingNotEmptyAndIsReadWhenTheNextFieldStarts() {
        assertFalse(VbPersonal.importReady(), "not loaded")
        assertEquals(PersonalState.LOADING, VbPersonal.state(Settings.getValues()), "switched on here, not read: loading")
        assertFalse(VbPersonal.loadPending(), "the first read has ended: nothing is coming by itself")
        assertNull(VbPersonal.modelForUse())
        var ran = 0
        VbPersonal.whenLoaded(Runnable { ran++ })
        assertEquals(0, ran)
        VbPersonal.loadRetryOffForTest = false
        VbPersonal.startField()                  // the next field starts: the read is tried again
        assertTrue(VbPersonal.importReady(), "read again at the field start")
        assertEquals(PersonalState.READY, VbPersonal.state(Settings.getValues()))
        assertNotNull(VbPersonal.modelForUse())
        assertEquals(1, ran, "what waited for the store was told")
    }

    @Test fun waitingForAStoreWhoseFirstReadEndedStartsOneMoreTryAndSaysNothingIsComing() {
        var ran = 0
        VbPersonal.loadRetryOffForTest = false
        assertFalse(VbPersonal.waitForLoad(Runnable { ran++ }), "nothing to wait for: the first read is over")
        assertTrue(VbPersonal.importReady(), "but a retry was made, and it worked")
        assertTrue(VbPersonal.waitForLoad(Runnable { ran++ }), "loaded now")
        assertEquals(1, ran)
    }

    @Test fun aStoreSwitchedOffIsOffNotLoading() {
        VbPersonal.loadRetryOffForTest = false
        VbPersonal.startField()
        assertTrue(VbPersonal.importReady())
        VbPersonal.prefChanged(false)            // the user switched the personal predictions off
        assertEquals(PersonalState.OFF, VbPersonal.state(Settings.getValues()))
    }
}
