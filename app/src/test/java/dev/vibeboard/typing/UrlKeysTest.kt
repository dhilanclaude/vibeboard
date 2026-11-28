// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals

class UrlKeysTest {
    @Test fun theSwitchIsOnByDefault() = assertEquals(true, UrlKeys.DEFAULT)

    @Test fun urlFieldWithTheSwitchOnReplacesTheCommaAndKeepsItInThePopup() {
        assertEquals(true, UrlKeys.commaReplaced(url = true, email = false, switchOn = true))
        assertEquals(true, UrlKeys.tldPopups(true, false, true, tldPref = true, tabletKeys = false))
        assertEquals(true, UrlKeys.commaInPopup(true, false, true, tabletKeys = false), "the comma stays reachable")
        // HeliBoard's own TLD switch off: the comma key is still replaced, so the comma is still in the popup of the replacing key
        assertEquals(true, UrlKeys.commaInPopup(true, false, true, tabletKeys = false))
        assertEquals(false, UrlKeys.tldPopups(true, false, true, tldPref = false, tabletKeys = false))
    }

    @Test fun urlFieldWithTheSwitchOffIsOrdinary() {
        assertEquals(false, UrlKeys.commaReplaced(url = true, email = false, switchOn = false))
        assertEquals(false, UrlKeys.tldPopups(true, false, false, tldPref = true, tabletKeys = false))
        assertEquals(false, UrlKeys.commaInPopup(true, false, false, tabletKeys = false))
    }

    @Test fun emailFieldsAreNotAffectedByTheSwitch() {
        for (on in listOf(true, false)) {
            assertEquals(true, UrlKeys.commaReplaced(false, true, on))
            assertEquals(true, UrlKeys.tldPopups(false, true, on, tldPref = true, tabletKeys = false))
        }
    }

    @Test fun ordinaryFieldsAreNeverChanged() {
        for (on in listOf(true, false)) {
            assertEquals(false, UrlKeys.commaReplaced(false, false, on))
            assertEquals(false, UrlKeys.tldPopups(false, false, on, tldPref = true, tabletKeys = false))
        }
    }

    @Test fun tabletLayoutsHaveTheirOwnCommaKey() {
        assertEquals(false, UrlKeys.tldPopups(true, false, true, tldPref = true, tabletKeys = true))
        assertEquals(false, UrlKeys.commaInPopup(true, false, true, tabletKeys = true))
    }
}
