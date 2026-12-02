/*
 * Copyright (C) 2014 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin.define

import android.content.Context
import android.os.Build
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

object DebugFlags {
    @JvmField
    var DEBUG_ENABLED = false

    fun init(context: Context) {
        DEBUG_ENABLED = context.prefs().getBoolean(DebugSettings.PREF_DEBUG_MODE, Defaults.PREF_DEBUG_MODE)
        CrashReportExceptionHandler(context.applicationContext).install()
    }

    /**
     * vibeboard: the crash reports (name starts with "crash_report"): in the app's private folder that is not backed up, in the device-protected folder (reports written
     * before the first unlock) and, with [withSharedStorage], in the app's folder on shared storage where older versions wrote them. The user sees them in the settings
     * (get, delete or ignore); uninstalling deletes all of them.
     */
    fun crashReportFiles(context: Context, withSharedStorage: Boolean = true): List<File> {
        val dirs = ArrayList<File?>()
        try { dirs.add(context.noBackupFilesDir) } catch (_: Throwable) {}
        try { dirs.add(DeviceProtectedUtils.getFilesDir(context)) } catch (_: Throwable) {}
        if (withSharedStorage) try { dirs.add(context.getExternalFilesDir(null)) } catch (_: Throwable) {}
        return dirs.filterNotNull().distinct().flatMap { it.listFiles().orEmpty().filter { f -> f.name.startsWith("crash_report") } }
    }
}

// basically copied from StreetComplete
// vibeboard: the handler never throws. It ran with no previous handler (unit tests: the JVM has none), and its `!!` threw a
// NullPointerException out of the handler; for a coroutine that kept the failed start-up job from completing, and
// App.onCreate waited for it forever. Writing the report can fail too (storage full, locked): then the previous handler
// must still be called.
internal class CrashReportExceptionHandler(val appContext: Context) : Thread.UncaughtExceptionHandler {
    private var defaultUncaughtExceptionHandler: Thread.UncaughtExceptionHandler? = null

    fun install(): Boolean {
        val ueh = Thread.getDefaultUncaughtExceptionHandler()
        if (ueh is CrashReportExceptionHandler)
            return false
        defaultUncaughtExceptionHandler = ueh
        Thread.setDefaultUncaughtExceptionHandler(this)
        return true
    }

    override fun uncaughtException(t: Thread, e: Throwable) {
        try { dev.vibeboard.collect.HealthLog.noteCrash(appContext, e) } catch (_: Throwable) { } // a number only; first, before the report can fail
        try {
            val stackTrace = StringWriter()
            e.printStackTrace(PrintWriter(stackTrace))
            writeCrashReportToFile("""
Thread: ${t.name}
App version: ${BuildConfig.VERSION_NAME}
Device: ${Build.BRAND} ${Build.DEVICE}, Android ${Build.VERSION.RELEASE}
Locale: ${Locale.getDefault()}
Stack trace:
$stackTrace
Last log:
${Log.getLog(100).joinToString("\n")}
""")
        } catch (_: Throwable) { }
        val previous = defaultUncaughtExceptionHandler
        try {
            if (previous != null && previous !== this) previous.uncaughtException(t, e)
            else { System.err.println("Uncaught exception in thread \"${t.name}\""); e.printStackTrace() } // what the JVM does without a handler
        } catch (_: Throwable) { }
    }

    private fun writeCrashReportToFile(text: String) {
        try {
            // vibeboard: the app's private folder that Android does not back up (it used to be the app's folder on shared storage)
            val dir = appContext.noBackupFilesDir
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Calendar.getInstance().time)
            val crashReportFile = File(dir, "crash_report_$date.txt")
            crashReportFile.appendText(text)
        } catch (_: Exception) {
            // can't write in the private folder, maybe device just booted and is still locked
            // in this case there shouldn't be any sensitive data and we can put crash logs in unprotected files dir
            val dir = DeviceProtectedUtils.getFilesDir(appContext) ?: return
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Calendar.getInstance().time)
            val crashReportFile = File(dir, "crash_report_unprotected_$date.txt")
            crashReportFile.appendText(text)
        }
    }
}
