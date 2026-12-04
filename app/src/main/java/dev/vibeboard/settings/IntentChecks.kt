// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Intent
import android.net.Uri
import helium314.keyboard.settings.SettingsDestination

/**
 * What the keyboard's exported activities accept from an intent that another app may have sent. Nothing from an intent is trusted: a screen name must be one the keyboard
 * itself opens, a file address must be a content address, and an extra of the wrong type or a bundle that cannot be read is no extra. A refused intent opens the settings as usual.
 */
object IntentChecks {
    /** Screens that the keyboard's own notices open ("vb_destination"). The debug and developer screens and the logs are not among them. */
    val destinations: Set<String> = setOf(
        SettingsDestination.Settings, SettingsDestination.About, SettingsDestination.VibeboardData, SettingsDestination.TypingAccuracy, SettingsDestination.SwipeTyping,
        SettingsDestination.TextCorrection, SettingsDestination.Preferences, SettingsDestination.Toolbar, SettingsDestination.GestureTyping, SettingsDestination.Advanced,
        SettingsDestination.LanguageModel, SettingsDestination.StartSuggestions, SettingsDestination.AutoSettings, SettingsDestination.Appearance, SettingsDestination.PersonalDictionaries,
        SettingsDestination.Languages, SettingsDestination.Layouts, SettingsDestination.Dictionaries,
    )

    /** the largest dictionary file taken from another app's content address (the biggest main dictionary is far smaller) */
    const val MAX_DICT_BYTES = 64L * 1024 * 1024

    @JvmStatic fun destination(raw: String?): String? = raw?.takeIf { it in destinations }

    /** the screen name in [intent]'s extra "vb_destination", if it is a known one; a malformed extras bundle gives null */
    @JvmStatic fun destination(intent: Intent?): String? = try { destination(intent?.getStringExtra("vb_destination")) } catch (_: Throwable) { null }

    /** whether [intent]'s extra "spellchecker" is true; a malformed extras bundle or another type gives false */
    @JvmStatic fun spellchecker(intent: Intent?): Boolean = try { intent?.getBooleanExtra("spellchecker", false) ?: false } catch (_: Throwable) { false }

    /** [uri] if it is a content address with an authority (the only kind the dictionary opener reads), else null */
    @JvmStatic fun dictUri(uri: Uri?): Uri? = uri?.takeIf { it.scheme == "content" && !it.authority.isNullOrEmpty() }
}
