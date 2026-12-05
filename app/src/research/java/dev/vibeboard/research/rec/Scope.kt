// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * Where the research recorder may record: ONLY in the typing test's own recording field of this very app, while a recorded session is armed. Nothing else, ever.
 * A field qualifies when ALL of these hold:
 *  1. the field belongs to this app (`EditorInfo.packageName`, set by the system, equals the app's own package);
 *  2. it carries the private marker of the armed session in `privateImeOptions` (`dev.vibeboard.research=<token>`; the token is made in memory when the person starts a
 *     recorded session and is forgotten when it ends, so a marker left over from an earlier session or put in by anything else does not match);
 *  3. it is not a password field of any kind (text, web, visible, number) and not marked "no personalized learning" (an incognito field).
 * A session must be armed (a token exists) for any field to qualify.
 */
object Scope {
    const val MARKER_KEY = "dev.vibeboard.research"

    fun marker(token: String) = "$MARKER_KEY=$token"

    /** the pure decision; [privateImeOptions] is the field's own string, [armedToken] the token of the session that is armed now (null: none) */
    fun allows(packageName: String?, ownPackage: String, privateImeOptions: String?, inputType: Int, imeOptions: Int, armedToken: String?): Boolean {
        if (armedToken.isNullOrEmpty() || packageName == null || packageName != ownPackage) return false
        if (!markerMatches(privateImeOptions, armedToken)) return false
        if (isPassword(inputType)) return false
        if (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return false
        return true
    }

    /** the options string is a comma-separated list; one entry must be exactly the marker of this token */
    fun markerMatches(privateImeOptions: String?, token: String): Boolean = privateImeOptions != null && privateImeOptions.split(',').any { it == marker(token) }

    fun isPassword(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val v = inputType and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT -> v == InputType.TYPE_TEXT_VARIATION_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> v == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }
}
