// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.content.SharedPreferences
import androidx.core.content.edit
import helium314.keyboard.latin.settings.Settings

/**
 * How long unpinned clips stay in the clipboard history ("History retention time"): a number and a unit (minutes, hours, days, weeks) or no limit.
 *
 * Stored in [PREF_AMOUNT] (int) and [PREF_UNIT] (one of [UNITS]). HeliBoard's `clipboard_history_retention_time` (int minutes, 1 to 120; more than 120, which the
 * old slider stored as 121, is no limit) is still read while neither new key is stored, so an install, a backup or another branch with only the old key keeps its
 * time, and its 121 becomes no limit (not 121 minutes). Every write also stores the old key (the minutes up to 120, 121 beyond that or for no limit), so that a
 * build that only knows the old key keeps the clips at least as long as it did.
 */
object ClipRetention {
    const val PREF_AMOUNT = "vb_clip_retention_amount"
    const val PREF_UNIT = "vb_clip_retention_unit"

    const val MINUTES = "minutes"
    const val HOURS = "hours"
    const val DAYS = "days"
    const val WEEKS = "weeks"
    const val FOREVER = "forever"
    @JvmField val UNITS = listOf(MINUTES, HOURS, DAYS, WEEKS, FOREVER)

    const val DEFAULT_AMOUNT = 10
    const val DEFAULT_UNIT = MINUTES
    const val MAX_AMOUNT = 9999

    /** what [minutes] returns for no limit */
    const val NO_LIMIT = -1L

    /** the old key's no-limit value (its slider's last step) and the largest number of minutes it held */
    private const val OLD_NO_LIMIT = 121
    private const val OLD_MAX = 120

    data class Retention(val amount: Int, val unit: String) {
        val forever get() = unit == FOREVER
        /** the time in minutes, or [NO_LIMIT] */
        val minutes: Long get() = when (unit) {
            MINUTES -> amount.toLong()
            HOURS -> amount * 60L
            DAYS -> amount * 1440L
            WEEKS -> amount * 10080L
            else -> NO_LIMIT
        }
    }

    @JvmStatic fun valid(amount: Int?, unit: String): Boolean = unit in UNITS && (unit == FOREVER || (amount != null && amount in 1..MAX_AMOUNT))

    /** the retention as set: the new keys when either is stored, else HeliBoard's old key (its no-limit value 121 and anything above 120 or below 1: no limit) */
    @JvmStatic fun read(prefs: SharedPreferences): Retention {
        if (prefs.contains(PREF_AMOUNT) || prefs.contains(PREF_UNIT)) {
            val unit = prefs.getString(PREF_UNIT, DEFAULT_UNIT).takeIf { it in UNITS } ?: DEFAULT_UNIT
            val amount = prefs.getInt(PREF_AMOUNT, DEFAULT_AMOUNT).coerceIn(1, MAX_AMOUNT)
            return Retention(amount, unit)
        }
        if (!prefs.contains(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME)) return Retention(DEFAULT_AMOUNT, DEFAULT_UNIT)
        val old = prefs.getInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, DEFAULT_AMOUNT)
        return if (old in 1..OLD_MAX) Retention(old, MINUTES) else Retention(DEFAULT_AMOUNT, FOREVER)
    }

    /** the retention time in minutes, or [NO_LIMIT] */
    @JvmStatic fun minutes(prefs: SharedPreferences): Long = read(prefs).minutes

    /** stores [amount] (kept for no limit too, so that it is there when a unit is picked again) and [unit], and the old key for builds that read only that */
    @JvmStatic fun write(prefs: SharedPreferences, amount: Int, unit: String) {
        val r = Retention(amount.coerceIn(1, MAX_AMOUNT), unit.takeIf { it in UNITS } ?: DEFAULT_UNIT)
        val m = r.minutes
        prefs.edit {
            putInt(PREF_AMOUNT, r.amount)
            putString(PREF_UNIT, r.unit)
            putInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, if (m in 1..OLD_MAX.toLong()) m.toInt() else OLD_NO_LIMIT)
        }
    }

    /** back to the default (10 minutes): every key removed */
    @JvmStatic fun reset(prefs: SharedPreferences) {
        prefs.edit { remove(PREF_AMOUNT); remove(PREF_UNIT); remove(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME) }
    }
}
