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
 * A clip that is not recorded because of an incognito or no-learning field, but whose text or file is in the history already, still moves its entry to the top
 * ([mayMove]): nothing new is kept but the time of the copy. Only with "Repeat copies in incognito fields move the clip to the top" (`vb_clip_move_incognito`, off by default, [DEFAULT_MOVE_INCOGNITO]):
 * with it off such a copy changes nothing. Not from a password field, and not a clip whose sensitive mark counts, with it on or off.
 */
object ClipRule {
    /** "Ask before clearing the clipboard" (`vb_clip_confirm_clear`): the clear button of the clipboard view asks first */
    const val DEFAULT_CONFIRM_CLEAR = true

    const val DEFAULT_PRIVATE_FIELDS = false

    /** "Repeat copies in incognito fields move the clip to the top" (`vb_clip_move_incognito`), off by default: with it off an incognito or no-learning copy changes nothing in the history */
    const val DEFAULT_MOVE_INCOGNITO = false

    @JvmStatic fun mayRecord(incognito: Boolean, noLearning: Boolean, password: Boolean, sensitiveClip: Boolean?, privateFields: Boolean = DEFAULT_PRIVATE_FIELDS): Boolean =
        !password && sensitiveClip != true && (privateFields || (!incognito && !noLearning))

    /**
     * [mayRecord] for the field of [sv]; with "Ignore the sensitive mark" on, a clip's mark counts only for the apps checked in its list ([SensitiveClipApps]). [source] gives
     * the app on screen when the clip was copied ([ForegroundApp.at]; null: unknown, the mark counts); it is asked only for a clip marked as sensitive with the switch on.
     */
    @JvmStatic @JvmOverloads fun mayRecord(sv: SettingsValues?, sensitiveClip: Boolean?, source: () -> String? = { null }): Boolean =
        sv == null || mayRecord(sv.mIncognitoModeEnabled, sv.mInputAttributes.mNoLearning, sv.mInputAttributes.mIsPasswordField,
            if (sensitiveClip == true && sv.mVbClipIgnoreSensitive) SensitiveClipApps.effective(true, true, sv.mVbClipKeptMarks, source()) else sensitiveClip, sv.mVbClipPrivateFields)

    /** whether a clip that [mayRecord] keeps out may still move the entry it already has: the setting is on, and [mayRecord] with the incognito and no-learning fields let in */
    @JvmStatic fun mayMove(sv: SettingsValues?, sensitiveClip: Boolean?, source: () -> String? = { null }): Boolean =
        sv == null || sv.mVbClipMoveIncognito && mayRecord(sv.mIncognitoModeEnabled, sv.mInputAttributes.mNoLearning, sv.mInputAttributes.mIsPasswordField,
            if (sensitiveClip == true && sv.mVbClipIgnoreSensitive) SensitiveClipApps.effective(true, true, sv.mVbClipKeptMarks, source()) else sensitiveClip, privateFields = true)
}
