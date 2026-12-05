// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research

import android.content.Context
import android.view.inputmethod.EditorInfo
import helium314.keyboard.latin.BuildConfig

/**
 * The public side of the research build (docs/engine-decoder.md, "Research build: recorded typing-test sessions"). The research build is a separate build type of
 * the app (`research`: same application id, signing key and version code as the public build of the same commit, version name suffixed `-research`) that has one more
 * source set, `app/src/research`, with the recorder. This file is all the public build has of it: a slot that stays empty, and a call that does nothing unless the build
 * type is `research`. The public APK must not contain the recorder (its classes carry the string `VB_RESEARCH_RECORDER_V1`; the APK check fails the build when that
 * string is found in a public APK).
 *
 * The recorder records ONLY while the focused field is the typing test's own recording field of this app (the recorder decides that; see [Recorder.onStartInput]).
 */
object ResearchHook {
    /** what the keyboard tells the recorder (in memory, same process; nothing here writes anywhere) */
    interface Recorder {
        /** a field starts: the recorder looks at its marker and package and decides whether this field is the recording field */
        fun onStartInput(info: EditorInfo?, callingPackage: String?)
        /** the field ended or the keyboard was hidden: recording for that field stops */
        fun onFinishInput()
        /** true while the focused field is the recording field of an armed session (the keyboard asks before it records anything) */
        val recording: Boolean get() = false
    }

    @Volatile @JvmField var recorder: Recorder? = null

    /** true only in a research build that has installed its recorder */
    @JvmStatic val available: Boolean get() = recorder != null

    /** the fast question of the keyboard's hot paths: always false in the public build */
    @JvmStatic val recording: Boolean get() = recorder?.recording == true

    @JvmStatic fun onStartInput(info: EditorInfo?, callingPackage: String?) { try { recorder?.onStartInput(info, callingPackage) } catch (_: Throwable) {} }
    @JvmStatic fun onFinishInput() { try { recorder?.onFinishInput() } catch (_: Throwable) {} }

    /** called once when the app's collection starts: installs the recorder in the research build; does nothing in any other build */
    @JvmStatic fun boot(context: Context) {
        if (BuildConfig.BUILD_TYPE != "research" || recorder != null) return
        try { Class.forName("dev.vibeboard.research.rec.Boot").getMethod("boot", Context::class.java).invoke(null, context.applicationContext) } catch (_: Throwable) {}
    }
}
