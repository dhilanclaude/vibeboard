// SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
package helium314.keyboard.latin

import android.app.Application
import android.content.Context
import android.os.Build
import dev.vibeboard.startup.StartupJobs
import dev.vibeboard.startup.StartupJobs.Job
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.LayoutUtilsCustom
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.upgradeToolbarPrefs

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        startUp(this)
    }

    companion object {
        // used so JniUtils can access application once
        private var app: App? = null
        fun getApp(): App? {
            val application = app
            app = null
            return application
        }

        /**
         * The start-up work of [App.onCreate]. vibeboard: no step can stop the keyboard from starting: each one is isolated
         * (a failure is logged, not thrown) and the main thread waits for the parallel jobs at most [waitMs]
         * (dev.vibeboard.startup.StartupJobs). [extra] jobs run with the others (tests: a failing and a stalling job).
         */
        fun startUp(application: Application, waitMs: Long = StartupJobs.WAIT_MS, extra: List<Job> = emptyList()): List<StartupJobs.Outcome> {
            val ctx: Context = application
            // vibeboard: first, before anything reads a preference: an install made before keeps its old defaults (DefaultGenerations)
            StartupJobs.isolated("defaults migration") { dev.vibeboard.settings.DefaultsMigration.run(ctx) }
            StartupJobs.isolated("debug flags") { DebugFlags.init(ctx) } // needed by several other inits, so do it first

            // other inits can be in parallel, except what depends on SubtypeSettings
            val jobs = listOf(
                // vibeboard: Settings first. Loading subtypes reads layout defaults, which ask Settings whether this is
                // a tablet; run in parallel, that crashed the process at start when Settings had no context yet.
                Job("settings", listOf(
                    "Settings" to Runnable { Settings.init(ctx) },
                    "SubtypeSettings" to Runnable { SubtypeSettings.init(ctx) },
                    "RichInputMethodManager" to Runnable { RichInputMethodManager.init(ctx) },
                    "version upgrade" to Runnable { checkVersionUpgrade(ctx) },
                )),
                Job("foldable") { FoldableUtils.init(ctx) },
                // upgrade toolbar on every debug apk start because we may work on adding a new toolbar key
                Job("toolbar") { if (BuildConfig.DEBUG) upgradeToolbarPrefs(ctx.prefs()) },
                Job("pinned clips") { transferOldPinnedClips(ctx) }, // todo: remove in a few months, maybe end 2026
                Job("dynamic defaults") { Defaults.initDynamicDefaults(ctx) },
            ) + extra
            val outcomes = StartupJobs.runAndWait(jobs, waitMs) // should be finished before anything else is started, but never wait unbounded

            // do some uncritical work in background for faster startup
            StartupJobs.background(Job("background", listOf(
                "emojis" to Runnable { SupportedEmojis.load(ctx) },
                "dictionaries" to Runnable { ExpandableDictionaryUtils.initUpToDateDicts(ctx) },
                "layouts" to Runnable { LayoutUtilsCustom.removeMissingLayouts(ctx) },
                "log" to Runnable {
                    val packageInfo = application.packageManager.getPackageInfo(application.packageName, 0)
                    @Suppress("DEPRECATION")
                    Log.i(
                        "startup", "Starting ${application.applicationInfo.processName} version ${packageInfo.versionName} (${
                            packageInfo.versionCode
                        }) on Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
                    )
                },
            )))
            return outcomes
        }
    }
}
