// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The incognito icon says "nothing is learned here because of incognito". In a field that asks for no suggestions (and gets them anyway
 * with "Always show suggestions") nothing is learned either, but the icon would be wrong there.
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
class VbIncognitoIconTest : VbInputHarness() {
    private val flagged = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private val plain = InputType.TYPE_CLASS_TEXT

    @Test fun `overridden field - learning is off but the icon is hidden`() {
        setInputType(flagged)
        val sv = Settings.getValues()
        assertTrue(sv.mSuggestionsOverridden)
        assertTrue(sv.mIncognitoModeEnabled) // nothing is learned
        assertFalse(sv.showIncognitoIcon())
    }

    @Test fun `ordinary field - no icon, learning on`() {
        setInputType(plain)
        assertFalse(Settings.getValues().mIncognitoModeEnabled)
        assertFalse(Settings.getValues().showIncognitoIcon())
    }

    @Test fun `own incognito mode shows the icon in every kind of field`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }
        for (type in listOf(plain, flagged)) {
            setInputType(type)
            assertTrue(Settings.getValues().showIncognitoIcon(), "type $type")
            assertTrue(Settings.getValues().mIncognitoModeEnabled)
        }
    }

    @Test fun `a field that asks for no personalised learning shows the icon, also when it asks for no suggestions`() {
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        for (type in listOf(plain, flagged)) {
            setInputType(type)
            assertTrue(Settings.getValues().showIncognitoIcon(), "type $type")
        }
        ShadowInputMethodService.currentImeOptions = 0
    }

    @Test fun `password field shows the icon`() {
        setInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        assertTrue(Settings.getValues().showIncognitoIcon())
    }

    @Test fun `with always show suggestions off the field is no longer overridden - icon as before build 45`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_SHOW_SUGGESTIONS, false) }
        setInputType(flagged)
        assertFalse(Settings.getValues().mSuggestionsOverridden)
        assertEquals(Settings.getValues().mIncognitoModeEnabled, Settings.getValues().showIncognitoIcon())
    }
}
