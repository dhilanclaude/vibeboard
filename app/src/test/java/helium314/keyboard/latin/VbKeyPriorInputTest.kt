// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.engine.KeyPriors
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The input logic asks for the key prior of the next tap after every event, with the composing word and the previous words; never where it must not. */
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
class VbKeyPriorInputTest : VbInputHarness() {
    @BeforeTest fun on() {
        KeyPriors.resetForTest()
        KeyPriors.compute = { null }                 // the asks are what is checked here, not the decoder
        KeyPriors.runner = { it.run() }
        word("hello", 200); word("world", 200)
        latinIME.prefs().edit { putString(KeyPriors.MODE_PREF, "protected") }
        setInputType(InputType.TYPE_CLASS_TEXT)   // a new field reads the setting
    }

    @AfterTest fun off() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT }

    @Test fun everyEventAsksWithTheComposingWordAndThePreviousWords() {
        assertTrue(KeyPriors.enabled)
        type("hello wor")
        assertEquals(Pair("wor", listOf("hello")), KeyPriors.lastAsk)
        val before = KeyPriors.currentState()
        type("l")
        assertEquals("worl", KeyPriors.lastAsk!!.first)
        assertTrue(KeyPriors.currentState() > before, "each event is a new state")
        type("d ")
        assertEquals("", KeyPriors.lastAsk!!.first, "a word start")
        assertEquals("world", KeyPriors.lastAsk!!.second.last())
        backspace()
        assertTrue(KeyPriors.currentState() > before)
    }

    @Test fun theSwitchOffAsksNothing() {
        latinIME.prefs().edit { putString(KeyPriors.MODE_PREF, "off") }
        setInputType(InputType.TYPE_CLASS_TEXT)
        type("hello wor")
        assertNull(KeyPriors.lastAsk)
    }

    @Test fun aPasswordFieldAsksNothing() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        type("hello wor")
        assertNull(KeyPriors.lastAsk)
    }

    @Test fun incognitoAsksLikeAnOrdinaryField() {   // a private field: the key targets run, nothing is kept
        latinIME.prefs().edit { putBoolean(helium314.keyboard.latin.settings.Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        setInputType(InputType.TYPE_CLASS_TEXT)
        type("hello wor")
        assertEquals("wor", KeyPriors.lastAsk?.first)
    }
}
