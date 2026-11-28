// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The automatic "I" is English only: swiped words in another language keep their lower case ("i" is a word in Dutch and Italian). */
class SwipeLanguageTest {
    @Test fun theAutomaticIAppliesInEnglishOnly() {
        assertTrue(SwipeLanguage.autoI(true, Locale.US))
        assertTrue(SwipeLanguage.autoI(true, Locale.UK))
        assertFalse(SwipeLanguage.autoI(true, Locale("nl", "NL")))
        assertFalse(SwipeLanguage.autoI(true, Locale.GERMANY))
        assertFalse(SwipeLanguage.autoI(false, Locale.US), "the setting still decides in English")
    }
}
