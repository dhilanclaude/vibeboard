// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.text.InputType
import android.view.inputmethod.EditorInfo
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UrlFieldClassTest {
    private fun ei(pkg: String, type: Int, action: Int) = EditorInfo().apply { packageName = pkg; inputType = type; imeOptions = action }

    @Test fun addressBarOfAMozillaBrowserIsRecognizedWhateverVariationItDeclares() {
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, InputType.TYPE_TEXT_VARIATION_FILTER))
            assertTrue(VbCollect.isMozillaAddressBar(ei("org.mozilla.firefox", InputType.TYPE_CLASS_TEXT or v or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT, EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN)))
        assertTrue(VbCollect.isMozillaAddressBar(ei("org.mozilla.fenix.beta", InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_GO)))
    }

    @Test fun otherFieldsAreNot() {
        assertFalse(VbCollect.isMozillaAddressBar(ei("com.example.app", InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_GO)))
        assertFalse(VbCollect.isMozillaAddressBar(ei("org.mozilla.firefox", InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH)))
        assertFalse(VbCollect.isMozillaAddressBar(ei("org.mozilla.firefox", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, EditorInfo.IME_ACTION_GO)))
        assertFalse(VbCollect.isMozillaAddressBar(EditorInfo()))
    }
}
