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
}
