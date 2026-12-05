// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.FieldClass

/**
 * The typing test's own text field carries the private IME option [OPTION]. Fields of the keyboard's own app are otherwise left alone entirely (class OWN_APP: no collection,
 * no learning, AND no decoder or key-target machinery, which only fields of the classes with `machinery` get), so a test typed into such a field would measure the stock keyboard,
 * not Vibeboard. The marked field is treated like a field that asked for no learning (NO_LEARNING): the machinery runs exactly as in any ordinary field, and nothing is kept or learned
 * from it (the private gate), which is also right for fixed test phrases. Only the marker changes anything; the marker of another app means nothing (the own-package check comes first).
 */
object TypingTestMarker {
    const val OPTION = "dev.vibeboard.typingtest"

    /** the options string the test field sets: the marker, and, in a recorded session of the research build, that session's marker after it */
    fun options(extra: String? = null) = if (extra.isNullOrEmpty()) OPTION else "$OPTION,$extra"

    fun isTestField(ei: EditorInfo?): Boolean = ei?.privateImeOptions?.split(',')?.contains(OPTION) == true

    /** the class of a field of the keyboard's own app (password and e-mail fields were judged before this) */
    fun ownFieldClass(ei: EditorInfo?): FieldClass = if (isTestField(ei)) FieldClass.NO_LEARNING else FieldClass.OWN_APP
}
