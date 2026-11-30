// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The class a field declares by its input type. The values are what Firefox for Android (version 161) declared on an emulator: its own address bar, and inputs of
 * a web page (GeckoView reports a text input as the web-edit-text variation with the no-extract-UI flag in its options; a lone input in a form gets the Go action).
 */
class UrlFieldClassTest {
    private fun cls(inputType: Int) = VbCollect.variationClass(inputType)

    @Test fun fireFoxAddressBarIsAnAddressField() = assertEquals(FieldClass.URI, cls(0x11)) // imeOptions 0x2000002 (Go)

    @Test fun inputsOfAWebPageAreNotAddressFields() {
        assertNull(cls(0x480a1)) // a text input in a form (Go, options 0x12000002), with or without autocomplete / autocorrect attributes; the case of the editor trace
        assertNull(cls(0x480a1)) // a text input outside a form (options 0x12000001)
        assertNull(cls(0x4c0a1)) // a textarea (options 0x12000001)
        assertNull(cls(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT))
        assertNull(cls(0x0)) // the null type a GeckoView field starts with
    }

    @Test fun declaredVariationsDecide() {
        assertEquals(FieldClass.URI, cls(0x11)) // a page input of type url or search (declared like the bar)
        assertEquals(FieldClass.EMAIL, cls(0x21)) // type email
        assertEquals(FieldClass.EMAIL, cls(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
        assertNull(cls(InputType.TYPE_CLASS_NUMBER or 0x10)) // another class with a variation number that looks like the URI one
    }
}
