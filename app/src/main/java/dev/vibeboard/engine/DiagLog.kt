// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.util.Log

/**
 * The diagnostic lines that device tests read from logcat (key viz, symbol position, test hook, settings jump: counters, timings and key codes, never text). Release builds drop
 * Log.v, Log.d and Log.i calls (app/proguard-rules.pro); these go through [Log.println], which the rule does not touch, so the device tests keep working.
 */
object DiagLog {
    @JvmStatic fun d(tag: String, msg: String) { Log.println(Log.DEBUG, tag, msg) }
    @JvmStatic fun i(tag: String, msg: String) { Log.println(Log.INFO, tag, msg) }
}
