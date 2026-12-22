// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.FieldClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Shift keys with what you type": which field classes get the key movement without the machinery, by the switch and the key-target mode. */
class UrlMoveTest {
    @Test fun offByDefaultAndKeyIsStable() {
        assertFalse(KeyPriors.URL_MOVE_DEFAULT)
        assertEquals("vb_move_keys_in_url_fields", KeyPriors.URL_MOVE_PREF)
        assertFalse(KeyPriors.urlMove) // nothing is in play outside a field
    }

    @Test fun onlyClassesWithoutTheMachineryButWithARowTakePartWhenTheSwitchIsOnAndKeyTargetsOn() {
        val viaRow = setOf(FieldClass.PASSWORD, FieldClass.EMAIL, FieldClass.URI, FieldClass.OWN_APP, FieldClass.LOCKED, FieldClass.UNKNOWN)
        for (cls in FieldClass.values()) {
            for (on in listOf(false, true)) for (off in listOf(false, true)) {
                val want = cls in viaRow && on && !off
                assertEquals(want, KeyPriors.urlMoveWanted(cls, on, off), "$cls switch=$on keyTargetsOff=$off")
            }
        }
        // the classes with the machinery use classMove, never urlMove
        for (cls in listOf(FieldClass.NORMAL, FieldClass.NO_LEARNING, FieldClass.INCOGNITO)) {
            assertTrue(cls.machinery, "$cls")
            assertFalse(KeyPriors.urlMoveWanted(cls, true, false), "$cls")
        }
        for (cls in viaRow) assertTrue(KeyPriors.urlMoveWanted(cls, true, false), "$cls")
    }

    @Test fun aSearchMovesTheKeysOnlyInAnAddressFieldWithSearchesOnAndKeyTargetsOn() {
        for (cls in FieldClass.values()) for (search in listOf(false, true)) for (off in listOf(false, true)) {
            val want = cls == FieldClass.URI && search && !off
            assertEquals(want, KeyPriors.urlSearchWanted(cls, search, off), "$cls search=$search keyTargetsOff=$off")
            for (shift in listOf(false, true)) assertEquals(want, KeyPriors.fieldFlags(cls, false, shift, off, search).urlSearch, "$cls shift=$shift")
        }
        assertFalse(KeyPriors.fieldFlags(FieldClass.URI, true, true, false).urlSearch, "the search mode not given: none")
        assertFalse(KeyPriors.urlSearch || KeyPriors.urlSearching) // nothing is in play outside a field
    }

    @Test fun theSearchSwitchIsOnByDefaultAndWithItOffTheFlagsAreThoseBeforeThePullRequest() {
        assertTrue(KeyPriors.URL_SEARCH_DEFAULT)
        assertEquals("vb_url_search_moves", KeyPriors.URL_SEARCH_PREF)
        for (cls in FieldClass.values()) for (search in listOf(false, true)) for (off in listOf(false, true)) {
            // on: the rule of the pull request
            assertEquals(cls == FieldClass.URI && search && !off, KeyPriors.urlSearchWanted(cls, search, off, true), "on: $cls search=$search keyTargetsOff=$off")
            // off: never a search flag, whatever else holds ...
            assertFalse(KeyPriors.urlSearchWanted(cls, search, off, false), "off: $cls search=$search keyTargetsOff=$off")
            for (shape in listOf(false, true)) for (shift in listOf(false, true)) {
                // ... and the four other flags are exactly those of a field start without any search given (what main did before the pull request)
                assertEquals(KeyPriors.fieldFlags(cls, shape, shift, off), KeyPriors.fieldFlags(cls, shape, shift, off, search, false), "off: $cls shape=$shape shift=$shift")
            }
        }
    }

    @Test fun withTheSearchFlagNotSetTheKeysMoveOnlyWithTheFieldsOwnSwitchWhateverTheTextIs() {
        try {
            for (sw in listOf(false, true)) {
                KeyPriors.urlMove = sw; KeyPriors.urlSearch = false; KeyPriors.urlSearching = true   // the text is a search, the switch below the table is off
                assertEquals(sw, KeyPriors.urlMoveNow(), "field switch=$sw")
            }
        } finally { KeyPriors.urlMove = false; KeyPriors.urlSearch = false; KeyPriors.urlSearching = false }
    }

    @Test fun theKeysMoveWhileTheTextIsASearchOrWhenTheFieldsSwitchIsOn() {
        try {
            for (sw in listOf(false, true)) for (search in listOf(false, true)) for (searching in listOf(false, true)) {
                KeyPriors.urlMove = sw; KeyPriors.urlSearch = search; KeyPriors.urlSearching = searching
                assertEquals(sw || (search && searching), KeyPriors.urlMoveNow(), "switch=$sw search=$search searching=$searching")
            }
        } finally { KeyPriors.urlMove = false; KeyPriors.urlSearch = false; KeyPriors.urlSearching = false }
    }
}
