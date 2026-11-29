// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import helium314.keyboard.latin.settings.SettingsValues

/**
 * Whether a copied text may go into the clipboard history: never while the keyboard serves a password field, a field that asked for no personalized learning, or a
 * field in incognito (the user's incognito switch, "always incognito", a field that asked for no suggestions), and never a clip that the app that copied it marked as
 * sensitive. The same fields where the personal store records nothing ([VbPersonal.allowed]). The field is the one the keyboard is serving when the clip changes.
 */
object ClipRule {
    @JvmStatic fun mayRecord(incognito: Boolean, noLearning: Boolean, password: Boolean, sensitiveClip: Boolean?): Boolean =
        !incognito && !noLearning && !password && sensitiveClip != true

    @JvmStatic fun mayRecord(sv: SettingsValues?, sensitiveClip: Boolean?): Boolean =
        sv == null || mayRecord(sv.mIncognitoModeEnabled, sv.mInputAttributes.mNoLearning, sv.mInputAttributes.mIsPasswordField, sensitiveClip)
}
