// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.app.AlertDialog
import android.content.Context
import android.os.IBinder
import android.view.WindowManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getPlatformDialogThemeContext

/**
 * The question of the clipboard view's clear button ("Ask before clearing the clipboard", `vb_clip_confirm_clear`, on by default). It is attached to the keyboard's
 * window, like the input method picker, and never takes the input focus from the app. Only its "Clear" button clears; Cancel, Back and a touch outside leave everything.
 */
object ClearClipsDialog {
    @JvmStatic fun create(context: Context, windowToken: IBinder?, clear: Runnable): AlertDialog {
        val dialog = AlertDialog.Builder(getPlatformDialogThemeContext(context))
            .setTitle(R.string.vb_clip_clear_title)
            .setMessage(R.string.vb_clip_clear_message)
            .setPositiveButton(R.string.vb_clip_clear_button) { _, _ -> clear.run() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.apply {
            attributes = attributes.apply { token = windowToken; type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG }
            addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        }
        return dialog
    }
}
