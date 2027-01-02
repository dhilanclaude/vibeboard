// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import helium314.keyboard.latin.settings.SettingsValues

/**
 * Whether a copied text may go into the clipboard history: never while the keyboard serves a password field, a field that asked for no personalized learning, or a
 * field in incognito (the user's incognito switch, "always incognito", a field that asked for no suggestions), and never a clip that the app that copied it marked as
 * sensitive. The same fields where the personal store records nothing ([VbPersonal.allowed]). The field is the one the keyboard is serving when the clip changes.
 *
 * "Keep clips copied in incognito fields" (`vb_clip_private_fields`, off by default, [privateFields]) lets the incognito and no-learning fields record like ordinary
 * ones. A password field and a clip marked as sensitive stay out whatever it says. Only the clipboard history follows it: nothing else is learned in those fields.
 * "Ignore the sensitive mark" ([SensitiveClipApps], off by default) lets a clip marked as sensitive record like any other, except from the apps checked in its list.
 *
 * There is no state in between: a copy that may not be recorded changes nothing in the history, also when its text is in it already (it is not moved to the top).
 */
object ClipRule {
    /** "Ask before clearing the clipboard" (`vb_clip_confirm_clear`): the clear button of the clipboard view asks first */
    const val DEFAULT_CONFIRM_CLEAR = true

    const val DEFAULT_PRIVATE_FIELDS = false

    @JvmStatic fun mayRecord(incognito: Boolean, noLearning: Boolean, password: Boolean, sensitiveClip: Boolean?, privateFields: Boolean = DEFAULT_PRIVATE_FIELDS): Boolean =
        !password && sensitiveClip != true && (privateFields || (!incognito && !noLearning))

    /**
     * [mayRecord] for the field of [sv]; with "Ignore the sensitive mark" on, a clip's mark counts only for the apps checked in its list ([SensitiveClipApps]). [source] gives
     * the app on screen when the clip was copied ([ForegroundApp.at]; null: unknown, the mark counts); it is asked only for a clip marked as sensitive with the switch on.
     */
    @JvmStatic @JvmOverloads fun mayRecord(sv: SettingsValues?, sensitiveClip: Boolean?, source: () -> String? = { null }): Boolean =
        sv == null || mayRecord(sv.mIncognitoModeEnabled, sv.mInputAttributes.mNoLearning, sv.mInputAttributes.mIsPasswordField,
            if (sensitiveClip == true && sv.mVbClipIgnoreSensitive) SensitiveClipApps.effective(true, true, sv.mVbClipKeptMarks, source()) else sensitiveClip, sv.mVbClipPrivateFields)
}
