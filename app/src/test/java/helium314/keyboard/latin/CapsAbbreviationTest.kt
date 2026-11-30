// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.TextUtils
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.settings.SpacingAndPunctuations
import helium314.keyboard.latin.utils.AbbreviationsEn
import helium314.keyboard.latin.utils.CapsModeUtils
import helium314.keyboard.latin.utils.OldCapsModeUtils
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Auto-capitalization after an abbreviation: "Main St. is" stays as typed, "He left. Then" still gets its capital. Table-driven, all text synthetic.
 * The rule (English locales only): a period + space is a sentence end unless the word before it is in [AbbreviationsEn] (title, street word, month, weekday, "etc."/"vs."...) or is a single capital
 * letter other than "I" (an initial). Everything else, and every other language, is what the keyboard did before (compared with a verbatim copy of the old function).
 */
@RunWith(RobolectricTestRunner::class)
class CapsAbbreviationTest {
    private val S = TextUtils.CAP_MODE_SENTENCES
    private val ALL = TextUtils.CAP_MODE_CHARACTERS or TextUtils.CAP_MODE_WORDS or TextUtils.CAP_MODE_SENTENCES
    private fun sp(locale: Locale) = SpacingAndPunctuations(ApplicationProvider.getApplicationContext<App>().resources, false, locale)
    private fun capital(text: String, locale: Locale = Locale.US, space: Boolean = false) = CapsModeUtils.getCapsMode(text, ALL, sp(locale), space) and S != 0

    // text before the cursor, whether the next word gets a sentence capital
    private val table = listOf(
        // street words (the case that was reported) and the others
        "Main St. " to false, "Fifth Ave. " to false, "Sunset Blvd. " to false, "Oak Rd. " to false, "12 Elm Ct. " to false, "Apt. " to false, "Ste. " to false,
        // titles
        "Mr. " to false, "Mrs. " to false, "Ms. " to false, "Dr. " to false, "I asked Prof. " to false, "Hello, Sgt. " to false, "Rev. " to false, "St. " to false, "Gov. " to false,
        // case does not matter
        "main st. " to false, "MR. " to false, "dr. " to false,
        // initials
        "J. " to false, "J. K. " to false, "Harry S. " to false, "by A. " to false,
        // general abbreviations, months, weekdays
        "Apples, pears, etc. " to false, "Cats vs. " to false, "Inc. " to false, "Ltd. " to false, "approx. " to false, "On Mon. " to false, "in Sept. " to false, "Dec. " to false, "Vol. " to false,
        // abbreviations with periods inside were never sentence ends
        "e.g. " to false, "i.e. " to false, "U.S. " to false, "a.m. " to false,
        // a real sentence end
        "He left. " to true, "It works. " to true, "Mississippi. " to true, "Is it? " to true, "Stop! " to true, "The end. " to true,
        // words that look like abbreviations but end sentences
        "I said no. " to true, "so do I. " to true, "He sat. " to true, "Wait a sec. " to true, "She may. " to true, "a ripe fig. " to true, "the sun. " to true, "He did it in. " to true,
        // glued to a digit, or not a word at all
        "1st. " to true, "see page 5. " to true, "3. " to true, "Hello... " to true,
        // before a letter-run longer than the longest entry
        "Christopher. " to true,
        // sentence start after a line break or at the start of the field is unchanged
        "Done.\n" to true, "" to true, "Dr. Smith.\n" to true,
    )

    @Test fun theTableInEnglish() {
        for ((text, want) in table) assertEquals(want, capital(text), "'$text'")
        for ((text, want) in table) assertEquals(want, capital(text, Locale.UK), "UK '$text'")
        for ((text, want) in table) assertEquals(want, capital(text, Locale("en", "AU")), "AU '$text'")
    }

    @Test fun withTheAutomaticSpaceInsteadOfTheTypedOne() {
        // the keyboard's phantom space after the period counts as the space (hasSpaceBefore)
        for ((text, want) in table.filter { it.first.endsWith(". ") }) assertEquals(want, capital(text.dropLast(1), space = true), "phantom '$text'")
    }

    @Test fun otherLanguagesKeepTheGenericRule() {
        val de = Locale.GERMANY; val fr = Locale.FRANCE; val tr = Locale("tr", "TR")
        for (locale in listOf(de, fr, tr)) for (text in listOf("Main St. ", "Mr. ", "J. ", "etc. ", "vs. ", "Dr. ", "Hauptstr. "))
            assertEquals(OldCapsModeUtils.getCapsMode(text, ALL, sp(locale), false) and S != 0, capital(text, locale), "$locale '$text'")
    }

    @Test fun outsideTheListNothingChangedFromTheOldFunction() {
        // every text without an abbreviation word before a period: the old function's answer in every mode, in English and elsewhere
        val texts = listOf("", " ", "hello", "hello ", "Hello. ", "Hello.", "Hello? ", "Hello! ", "a\nb", "hello\n", "\"Hi.\" ", "(Hello. ", "x. y", "3. ", "see www.site.com", "tab\t", "a. b. c. ", "He left. ", "Done. ")
        var n = 0
        for (locale in listOf(Locale.US, Locale.UK, Locale.GERMANY, Locale.FRANCE)) {
            val s = sp(locale)
            for (text in texts) for (space in listOf(false, true)) for (req in listOf(S, ALL, TextUtils.CAP_MODE_WORDS, TextUtils.CAP_MODE_CHARACTERS, 0)) {
                assertEquals(OldCapsModeUtils.getCapsMode(text, req, s, space), CapsModeUtils.getCapsMode(text, req, s, space), "$locale '$text' space $space req $req")
                n++
            }
        }
        assertTrue(n > 300)
    }

    @Test fun theListItself() {
        val e = AbbreviationsEn.entries()
        // entries are lower case, short, and words that end real sentences are not in it
        assertTrue(e.all { it == it.lowercase() && it.length in 1..6 && it.all(Char::isLetter) })
        for (w in listOf("no", "sat", "sun", "wed", "rep", "min", "max", "in", "may", "sec", "fig", "ref", "i", "a")) assertFalse(w in e, w)
        for (w in listOf("mr", "mrs", "dr", "st", "ave", "etc", "vs", "jan", "dec")) assertTrue(w in e, w)
        // single letters: capitals are initials except I; a lower-case letter is one only where listed (p for page)
        assertTrue(AbbreviationsEn.isAbbreviation("Q", 0, 1)); assertFalse(AbbreviationsEn.isAbbreviation("I", 0, 1)); assertFalse(AbbreviationsEn.isAbbreviation("a", 0, 1)); assertTrue(AbbreviationsEn.isAbbreviation("p", 0, 1))
        assertFalse(AbbreviationsEn.isAbbreviation("Abcdefgh", 0, 8))
    }
}
