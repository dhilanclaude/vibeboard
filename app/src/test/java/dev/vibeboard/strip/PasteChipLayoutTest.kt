// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.View.MeasureSpec
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The paste chip never cuts its close button: the text gives way first, then the icon (no half icon), down to the close button alone. */
@RunWith(RobolectricTestRunner::class)
class PasteChipLayoutTest {
    @Test fun theTextGivesWayFirstThenTheIconAndTheCloseButtonKeepsItsWidth() {
        assertEquals(100, PasteChipFit.textWidth(total = 140, close = 40, iconPart = 30), "room: the text part takes what is left")
        assertEquals(30, PasteChipFit.textWidth(total = 70, close = 40, iconPart = 30), "icon and close only")
        assertEquals(0, PasteChipFit.textWidth(total = 69, close = 40, iconPart = 30), "not even the icon fits: close button alone")
        assertEquals(0, PasteChipFit.textWidth(total = 20, close = 40, iconPart = 30))
        assertEquals(40, PasteChipFit.closeWidth(total = 300, close = 40))
        assertEquals(25, PasteChipFit.closeWidth(total = 25, close = 40), "a chip narrower than the button: the button is the chip")
    }

    private class Parts(val chip: PasteChipLayout, val text: TextView, val close: ImageView)

    private fun chip(ctx: Context, textSize: Float): Parts {
        val chip = PasteChipLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val text = TextView(ctx).apply {
            this.text = "The extremely long clipboard text that will never fit in a narrow slot"; textSize.let { setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, it) }
            setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END; setPaddingRelative(16, 0, 8, 0); compoundDrawablePadding = 6
            val icon = ColorDrawable(0xFF000000.toInt()).apply { setBounds(0, 0, 40, 40) }
            setCompoundDrawablesRelative(icon, null, null, null)
        }
        val close = ImageView(ctx).apply { setImageDrawable(android.graphics.drawable.GradientDrawable().apply { setSize(48, 48) }); setPadding(8, 8, 8, 8) }
        chip.addView(text, LinearLayout.LayoutParams(0, LayoutParamsMatch, 1f))
        chip.addView(close, LinearLayout.LayoutParams(LayoutParamsWrap, LayoutParamsWrap))
        return Parts(chip, text, close)
    }

    private fun measureAndLayout(p: Parts, w: Int, rtl: Boolean = false) {
        p.chip.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        p.chip.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(120, MeasureSpec.EXACTLY))
        p.chip.layout(0, 0, w, 120)
    }

    @Test fun theCloseButtonIsWholeAtEveryWidthAndFontSize() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (size in listOf(24f, 48f, 96f)) for (rtl in listOf(false, true)) for (w in listOf(400, 200, 130, 110, 100, 80, 60, 48)) {
            val p = chip(ctx, size)
            measureAndLayout(p, w, rtl)
            val close = p.close
            assertTrue(close.left >= 0 && close.right <= w, "size $size rtl $rtl width $w: close at ${close.left}..${close.right} inside 0..$w")
            assertEquals(minOf(64, w), close.width, "size $size rtl $rtl width $w: the close button keeps its width")
            if (w >= 64 + 70) assertTrue(p.text.width >= 16 + 40 + 6 + 8, "icon and close at width $w: the icon part is there")
            if (w < 64 + 70) assertEquals(0, p.text.width, "width $w: not even the icon fits, so the text part is gone")
        }
    }

    @Test fun theCloseButtonIsWholeWhenAClipImageIsShownBetweenTextAndClose() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        for (rtl in listOf(false, true)) for (w in listOf(400, 250, 200, 130, 100, 64)) {
            val p = chip(ctx, 24f)
            val image = ImageView(ctx).apply { setImageDrawable(android.graphics.drawable.GradientDrawable().apply { setSize(90, 90) }) }
            p.chip.addView(image, 1, LinearLayout.LayoutParams(LayoutParamsWrap, LayoutParamsWrap))
            measureAndLayout(p, w, rtl)
            assertTrue(p.close.left >= 0 && p.close.right <= w, "rtl $rtl width $w: close at ${p.close.left}..${p.close.right} inside 0..$w")
            assertTrue(image.left >= 0 && image.right <= w, "rtl $rtl width $w: image at ${image.left}..${image.right} inside 0..$w")
            assertEquals(minOf(64, w), p.close.width, "rtl $rtl width $w: the close button keeps its width")
        }
    }

    private companion object {
        const val LayoutParamsMatch = LinearLayout.LayoutParams.MATCH_PARENT
        const val LayoutParamsWrap = LinearLayout.LayoutParams.WRAP_CONTENT
    }
}
