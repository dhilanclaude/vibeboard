// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process

/**
 * The app on screen when a clip was copied, for "Ignore the sensitive mark" ([SensitiveClipApps]). Android does not tell a keyboard which app copied a clip; with
 * "Usage access" granted (`PACKAGE_USAGE_STATS`, a special access the person grants in the system settings) the keyboard can ask which app was brought to the front
 * last. Only that is read, only when a clip marked as sensitive is copied with the switch on: the events of the last [WINDOW_MS], nothing kept. Without the access
 * (or with no event in the window) the app is unknown, and a clip with no app known keeps its mark.
 */
object ForegroundApp {
    /** how far back the last app brought to the front is looked for (an app opened earlier than that and still in front is not found: the mark is kept) */
    const val WINDOW_MS = 60 * 60 * 1000L

    /** UsageEvents.Event.ACTIVITY_RESUMED (API 29; the same value as MOVE_TO_FOREGROUND before it) */
    const val RESUMED = 1

    /** the package of the last event that brought an activity to the front ([RESUMED]); [events] in time order as (type, package); null: none */
    @JvmStatic fun latest(events: Sequence<Pair<Int, String?>>): String? {
        var last: String? = null
        for ((type, pkg) in events) if (type == RESUMED && !pkg.isNullOrEmpty()) last = pkg
        return last
    }

    /** whether the person granted the keyboard "Usage access" */
    @JvmStatic fun hasAccess(context: Context): Boolean = try {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        if (mode == AppOpsManager.MODE_DEFAULT) context.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        else mode == AppOpsManager.MODE_ALLOWED
    } catch (_: Throwable) { false }

    /** the app brought to the front last before [now] (ms since the epoch), null without the access or with none in the window */
    @JvmStatic fun at(context: Context, now: Long = System.currentTimeMillis()): String? {
        if (!hasAccess(context)) return null
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val events = usm.queryEvents(now - WINDOW_MS, now + 1000L) ?: return null
            val e = UsageEvents.Event()
            latest(generateSequence { if (events.hasNextEvent() && events.getNextEvent(e)) e.eventType to e.packageName else null })
        } catch (_: Throwable) { null }
    }

    /** the system screen where "Usage access" is granted: the keyboard's own page where Android has one, else the list */
    @JvmStatic fun grantIntents(context: Context): List<Intent> = listOf(
        Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    @JvmStatic fun openGrant(context: Context): Boolean {
        for (i in grantIntents(context)) try { context.startActivity(i); return true } catch (_: Throwable) {}
        return false
    }
}
