// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.SharedPreferences
import dev.vibeboard.engine.SpaceEdgeMode
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.feedback.HapticPlanner
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarMode

/**
 * The `settings` block of the data export (schema 44): the keyboard's preferences in effect, so that a configuration can be reviewed from an export.
 * Switches, numbers and choices only. A string preference is written only when it is on [CHOICES] (a closed set of values) and holds one of them;
 * every other string, every string set and everything that can hold the user's text is left out, and its key goes into `omitted` (key names only).
 * A future text setting is therefore omitted until someone adds it to [CHOICES] on purpose.
 */
object SettingsBlock {
    const val VERSION = 1

    class Choice(val values: Set<String>, val default: String?)

    /** the string settings with a closed set of values (key to values and default); nothing else of type string is ever written */
    val CHOICES: Map<String, Choice> by lazy {
        val themes = listOf(KeyboardTheme.STYLE_MATERIAL, KeyboardTheme.STYLE_HOLO, KeyboardTheme.STYLE_ROUNDED).toSet()
        val colors = listOf(KeyboardTheme.THEME_SWIFTKEY, KeyboardTheme.THEME_LIGHT, KeyboardTheme.THEME_HOLO_WHITE, KeyboardTheme.THEME_DARK, KeyboardTheme.THEME_DARKER,
            KeyboardTheme.THEME_BLACK, KeyboardTheme.THEME_DYNAMIC, KeyboardTheme.THEME_BLUE_GRAY, KeyboardTheme.THEME_BROWN, KeyboardTheme.THEME_CHOCOLATE,
            KeyboardTheme.THEME_CLOUDY, KeyboardTheme.THEME_FOREST, KeyboardTheme.THEME_INDIGO, KeyboardTheme.THEME_OCEAN, KeyboardTheme.THEME_PINK,
            KeyboardTheme.THEME_SAND, KeyboardTheme.THEME_VIOLETTE).toSet()
        val swipes = KeyboardActionListener.SwipeAction.values().map { it.name }.toSet()
        mapOf(
            Settings.PREF_THEME_STYLE to Choice(themes, KeyboardTheme.STYLE_MATERIAL),
            Settings.PREF_THEME_COLORS to Choice(colors, KeyboardTheme.THEME_LIGHT),
            Settings.PREF_THEME_COLORS_NIGHT to Choice(colors, KeyboardTheme.THEME_SWIFTKEY),
            Settings.PREF_LANGUAGE_SWITCH_KEY to Choice(setOf("internal", "input_method", "both"), "internal"),
            Settings.PREF_SPACE_HORIZONTAL_SWIPE to Choice(swipes, KeyboardActionListener.SwipeAction.MOVE_CURSOR.name),
            Settings.PREF_SPACE_VERTICAL_SWIPE to Choice(swipes, KeyboardActionListener.SwipeAction.NONE.name),
            Settings.PREF_TOOLBAR_MODE to Choice(ToolbarMode.values().map { it.name }.toSet(), "EXPANDABLE"),
            Settings.PREF_VB_CLIP_RETENTION_UNIT to Choice(dev.vibeboard.personal.ClipRetention.UNITS.toSet(), dev.vibeboard.personal.ClipRetention.DEFAULT_UNIT),
            Settings.PREF_VB_NUMBER_KEYS to Choice(setOf("none", "latex", "shift", "super"), "none"),
            Settings.PREF_VB_HAPTIC_STYLE to Choice(setOf(HapticPlanner.STYLE_VIBEBOARD, HapticPlanner.STYLE_CLASSIC), HapticPlanner.STYLE_VIBEBOARD),
            Settings.PREF_VB_HAPTIC_PROFILE to Choice(HapticPlanner.profiles.map { it.id }.toSet(), HapticPlanner.DEFAULT_PROFILE),
            dev.vibeboard.typing.VbTypingSettings.PREF_SPACE_LONG_PRESS to Choice(setOf("nothing", "picker"), "nothing"),
            dev.vibeboard.engine.KeyPriors.MODE_PREF to Choice(TapMode.entries.map { it.pref }.toSet(), dev.vibeboard.engine.KeyPriors.DEFAULT_MODE.pref),
            dev.vibeboard.engine.HitEngine.SPACE_PREF to Choice(SpaceEdgeMode.entries.map { it.pref }.toSet(), SpaceEdgeMode.DEFAULT_PREF),
            dev.vibeboard.engine.FnKeys.SET_PREF to Choice(dev.vibeboard.engine.FnKeys.SETS.toSet(), dev.vibeboard.engine.FnKeys.SET_DEFAULT),
            dev.vibeboard.engine.SymbolPos.PREF to Choice(dev.vibeboard.engine.SymbolKeys.entries.map { it.pref }.toSet(), dev.vibeboard.engine.SymbolPos.DEFAULT),
        )
    }

    /** every preference the code defines, with its default where the code supplies one: HeliBoard's (the `PREF_` constants of Settings, defaults of the same name in Defaults) and Vibeboard's ([VbSettingDefaults]) */
    fun known(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for ((k, v) in HeliSettingDefaults.all()) out[k] = v
        for ((k, v) in VbSettingDefaults.all()) out[k] = v
        return out
    }

    fun renderFor(prefs: SharedPreferences): String = render(prefs.all, known(), CHOICES)

    /** the JSON object of the block, from the stored values [all] (absent: the default is in effect), the known keys with their defaults and the choices */
    fun render(all: Map<String, Any?>, known: Map<String, Any?>, choices: Map<String, Choice>): String {
        val sb = StringBuilder()
        val omitted = sortedSetOf<String>()
        var unlisted = 0
        var count = 0
        sb.append("{\"version\":").append(VERSION).append(",\"entries\":[")
        for (key in (known.keys + all.keys).toSortedSet()) {
            if (key == dev.vibeboard.layout.PopupEdits.PREF || key == dev.vibeboard.layout.KeyOverrides.PREF || key == dev.vibeboard.layout.FnKeys.PREF) continue // the long-press menus, letters and function keys the person made: never part of an export, not even as a name in `omitted` or a count in `unlisted`
            val listable = key in known || key.startsWith("vb_")
            val stored = all[key].let { if (it is String && known[key] is Boolean && (it == "true" || it == "false")) it == "true" else it } // a switch kept as text
                .let { if (key == dev.vibeboard.typing.VbTypingSettings.PREF_SWIPE_START_MS && it is String) dev.vibeboard.typing.VbTypingSettings.swipeStartFromStored(it) else it } // the allowance: a number (ms) stored as text
            val choice = choices[key]
            val dflt = if (choice != null) choice.default else known[key]
            val value = stored ?: dflt
            val kind = when (value) {
                null -> null
                is Boolean -> "bool"; is Int -> "int"; is Long -> "long"; is Float, is Double -> "float"
                is String -> if (choice != null && value in choice.values) "choice" else "text"
                else -> "text"
            }
            if (kind == null) continue
            if (!listable) { if (stored != null) unlisted++; continue }
            if (kind == "text") { omitted.add(key); continue }
            val dk = when (dflt) { null -> null; is Boolean -> "bool"; is Int, is Long -> "int"; is Float, is Double -> "float"; else -> if (choice != null) "choice" else null }
            val sameKind = dk == null || dk == kind || (kind == "long" && dk == "int") || (kind == "float" && dk == "float")
            if (!sameKind && kind != "choice") { omitted.add(key); continue } // stored with another type than the code expects: not interpreted
            if (count++ > 0) sb.append(',')
            sb.append("{\"key\":").append(q(key)).append(",\"type\":\"").append(kind).append("\",\"value\":").append(lit(value))
            sb.append(",\"default\":").append(if (dflt == null || (dk == null && kind != "choice")) "null" else lit(dflt))
            sb.append(",\"changed\":").append(if (dflt == null) "null" else if (same(value, dflt)) "0" else "1").append('}')
        }
        sb.append("],\"omitted\":[")
        sb.append(omitted.joinToString(",") { q(it) })
        sb.append("],\"unlisted\":").append(unlisted).append('}')
        return sb.toString()
    }

    private fun same(a: Any?, b: Any?): Boolean =
        if (a is Boolean || b is Boolean) a == b
        else if (a is Number && b is Number) Math.abs(a.toDouble() - b.toDouble()) < 1e-6
        else a.toString() == b.toString()

    private fun lit(v: Any?): String = when (v) {
        is Boolean -> if (v) "1" else "0"
        is Int, is Long -> v.toString()
        is Float -> if (v.isFinite()) v.toString() else "null"
        is Double -> if (v.isFinite()) v.toString() else "null"
        is String -> q(v)
        else -> "null"
    }

    private fun q(s: String): String {
        val b = StringBuilder("\"")
        for (ch in s) when { ch == '"' -> b.append("\\\""); ch == '\\' -> b.append("\\\\"); ch < ' ' -> b.append("\\u%04x".format(ch.code)); else -> b.append(ch) }
        return b.append('"').toString()
    }
}
