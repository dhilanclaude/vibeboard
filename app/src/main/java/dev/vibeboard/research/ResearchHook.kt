// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research

import android.content.Context
import androidx.compose.runtime.Composable
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.shadow.CascadeLive
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords

/**
 * The public side of the research build (docs/engine-decoder.md, "Research build: recorded typing-test sessions"). The research build is a separate build type of
 * the app (`research`: same application id, signing key and version code as the public build of the same commit, version name suffixed `-research`) that has one more
 * source set, `app/src/research`, with the recorder. This file is all the public build has of it: a slot that stays empty, and calls that do nothing unless the build
 * type is `research`. The public APK must not contain the recorder (its classes carry the string `VB_RESEARCH_RECORDER_V1`; the APK check fails the build when that
 * string is found in a public APK).
 *
 * The recorder records ONLY while the focused field is the typing test's own recording field of this app (the recorder decides that, see [Recorder.onStartInput]);
 * every call below sits behind [recording], which is false everywhere else. What the keyboard hands over stays in memory of this process.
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
        /** a keyboard view was set (its keys and size are the geometry of what follows) */
        fun onKeyboard(view: View) {}
        /** every touch event of the keyboard view (all pointers, with the samples the system batched into it) */
        fun onMotion(event: MotionEvent) {}
        /** the key decision of a first touch: the decision function with its candidates' terms, where the finger landed, the printed key, the stock key and the key decided */
        fun onKeyDecision(field: TapField?, x: Int, y: Int, printedCode: Int, stockCode: Int, decidedCode: Int) {}
        /** the word decision at a commit: the typed string, the decoder's ranking, the cascade's status and output and its model ticket */
        fun onWordDecision(typed: String, result: DecodeResult, status: Int, output: String?, ticket: CascadeLive.Ticket?) {}
        fun onSuggestions(words: SuggestedWords) {}
        fun onSuggestionPicked(info: SuggestedWordInfo) {}
        /** a Backspace the keyboard handled ([repeat]: a key repeat; [word]: a word delete) */
        fun onBackspace(repeat: Boolean, word: Boolean) {}
        /** the typing test's recorded-session option (its start-screen panel, its session calls); null in a build without it */
        val ui: Ui? get() = null
        /** the keyboard reverted a commit (the person tapped Backspace right after an autocorrection): what was typed and what had been committed */
        fun onRevert(typed: String, committed: String) {}
    }

    /** what the typing test screen needs of the recorded-session option (research build only; the public build never has one) */
    interface Ui {
        /** the person ticked "Recorded session" */
        val chosen: Boolean
        /** the note shown on the result card when the phone was turned in the middle of a recorded session (the recording ended there, the test went on) */
        val turnedNote: String? get() = null
        /** the option and the recorded files on the start screen */
        @Composable fun StartPanel()
        /** the recorded files, shown BELOW the Start button so that a long list never pushes Start off the screen (the newest few, a "show all" expander) */
        @Composable fun StartFiles() {}
        /** a recorded session starts: arms the recorder and returns the marker the test field must carry (null: not possible) */
        fun begin(number: Int, phraseSet: Int): String?
        fun phraseStart(index: Int, phraseId: Int, target: String)
        /** every change of the test field: [kind] 0 text changed, 1 selection only */
        fun textEvent(kind: Int, before: String, after: String, selStart: Int, selEnd: Int)
        fun phraseEnd(finalText: String, skipped: Boolean)
        /** the session ends: disarms, writes the file; returns a line for the result card (null when nothing was armed) */
        fun end(): String?
    }

    @Volatile @JvmField var recorder: Recorder? = null

    /** true only in a research build that has installed its recorder */
    @JvmStatic val available: Boolean get() = recorder != null

    /** the fast question of the keyboard's hot paths: always false in the public build */
    @JvmStatic val recording: Boolean get() = recorder?.recording == true

    private inline fun call(f: Recorder.() -> Unit) { try { recorder?.f() } catch (_: Throwable) {} }

    @JvmStatic fun onStartInput(info: EditorInfo?, callingPackage: String?) = call { onStartInput(info, callingPackage) }
    @JvmStatic fun onFinishInput() = call { onFinishInput() }
    @JvmStatic fun onKeyboard(view: View) = call { onKeyboard(view) }
    @JvmStatic fun onMotion(event: MotionEvent) = call { onMotion(event) }
    @JvmStatic fun onKeyDecision(field: TapField?, x: Int, y: Int, printedCode: Int, stockCode: Int, decidedCode: Int) = call { onKeyDecision(field, x, y, printedCode, stockCode, decidedCode) }
    @JvmStatic fun onWordDecision(typed: String, result: DecodeResult, status: Int, output: String?, ticket: CascadeLive.Ticket?) = call { onWordDecision(typed, result, status, output, ticket) }
    @JvmStatic fun onSuggestions(words: SuggestedWords) = call { onSuggestions(words) }
    @JvmStatic fun onSuggestionPicked(info: SuggestedWordInfo) = call { onSuggestionPicked(info) }
    @JvmStatic fun onBackspace(repeat: Boolean, word: Boolean) = call { onBackspace(repeat, word) }
    @JvmStatic fun onRevert(typed: String, committed: String) = call { onRevert(typed, committed) }

    /** called once when the app's collection starts: installs the recorder in the research build; does nothing in any other build */
    @JvmStatic fun boot(context: Context) {
        if (BuildConfig.BUILD_TYPE != "research" || recorder != null) return
        try { Class.forName("dev.vibeboard.research.rec.Boot").getMethod("boot", Context::class.java).invoke(null, context.applicationContext) } catch (_: Throwable) {}
    }
}
