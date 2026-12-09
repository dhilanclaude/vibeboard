// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import androidx.core.content.edit
import dev.vibeboard.settings.oldDefaults
import dev.vibeboard.typing.ForceAutocorrect
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The "Force autocorrect" toolbar key (dev.vibeboard.typing.ForceAutocorrect): autocorrection in fields that do not correct by themselves, until the keyboard closes. */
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
class VbForceAutocorrectTest : VbInputHarness() {
    @BeforeTest fun realDefaults() {
        latinIME.prefs().edit { clear(); oldDefaults() }
        FakeDictionary.defaultTyping = listOf(word("Monday", 700000), word("Money", 500000))
    }

    /** what the key does: switched, and the settings of the field made again */
    private fun tapKey() { ForceAutocorrect.toggle(); Settings.getInstance().vbReloadForCurrentField() }

    private val notCorrected = listOf(
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
    )

    private fun typedIn(inputType: Int, s: String = "monady "): String { setInputType(inputType); setText(""); type(s); return text }

    @Test fun `off by default and in no field before the key is tapped`() {
        assertFalse(ForceAutocorrect.isOn())
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, false) }   // a field that asked for no suggestions shows none
        for (f in notCorrected) assertEquals("monady ", typedIn(f), "inputType $f")
    }

    @Test fun `with the key on, fields that do not correct by themselves are corrected`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, false) }   // also where the field asked for no suggestions and none are shown
        setInputType(notCorrected[0]); tapKey()
        for (f in notCorrected) {
            setInputType(f)
            assertTrue(Settings.getValues().mAutoCorrectEnabled, "inputType $f")
            assertEquals("monday", typedIn(f).trimEnd(), "inputType $f")
        }
        assertEquals("monday ", typedIn(InputType.TYPE_CLASS_TEXT), "an ordinary field as before")
    }

    @Test fun `never a password field`() {
        tapKey()
        for (f in listOf(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            setInputType(f)
            assertFalse(Settings.getValues().mVbForcedAutocorrect, "inputType $f: the key does not apply (no suggestions are looked up in a password field either)")
            assertEquals("monady ", typedIn(f), "inputType $f")
        }
    }

    @Test fun `the main Autocorrect setting still has to be on`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_AUTO_CORRECTION, false) }
        tapKey()
        assertEquals("monady ", typedIn(notCorrected[0]))
        assertEquals("monady ", typedIn(InputType.TYPE_CLASS_TEXT))
    }

    @Test fun `it stays on from field to field and goes off when the keyboard closes`() {
        setInputType(notCorrected[0]); tapKey()
        assertEquals("monday", typedIn(notCorrected[2]).trimEnd(), "another field, the keyboard still open")
        latinIME.onWindowHidden()
        assertFalse(ForceAutocorrect.isOn())
        assertFalse(Settings.getValues().mVbForcedAutocorrect, "the field's own settings at once")
        assertEquals("monady ", typedIn(notCorrected[0]), "closed and opened again: off")
    }

    @Test fun `in an e-mail field that asked for no suggestions it wins over the addresses-only strip`() {
        val f = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setInputType(f)
        assertTrue(Settings.getValues().mVbEmailOnlyStrip, "without the key: the learned addresses alone (section 186)")
        assertEquals("monady ", typedIn(f))
        tapKey(); setInputType(f)
        assertFalse(Settings.getValues().mVbEmailOnlyStrip, "with it: the ordinary strip")
        assertEquals("monday", typedIn(f).trimEnd(), "and corrected")
    }

    @Test fun `a second tap switches it off`() {
        setInputType(notCorrected[0]); tapKey(); tapKey()
        assertFalse(Settings.getValues().mAutoCorrectEnabled)
        assertEquals("monady ", typedIn(notCorrected[0]))
    }
}
