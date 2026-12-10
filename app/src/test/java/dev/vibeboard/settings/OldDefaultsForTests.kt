// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.SharedPreferences

/**
 * Writes the defaults of the builds before defaults generation 1 ([DefaultGenerations.oldTable]: key targets off, auto-capitalization off, suggestions kept in
 * lowercase, the suggestion and timing logs on, ...) as explicit values. Tests written for those defaults call it after clearing the preferences, so they say
 * what they depend on instead of assuming it; a test of a NEW default does not call it.
 */
fun SharedPreferences.Editor.oldDefaults(): SharedPreferences.Editor {
    for ((k, v) in DefaultGenerations.oldTable()) when (v) {
        is Boolean -> putBoolean(k, v)
        is String -> putString(k, v)
        is Int -> putInt(k, v)
        is Float -> putFloat(k, v)   // emoji_font_scale (generation 16)
        else -> error("no writer for $k")
    }
    return this
}
