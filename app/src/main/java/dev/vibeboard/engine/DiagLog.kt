// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.util.Log

/**
 * The diagnostic lines that device tests read from logcat (key viz, symbol position, test hook, settings jump: counters, timings and key codes, never text). Release builds drop
 * Log.v, Log.d and Log.i calls (app/proguard-rules.pro); these go through [Log.println], which the rule does not touch, so the device tests keep working.
 *
 * A line that carries what the person typed (which key was pressed) goes through [typed]: it is written only in a debug build or while the hidden test hook is on (which switches itself off
 * after an hour), never in a release build in ordinary use, and never while the field is private (password, no personalized learning, unknown editor), whatever the build or the hook.
 */
object DiagLog {
    @JvmStatic fun d(tag: String, msg: String) { Log.println(Log.DEBUG, tag, msg) }
    @JvmStatic fun i(tag: String, msg: String) { Log.println(Log.INFO, tag, msg) }

    /** for the unit test: pretend to be a release (false) or debug (true) build; null: the real build type */
    @Volatile internal var debugBuildForTest: Boolean? = null

    internal fun mayLogTyped(): Boolean = ((debugBuildForTest ?: helium314.keyboard.latin.BuildConfig.DEBUG) || TestHook.on) && !dev.vibeboard.collect.Keep.isPrivate()

    /** a line with typed content: [msg] is not even built unless the line may be written */
    @JvmStatic fun typed(tag: String, msg: () -> String) { if (mayLogTyped()) Log.println(Log.DEBUG, tag, msg()) }
}
