// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.clipboard.ClipboardHistoryView
import helium314.keyboard.keyboard.emoji.EmojiPalettesView
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The emoji and the clipboard panel are created when they are first opened, after the window gave out its insets: they must ask for them, or the navigation bar
 * covers their bottom row. The keyboard is shown in a stand-in for the window that gives the insets out once, and again when asked to, as Android does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class PanelInsetsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val window = Window(latinIME)

    private class Window(context: Context) : FrameLayout(context) {
        private var asked = false
        @Deprecated("what View.requestApplyInsets calls on its parents")
        override fun requestFitSystemWindows() { asked = true }
        /** what a frame does first */
        fun frame(first: Boolean = false) {
            if (!first && !asked) return
            asked = false
            val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 0, 0, BAR)).build()
            dispatchApplyWindowInsets(insets.toWindowInsets())
        }
    }

    init {
        val view = ks.onCreateInputView(latinIME, true)
        ks.reloadMainKeyboard()
        window.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        window.frame(first = true)
    }

    private fun <T : View> find(type: Class<T>, v: View = window): T? {
        if (type.isInstance(v)) return type.cast(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) find(type, v.getChildAt(i))?.let { return it }
        return null
    }

    private fun assertClear(panel: View) {
        window.frame()
        assertEquals(BAR, panel.paddingBottom)
        val width = View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
        panel.measure(width, View.MeasureSpec.makeMeasureSpec(3000, View.MeasureSpec.AT_MOST))
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        val bottomRow = panel.findViewById<View>(R.id.bottom_row_keyboard)
        assertEquals(0, bottomRow.paddingBottom, "the bar's height is kept free once, by the panel")
        assertTrue(bottomRow.height > 0, "the bottom row is shown")
        assertTrue(bottomRow.bottom <= panel.height - BAR, "the bottom row ends at ${bottomRow.bottom}, the bar starts at ${panel.height - BAR}")
    }

    @Test fun theMainKeyboardIsClearOfTheNavigationBar() = assertEquals(BAR, ks.mainKeyboardView!!.paddingBottom)

    @Test fun theEmojiPanelIsClearOfTheNavigationBarWhenFirstOpened() {
        ks.setEmojiKeyboard()
        assertClear(find(EmojiPalettesView::class.java)!!)
    }

    @Test fun theClipboardPanelIsClearOfTheNavigationBarWhenFirstOpened() {
        ks.setClipboardKeyboard()
        assertClear(find(ClipboardHistoryView::class.java)!!)
    }

    private companion object { const val BAR = 48 }
}
