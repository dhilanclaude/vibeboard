// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.content.Context
import android.view.inputmethod.EditorInfo
import dev.vibeboard.research.ResearchHook

/** the research build only (app/src/research): installs the recorder; called by reflection from [ResearchHook.boot] */
object Boot {
    /** the mark that the APK check looks for: present in the research APK, absent from the public one */
    const val SENTINEL = "VB_RESEARCH_RECORDER_V1"

    @JvmStatic fun boot(context: Context) {
        if (ResearchHook.recorder == null) ResearchHook.recorder = ResearchRecorder(context.applicationContext)
    }
}

/** the recorder; stage 1 of the research build is only its skeleton (scoping and recording follow) */
class ResearchRecorder(private val context: Context) : ResearchHook.Recorder {
    override fun toString(): String = Boot.SENTINEL
    override fun onStartInput(info: EditorInfo?, callingPackage: String?) { }
    override fun onFinishInput() { }
}
