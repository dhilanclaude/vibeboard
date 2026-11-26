// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.text.TextUtils
import android.widget.TextView
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.suggestions.SuggestionStripView
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.settings.SettingsDestination

/**
 * When a one-line notice may be shown in the suggestion strip and for how long. Pure logic, the clock is passed in.
 * A notice is for the moment a field starts: once the user has pressed a key in this field it is never shown, and it
 * goes away by itself after [displayMs] (normal suggestions replace it earlier, as they replace any other strip content).
 */
class NoticeState(val displayMs: Long = DISPLAY_MS) {
    private var userActed = false
    private var shownAtMs = -1L

    /** a new field (or the keyboard shown again) */
    fun startField() { userActed = false; shownAtMs = -1L }

    /** the user pressed a key */
    fun userInput() { userActed = true }

    fun canShow() = !userActed

    fun shown(nowMs: Long) { shownAtMs = nowMs }

    /** the notice is gone (replaced, expired, tapped) */
    fun cleared() { shownAtMs = -1L }

    val isShowing get() = shownAtMs >= 0

    /** time to take the notice away */
    fun expired(nowMs: Long) = shownAtMs >= 0 && nowMs - shownAtMs >= displayMs

    companion object { const val DISPLAY_MS = 6000L }
}

/** Gives [StripNotice] the text to show when the warning policy says one is due (set by the input method). */
fun interface NoticeSink { fun show(text: String, destination: String): Boolean }

/**
 * A notice in the keyboard's own suggestion strip, where HeliBoard also shows its clipboard suggestion: no toast (Android hides
 * toasts of an app that is not in the foreground and has no notification permission), no permission, no focus. Tapping it opens
 * the Vibeboard data screen. Normal suggestions replace it as soon as they are shown; it does not come back once the user typed.
 */
object StripNotice {
    private val state = NoticeState()
    private val handler = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var strip: SuggestionStripView? = null
    private var ime: LatinIME? = null
    private val expire = Runnable { expireNow() }

    @JvmStatic fun startField() { state.startField() }

    @JvmStatic fun userInput() { state.userInput() }

    @JvmStatic fun canShow() = state.canShow()

    /** Shows [text] in [strip]; false if not possible (the user already typed). */
    @JvmStatic fun show(ime: LatinIME, strip: SuggestionStripView, text: String, destination: String = SettingsDestination.VibeboardData): Boolean {
        if (!state.canShow()) return false
        try {
            val tv = TextView(ime, null, R.attr.suggestionWordStyle)
            tv.text = text
            tv.maxLines = 2
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.gravity = Gravity.CENTER
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            val colors = Settings.getValues().mColors
            tv.setTextColor(colors.get(ColorType.KEY_TEXT))
            colors.setBackground(tv, ColorType.STRIP_BACKGROUND)
            tv.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            tv.setOnClickListener {
                cleared()
                ime.vbLaunchSettings(destination)
            }
            strip.setExternalSuggestionView(tv, false)
            view = tv; this.strip = strip; this.ime = ime
            state.shown(SystemClock.uptimeMillis())
            handler.removeCallbacks(expire)
            handler.postDelayed(expire, state.displayMs)
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    private fun cleared() {
        handler.removeCallbacks(expire)
        state.cleared()
        view = null
    }

    private fun expireNow() {
        try {
            val v = view
            val owner = ime
            // only if the notice is still what the strip shows: suggestions that came meanwhile have removed it
            if (v != null && v.parent != null && owner != null) owner.removeExternalSuggestions()
        } catch (_: Throwable) {}
        cleared()
    }
}

/** When the "model installed but not in use" notice may be shown: only while it applies, and not again within [everyMs] of the last time. Pure logic. */
object ModelNoticePolicy {
    fun due(nowMs: Long, lastShownMs: Long, notInUse: Boolean, everyMs: Long): Boolean =
        notInUse && (lastShownMs <= 0L || nowMs < lastShownMs || nowMs - lastShownMs >= everyMs)
}
