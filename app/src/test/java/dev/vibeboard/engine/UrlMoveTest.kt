// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.FieldClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Move keys in address fields": which field classes get the key movement of ordinary fields, by the switch and the key-target mode. */
class UrlMoveTest {
    @Test fun offByDefaultAndKeyIsStable() {
        assertFalse(KeyPriors.URL_MOVE_DEFAULT)
        assertEquals("vb_move_keys_in_url_fields", KeyPriors.URL_MOVE_PREF)
        assertFalse(KeyPriors.urlMove) // nothing is in play outside a field
    }

    @Test fun onlyAddressFieldsWithTheSwitchOnAndKeyTargetsOn() {
        for (cls in FieldClass.values()) {
            for (on in listOf(false, true)) for (off in listOf(false, true)) {
                val want = cls == FieldClass.URI && on && !off
                assertEquals(want, KeyPriors.urlMoveWanted(cls, on, off), "$cls switch=$on keyTargetsOff=$off")
            }
        }
        // e-mail, password and the other classes never take part; ordinary fields do not need it (their machinery runs anyway)
        for (cls in listOf(FieldClass.EMAIL, FieldClass.PASSWORD, FieldClass.NORMAL, FieldClass.LOCKED, FieldClass.OWN_APP, FieldClass.NO_LEARNING, FieldClass.INCOGNITO, FieldClass.UNKNOWN))
            assertFalse(KeyPriors.urlMoveWanted(cls, true, false), "$cls")
        assertTrue(KeyPriors.urlMoveWanted(FieldClass.URI, true, false))
    }
}
