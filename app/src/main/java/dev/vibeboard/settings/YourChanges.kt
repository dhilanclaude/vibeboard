// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import android.content.SharedPreferences
import dev.vibeboard.collect.HeliSettingDefaults
import dev.vibeboard.collect.VbSettingDefaults
import dev.vibeboard.engine.FnKeys
import dev.vibeboard.engine.HitEngine
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.SymbolKeys
import dev.vibeboard.engine.SymbolPos
import dev.vibeboard.typing.SpaceSwipeMode
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.settings.SettingsContainer
import helium314.keyboard.settings.SettingsDestination
import kotlin.math.abs

/**
 * "Your changes" (docs: CHANGELOG): a read-only list of every setting whose stored value differs from its CURRENT default, with the screen it lives on, the value and the
 * default in words, and a revert per row. It moves nothing and stores nothing of its own.
 *
 * WHICH SETTINGS ARE LISTED (an allowlist taken from the registry, never guessed from key names): a setting is a candidate when it is a searchable row of the settings container
 * ([SettingsContainer.filter]: the rows the screens list, which is also what "show in settings" can jump to), its screen is not one of [EXCLUDED_ROUTES] (Developer and Debug:
 * debug-only items), and a fixed default is known for its key ([defaults]: HeliBoard's and Vibeboard's default tables, overridden by the newest row of
 * [DefaultGenerations], so a default that follows a generation is compared with what it is NOW). Counters, migration markers ([DefaultGenerations.MARKER]), last-shown pages,
 * learned data and every other key that no screen row owns are not rows of the container, so they cannot be listed. Rows without a fixed default (a number or text that depends
 * on the installed model or the device) are named in [NOT_COMPARED] and left out; a test makes a new such key a conscious decision.
 *
 * REVERT (decision): a revert REMOVES the stored value ("never set"), exactly what "Use the recommended defaults" does for the settings with a changed default. The setting then
 * follows the default: a later defaults generation that is a correction moves it, and one that is not a correction keeps it where it is (the migration at the first start after
 * the update writes the old default for a key with no stored value, see [DefaultGenerations.freezeWrites]), so nothing that the person sees changes under them. Storing the
 * default value instead (what a tap on the switch does by hand) would count as "the person chose this" and keep the setting out of every later correction, and would make a row
 * that only differs because an update froze an old default permanent. The change reaches the keyboard like any other change of a preference (the preference listeners fire for a
 * removed key too) and the live configuration is read again ([VbCollect.refreshConfig]), the call that the Vibeboard rows make themselves.
 */
object YourChanges {
    /** the screens whose rows are never listed: debug-only items */
    val EXCLUDED_ROUTES: Set<String> = setOf(SettingsDestination.Developer, SettingsDestination.Debug)

    /** registry rows that are preferences but have no fixed default to compare with (they depend on the installed model or the device, or are free text); YourChangesTest keeps this list complete */
    val NOT_COMPARED: Set<String> = setOf(
        "vb_custom_mix_ngram", "vb_custom_mix_model", "vb_custom_mix_margin",
        // HeliBoard rows whose stored key carries a suffix (per orientation or device) or whose default is computed: no single default to compare with
        "icon_style", "split_spacer_scale", "key_gap_scale", "keyboard_height_scale", "bottom_row_scale", "bottom_padding_scale", "side_padding_scale", "punctuation_suggestions", "emoji_max_sdk",
        "vb_llm_shadow", "vb_llm_threads", "vb_llm_strategy", "vb_llm_thread_preset", "vb_llm_threads_wait", "vb_llm_idle_unload",
        "vb_start_suggestion_1", "vb_start_suggestion_2", "vb_start_suggestion_3",
    )

    /** defaults that the tables leave out (null there) but the screen gives its row */
    private val EXTRA_DEFAULTS: Map<String, Any> = mapOf(VbTypingSettings.PREF_SPACE_SWIPE_SENSITIVITY to SpaceSwipeMode.NORMAL.id)

    /** other preferences that carry the same setting: a change of one of them is a change of the row, and a revert clears all (the old keys an update migrated from, the Free-mode switch of "Move key labels") */
    private val ALSO: Map<String, List<String>> = mapOf(
        KeyPriors.LABELS_PROTECTED_PREF to listOf(KeyPriors.LABELS_FREE_PREF),
    )
    private val ALSO_CLEAR: Map<String, List<String>> = mapOf(
        HitEngine.SPACE_PREF to listOf(HitEngine.LEGACY_SPACE_PREF),
    )

    /** the defaults as they are now: the code's tables, then the newest row of every defaults generation */
    val defaults: Map<String, Any> by lazy {
        val m = LinkedHashMap<String, Any>()
        for ((k, v) in HeliSettingDefaults.all()) if (v != null) m[k] = v
        for ((k, v) in VbSettingDefaults.all()) if (v != null) m[k] = v
        m.putAll(DefaultGenerations.newTable())
        m.putAll(EXTRA_DEFAULTS)
        m
    }

    /** a searchable row that may be listed: the preference [key] (and the others that [also] carry the same setting) on the screen at [route] */
    class Candidate(val key: String, val title: String, val route: String, val also: List<String> = emptyList())

    /** one listed setting: [yours] differs from [default]; [clear] are the stored keys a revert removes */
    class Row(val key: String, val title: String, val route: String, val yours: Any, val default: Any, val clear: Set<String>)

    /** the allowlist: the registry rows with a known default that are not on an excluded screen (what is dropped for want of a default: [skipped]) */
    fun candidates(container: SettingsContainer, defaults: Map<String, Any> = this.defaults): List<Candidate> =
        container.filter("").mapNotNull { s ->
            val route = container.routeOf(s.key) ?: return@mapNotNull null
            if (route in EXCLUDED_ROUTES || s.key !in defaults) return@mapNotNull null
            Candidate(s.key, s.title, route, ALSO[s.key].orEmpty())
        }

    /** the registry rows on a listed screen that are NOT compared although a table names them (null default): what [NOT_COMPARED] must equal */
    fun skipped(container: SettingsContainer, defaults: Map<String, Any> = this.defaults): Set<String> {
        val known = HashSet<String>().apply { addAll(HeliSettingDefaults.all().keys); addAll(VbSettingDefaults.all().keys) }
        return container.filter("").filter { s ->
            val route = container.routeOf(s.key)
            route != null && route !in EXCLUDED_ROUTES && s.key in known && s.key !in defaults
        }.map { it.key }.toSet()
    }

    /** the settings whose stored value in [stored] (the preferences as they are) differs from the default, by title */
    fun compute(stored: Map<String, Any?>, candidates: List<Candidate>, defaults: Map<String, Any> = this.defaults): List<Row> {
        val out = ArrayList<Row>()
        for (c in candidates) {
            for (k in listOf(c.key) + c.also) {
                val v = stored[k] ?: continue
                val d = defaults[k] ?: continue
                if (!same(v, d)) { out.add(Row(c.key, c.title, c.route, v, d, clearKeys(c))); break }
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }

    /** the listing for this device: the container's allowlist against the stored preferences */
    fun list(container: SettingsContainer, prefs: SharedPreferences): List<Row> = compute(prefs.all, candidates(container))

    /** a stored value equals a default: booleans as text, numbers as numbers (a slider stores a float where the table has an int; a text field a number as text), the rest as text */
    fun same(a: Any?, b: Any?): Boolean {
        if (a == null || b == null) return a == b
        if (a is Boolean || b is Boolean) return a.toString() == b.toString()
        val x = number(a); val y = number(b)
        if (x != null && y != null) return abs(x - y) < 1e-6
        return a.toString() == b.toString()
    }

    private fun number(v: Any): Double? = when (v) { is Number -> v.toDouble(); is String -> v.trim().toDoubleOrNull(); else -> null }

    /** every stored key that carries the setting of [c]: its own, its siblings, and the keys and old aliases of the same setting in the defaults generations */
    fun clearKeys(c: Candidate): Set<String> {
        val out = LinkedHashSet<String>()
        out.add(c.key); out.addAll(c.also); out.addAll(ALSO_CLEAR[c.key].orEmpty())
        val rows = DefaultGenerations.GENERATIONS.flatMap { it.changes }
        val groups = rows.filter { it.key in out }.map { it.group }.toSet()
        for (r in rows) if (r.group in groups) { out.add(r.key); out.addAll(r.aliases) }
        return out
    }

    /** the revert: removes the stored values of the rows (never set: see the decision above) in one commit, then the live configuration is read again; returns how many settings */
    fun revert(context: Context, prefs: SharedPreferences, rows: List<Row>): Int {
        if (rows.isEmpty()) return 0
        val e = prefs.edit()
        for (r in rows) for (k in r.clear) e.remove(k)
        e.commit()
        try { dev.vibeboard.collect.VbCollect.refreshConfig(context) } catch (_: Throwable) { }
        return rows.size
    }

    // ---- values in words ----

    private enum class UnitKind { MS, PERCENT, TENTH_DP }

    private val units: Map<String, UnitKind> = mapOf(
        VbTypingSettings.PREF_LLM_WAIT_MS to UnitKind.MS, VbTypingSettings.PREF_SWIPE_START_MS to UnitKind.MS, Settings.PREF_KEY_LONGPRESS_TIMEOUT to UnitKind.MS,
        VbTypingSettings.PREF_SWIPE_START_DISTANCE to UnitKind.PERCENT, VbTypingSettings.PREF_SPACE_SWIPE_VIBRATION to UnitKind.PERCENT,
        Settings.PREF_VB_SLIDE_POPUP_DISTANCE to UnitKind.PERCENT, Settings.PREF_VB_HAPTIC_STRENGTH to UnitKind.PERCENT,
        VbTypingSettings.PREF_SPACE_SWIPE_STEP to UnitKind.TENTH_DP,
    )

    /** the choices of Vibeboard's own list settings, by the text of the row's own list (a value that is not here is shown as its stored text) */
    private val labels: Map<String, Map<String, Int>> = mapOf(
        KeyPriors.MODE_PREF to mapOf("off" to R.string.vb_key_targets_off, "protected" to R.string.vb_key_targets_protected, "free" to R.string.vb_key_targets_free, "balanced" to R.string.vb_key_targets_balanced),
        FnKeys.SET_PREF to mapOf(FnKeys.SET_ALL to R.string.vb_function_keys_set_all, FnKeys.SET_NARROW to R.string.vb_function_keys_set_narrow),
        SymbolPos.PREF to mapOf(SymbolKeys.MOVING.pref to R.string.vb_symbol_keys_moving, SymbolKeys.LEARNED.pref to R.string.vb_symbol_keys_learned, SymbolKeys.PRINTED.pref to R.string.vb_symbol_keys_printed),
        HitEngine.SPACE_PREF to mapOf("off" to R.string.vb_hit_space_off, "cautious" to R.string.vb_hit_space_cautious, "bold" to R.string.vb_hit_space_bold),
        VbTypingSettings.PREF_SPACE_LONG_PRESS to mapOf(VbTypingSettings.SPACE_LONG_PRESS_NOTHING to R.string.vb_space_long_press_nothing, VbTypingSettings.SPACE_LONG_PRESS_PICKER to R.string.vb_space_long_press_picker),
        VbTypingSettings.PREF_SPACE_SWIPE_SENSITIVITY to mapOf(
            SpaceSwipeMode.INSTANT.id to R.string.vb_space_swipe_instant, SpaceSwipeMode.NORMAL.id to R.string.vb_space_swipe_normal,
            SpaceSwipeMode.CAREFUL.id to R.string.vb_space_swipe_careful, SpaceSwipeMode.OFF.id to R.string.vb_space_swipe_off),
    )

    /** the keys whose choices have a table above (a test checks that each is a listed setting) */
    val LABELED_KEYS: Set<String> get() = labels.keys

    /** a value in readable words: On / Off, the choice's name, a number with its unit; any other text as it is stored with the first letter capital and "_" and "-" as spaces */
    fun words(context: Context, key: String, value: Any): String {
        if (value is Boolean || value.toString().let { it == "true" || it == "false" })
            return context.getString(if (value.toString() == "true") R.string.vb_yc_on else R.string.vb_yc_off)
        labels[key]?.get(value.toString())?.let { return context.getString(it) }
        val n = number(value)
        if (n != null) {
            val text = numberText(n)
            return when (units[key]) {
                UnitKind.MS -> context.getString(R.string.abbreviation_unit_milliseconds, text)
                UnitKind.PERCENT -> context.getString(R.string.vb_yc_percent, text)
                UnitKind.TENTH_DP -> context.getString(R.string.vb_yc_dp, numberText(n / 10.0))
                null -> text
            }
        }
        val s = value.toString().trim()
        if (s.isEmpty()) return context.getString(R.string.vb_yc_empty)
        return s.replace('_', ' ').replace('-', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun numberText(n: Double): String = if (n == Math.rint(n) && abs(n) < 1e9) n.toLong().toString() else String.format(java.util.Locale.US, "%.2f", n).trimEnd('0').trimEnd('.')

    // ---- screen names ----

    private val screenTitles: Map<String, Int> = mapOf(
        SettingsDestination.Preferences to R.string.settings_screen_preferences,
        SettingsDestination.Appearance to R.string.settings_screen_appearance,
        SettingsDestination.Toolbar to R.string.settings_screen_toolbar,
        SettingsDestination.GestureTyping to R.string.settings_screen_gesture,
        SettingsDestination.TextCorrection to R.string.settings_screen_correction,
        SettingsDestination.Layouts to R.string.settings_screen_secondary_layouts,
        SettingsDestination.Advanced to R.string.settings_screen_advanced,
        SettingsDestination.About to R.string.settings_screen_about,
    ) + VbScreen.values().associate { it.route to it.title }

    /** the name of the screen at [route] as the main list shows it (null: a screen this table does not know; a test checks every screen of the registry) */
    fun screenTitle(context: Context, route: String): String? = screenTitles[route]?.let { context.getString(it) }

    /** the routes that have a name */
    val NAMED_ROUTES: Set<String> get() = screenTitles.keys
}
