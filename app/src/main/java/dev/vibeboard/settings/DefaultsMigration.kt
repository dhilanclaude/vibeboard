// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import helium314.keyboard.latin.utils.prefs
import java.io.File

/**
 * The Android side of [DefaultGenerations]: [run] at every process start (App.onCreate, before anything reads a preference), [afterRestore] after the in-app
 * restore of a settings backup, and the action "Use the recommended defaults" ([recommendedCount], [useRecommended]).
 */
object DefaultsMigration {
    private const val TAG = "VbDefaults"

    /** whether there is learned data or an imported model from an earlier use (a restore from backup brings these before the first start) */
    private fun hasLearnedData(context: Context): Boolean = try {
        listOf("vibeboard", "vb_backup", "llm").any { name -> File(context.filesDir, name).let { it.exists() && (it.list()?.isNotEmpty() ?: false) } }
    } catch (_: Throwable) { false }

    /** the migration of this start; returns what it did (null: it failed and will be tried again at the next start) */
    @JvmStatic fun run(context: Context, prefs: SharedPreferences = context.prefs()): DefaultGenerations.Plan? = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val plan = DefaultGenerations.plan(prefs.all, hasLearnedData(context), info.firstInstallTime, info.lastUpdateTime)
        apply(prefs, plan)
        Log.i(TAG, "defaults generation ${plan.marker}: ${plan.kind} start, ${plan.writes.size} old defaults kept")
        plan
    } catch (t: Throwable) {
        Log.w(TAG, "defaults migration failed", t)
        null
    }

    /** the preferences were replaced by a backup's: preferences of an install made before generations have no marker and are taken for an upgrade */
    @JvmStatic fun afterRestore(context: Context) { run(context) }

    /** writes the plan in one commit (not apply: the marker must be on disk before anything else is stored, or a later start could take a fresh install for an upgrade) */
    fun apply(prefs: SharedPreferences, plan: DefaultGenerations.Plan) {
        val e = prefs.edit()
        for ((k, v) in plan.writes) when (v) {
            is Boolean -> e.putBoolean(k, v)
            is String -> e.putString(k, v)
            is Int -> e.putInt(k, v)
            is Float -> e.putFloat(k, v)   // a slider of HeliBoard's (emoji_font_scale, generation 16)
            else -> throw IllegalArgumentException("no writer for $k: ${v::class}")
        }
        e.putInt(DefaultGenerations.MARKER, plan.marker)
        e.commit()
    }

    /** how many settings "Use the recommended defaults" would change for this install */
    fun recommendedCount(prefs: SharedPreferences): Int = DefaultGenerations.changeCount(prefs.all)

    /** removes the stored values of the settings with a changed default (the marker and everything else stays); returns how many settings changed */
    fun useRecommended(prefs: SharedPreferences): Int {
        val n = recommendedCount(prefs)
        val e = prefs.edit()
        for (k in DefaultGenerations.clearKeys()) e.remove(k)
        e.commit()
        return n
    }
}
