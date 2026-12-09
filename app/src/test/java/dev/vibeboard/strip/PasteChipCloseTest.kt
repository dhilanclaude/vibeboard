// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The close x of the paste chip, the real chip layout (clipboard_suggestion.xml) in a strip like the keyboard's: it is always there, whole, and wide enough to tap, whatever the clip
 * (short, one long word, a long sentence, an image, a sensitive clip's dots), the width of the strip (pinned toolbar keys take some of it) and the font size (up to 2.0).
 * Two ways the chip gets into the strip: with a share of its width (the suggestion strip's paste chip) and as it is (HeliBoard's own clipboard suggestion: wrap_content, so the
 * long text claimed all the room and the x was pushed out).
 */
@RunWith(RobolectricTestRunner::class)
class PasteChipCloseTest {
    private val long200 = "x".repeat(200)
    private val sentence = "The quick brown fox jumps over the lazy dog and keeps running through the field until nightfall, then sleeps"
    private val clips = listOf("Hello", long200, sentence, "••••")

    private fun ctx(fontScale: Float): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val c = Configuration(base.resources.configuration).apply { this.fontScale = fontScale }
        return base.createConfigurationContext(c)
    }

    private class Built(val strip: LinearLayout, val chip: View, val close: View, val text: TextView)

    /** the chip in a strip [stripPx] wide (an exact width, as the keyboard's row gives it); [share]: a weighted share of the strip with two suggestion slots beside it, else it is added as it is */
    private fun build(ctx: Context, clip: String, image: Boolean, stripPx: Int, share: Boolean): Built {
        val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val chip = LayoutInflater.from(ctx).inflate(R.layout.clipboard_suggestion, strip, false)
        val text = chip.findViewById<TextView>(R.id.clipboard_suggestion_text)
        text.text = clip
        val icon = GradientDrawable().apply { setSize(text.lineHeight, text.lineHeight); setBounds(0, 0, text.lineHeight, text.lineHeight) }
        text.setCompoundDrawablesRelative(icon, null, null, null)
        if (image) chip.findViewById<ImageView>(R.id.clipboard_suggestion_image).apply { visibility = View.VISIBLE; setImageDrawable(GradientDrawable().apply { setSize(120, 120) }) }
        val close = chip.findViewById<View>(R.id.clipboard_suggestion_close)
        if (share) {
            chip.setPaddingRelative(0, 0, 0, 0)   // as ClipboardHistoryManager.vbPasteChip does
            repeat(2) { strip.addView(TextView(ctx).apply { this.text = "word" }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)) }
            strip.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.32f))
        } else {
            strip.addView(chip)
        }
        strip.measure(MeasureSpec.makeMeasureSpec(stripPx, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(150, MeasureSpec.EXACTLY))
        strip.layout(0, 0, stripPx, 150)
        return Built(strip, chip, close, text)
    }

    @Test fun theCloseXIsAlwaysThereWholeAndBigEnoughToTap() {
        for (scale in listOf(1.0f, 1.3f, 2.0f)) {
            val ctx = ctx(scale)
            val density = ctx.resources.displayMetrics.density
            val minTap = (40 * density).toInt()
            for (clip in clips) for (image in listOf(false, true)) for (share in listOf(true, false)) for (stripPx in listOf(1080, 720, 480, 360, 240)) {
                val b = build(ctx, clip, image, stripPx, share)
                val why = "scale $scale clip ${clip.take(8)}.. image $image share $share strip $stripPx"
                assertEquals(View.VISIBLE, b.close.visibility, "$why: the x is shown")
                val left = b.chip.left + b.close.left; val right = b.chip.left + b.close.right
                assertTrue(left >= b.chip.left && right <= b.chip.right, "$why: x at $left..$right inside the chip ${b.chip.left}..${b.chip.right}")
                assertTrue(b.chip.right <= stripPx, "$why: the chip ends at ${b.chip.right}, inside the strip")
                assertTrue(b.close.width >= minTap || b.close.width == b.chip.width, "$why: the x is ${b.close.width} px wide (tap size $minTap)")
                assertTrue(b.close.height > 0, "$why: the x has a height")
            }
        }
    }
}
