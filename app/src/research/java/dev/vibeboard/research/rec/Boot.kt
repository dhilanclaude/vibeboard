// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.content.Context
import android.view.inputmethod.EditorInfo
import dev.vibeboard.research.ResearchHook
import java.security.SecureRandom

/** the research build only (app/src/research): installs the recorder; called by reflection from [ResearchHook.boot] */
object Boot {
    /** the mark that the APK check looks for: present in the research APK, absent from the public one */
    const val SENTINEL = "VB_RESEARCH_RECORDER_V1"

    @JvmStatic fun boot(context: Context) {
        if (ResearchHook.recorder == null) ResearchHook.recorder = ResearchRecorder(context.applicationContext)
    }

    /** the installed recorder (the test screen of the research build arms it) */
    fun recorder(): ResearchRecorder? = ResearchHook.recorder as? ResearchRecorder
}

/**
 * The recorder. It does nothing until the typing test arms a recorded session ([arm]); then it records only in the field that carries that session's marker
 * ([Scope]). [recording] is true exactly while such a field has the focus.
 */
class ResearchRecorder(private val context: Context) : ResearchHook.Recorder {
    @Volatile private var token: String? = null
    @Volatile override var recording: Boolean = false; private set

    override fun toString(): String = Boot.SENTINEL

    /** a recorded session starts: a fresh random token, which the test field must carry as its marker; null again after [disarm] */
    @Synchronized fun arm(): String {
        val b = ByteArray(9); SecureRandom().nextBytes(b)
        val t = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        token = t; recording = false
        return t
    }

    @Synchronized fun disarm() { token = null; recording = false }

    val armed: Boolean get() = token != null

    override fun onStartInput(info: EditorInfo?, callingPackage: String?) {
        recording = info != null && Scope.allows(info.packageName, context.packageName, info.privateImeOptions, info.inputType, info.imeOptions, token)
    }

    override fun onFinishInput() { recording = false }
}
