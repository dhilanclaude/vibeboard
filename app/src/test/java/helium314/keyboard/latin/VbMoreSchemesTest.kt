// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.typing.AutospaceExceptions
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** More URL schemes are left exactly as typed with URL detection on: mailto, tel, sms, geo, ftp, file, content, intent, market and any "scheme://". */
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
class VbMoreSchemesTest : VbInputHarness() {
    private fun typed(input: String): String { setText(""); type(input); return text }

    @Test fun `the known schemes get no space after the colon and are not corrected`() {
        FakeDictionary.typing["mailto"] = listOf(word("mail", 700000), word("mailer", 500000))
        FakeDictionary.typing["sms"] = listOf(word("sums", 700000), word("sees", 500000))
        FakeDictionary.typing["geo"] = listOf(word("get", 700000), word("go", 500000))
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        for (s in listOf("mailto:me@example.org", "tel:5551234", "sms:5551234", "ftp://example.org/a", "file:///tmp/a", "content://media/1", "intent://open", "market://details")) {
            assertEquals("see $s now ", typed("see $s now "), s)
        }
    }

    @Test fun `any other scheme with two slashes is left exactly as typed`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        assertEquals("open myapp://home/x now ", typed("open myapp://home/x now "))
        assertEquals("go svn+ssh://host/r now ", typed("go svn+ssh://host/r now "))
    }

    @Test fun `ordinary text after a colon is unchanged`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        assertEquals("Note: this ", typed("Note:this "))
        assertEquals("Path: /usr/bin ", typed("Path:/usr/bin "), "one slash after the colon keeps its space")
        assertEquals("Note: see the app ", typed("Note:see the app "))
    }

    /** Review 3: "Content:", "Market:" and "Intent:" are ordinary words; with URL detection on they lost the automatic space after their colon when they were made schemes. */
    @Test fun `an ordinary word that is also a scheme keeps the space after its colon`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        assertEquals("Content: this ", typed("Content:this "))
        assertEquals("Market: this ", typed("Market:this "))
        assertEquals("Intent: this ", typed("Intent:this "))
        assertEquals("see content://media/1 now ", typed("see content://media/1 now "), "and the scheme is still joined")
        assertEquals("see market://details now ", typed("see market://details now "))
    }

    @Test fun `coordinates and numbers of geo tel and sms keep their commas and periods`() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_URL_DETECTION, true) }
        assertEquals("see geo:48.1,11.5 now ", typed("see geo:48.1,11.5 now "))
        assertEquals("call tel:+1-555-0100 now ", typed("call tel:+1-555-0100 now "))
        assertTrue(AutospaceExceptions.isNumberAddress("geo:48")); assertFalse(AutospaceExceptions.isNumberAddress("geo:abc")); assertFalse(AutospaceExceptions.isNumberAddress("note:5"))
    }

    @Test fun `a scheme that is also a word is only left alone before its colon`() {
        assertTrue(AutospaceExceptions.isTypedScheme("tel", ":")); assertTrue(AutospaceExceptions.isTypedScheme("market", ":"))
        assertFalse(AutospaceExceptions.isTypedScheme("tel", " "), "a typed tel and a space is still corrected as before")
        assertFalse(AutospaceExceptions.isTypedScheme("tel")); assertFalse(AutospaceExceptions.isTypedScheme("file", "."))
        assertTrue(AutospaceExceptions.isTypedScheme("https", " "), "https stays exempt whatever follows")
    }

    @Test fun `the pure rules`() {
        assertTrue(AutospaceExceptions.looksLikeScheme("myapp")); assertTrue(AutospaceExceptions.looksLikeScheme("svn+ssh")); assertFalse(AutospaceExceptions.looksLikeScheme("9lives")); assertFalse(AutospaceExceptions.looksLikeScheme(""))
        assertTrue(AutospaceExceptions.joinsSchemeSlashes("a myapp: /")); assertFalse(AutospaceExceptions.joinsSchemeSlashes("a : /")); assertFalse(AutospaceExceptions.joinsSchemeSlashes("myapp:/"))
        for (s in listOf("mailto", "tel", "sms", "geo", "ftp", "file", "content", "intent", "market")) assertTrue(AutospaceExceptions.isTypedScheme(s, ":"), s)
        for (s in listOf("mailto", "tel", "sms", "geo", "ftp", "file")) assertTrue(AutospaceExceptions.noSpaceAfter(s, ':'.code), "colon of $s")
        for (s in listOf("content", "intent", "market")) assertFalse(AutospaceExceptions.noSpaceAfter(s, ':'.code), "colon of the ordinary word $s gets its space (joined when // follows)")
    }
}
