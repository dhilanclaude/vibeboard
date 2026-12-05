// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.FieldClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The typing test's field gets the decoder and key-target machinery (as a field that asks for no learning does); every other field of the app stays as it was. */
@RunWith(RobolectricTestRunner::class)
class TypingTestMarkerTest {
    private fun ei(options: String?) = EditorInfo().also { it.privateImeOptions = options }

    @Test fun theMarkedFieldHasTheMachineryAndKeepsNothing() {
        val c = TypingTestMarker.ownFieldClass(ei(TypingTestMarker.options()))
        assertEquals(FieldClass.NO_LEARNING, c); assertTrue(c.machinery); assertFalse(c.collected)
        assertTrue(TypingTestMarker.isTestField(ei(TypingTestMarker.options("dev.vibeboard.research=abc"))))
        assertTrue(TypingTestMarker.isTestField(ei("x=1," + TypingTestMarker.OPTION + ",y=2")))
    }

    @Test fun everyOtherFieldOfTheAppStaysOutsideTheMachinery() {
        for (o in listOf(null, "", "x=1", TypingTestMarker.OPTION + "x", "x" + TypingTestMarker.OPTION, "dev.vibeboard.research=abc")) {
            assertFalse("options $o", TypingTestMarker.isTestField(ei(o)))
            val c = TypingTestMarker.ownFieldClass(ei(o)); assertEquals(FieldClass.OWN_APP, c); assertFalse(c.machinery); assertFalse(c.collected)
        }
        assertEquals(FieldClass.OWN_APP, TypingTestMarker.ownFieldClass(null))
        assertEquals(TypingTestMarker.OPTION, TypingTestMarker.options(null)); assertEquals(TypingTestMarker.OPTION, TypingTestMarker.options(""))
    }
}
