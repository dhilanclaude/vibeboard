// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestionStripView
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The notice in the real suggestion strip view: shown, replaced by suggestions, tapped. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class StripNoticeTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val strip: SuggestionStripView

    init {
        latinIME.updateSuggestionStripView(latinIME.onCreateInputView())
        strip = LatinIME::class.java.getDeclaredField("mSuggestionStripView").apply { isAccessible = true }.get(latinIME) as SuggestionStripView
    }

    @BeforeTest fun reset() { StripNotice.startField() }

    private fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out.add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }
    private fun notice(text: String) = texts(strip).firstOrNull { it.text == text }

    @Test fun theNoticeIsShownInTheStripAndReplacedByNormalSuggestions() {
        assertTrue(StripNotice.show(latinIME, strip, "Vibeboard: test notice"))
        val tv = assertNotNull(notice("Vibeboard: test notice"))
        assertEquals(View.VISIBLE, tv.visibility)
        strip.setSuggestions(SuggestedWords.emptyInstance, false)    // what any new suggestions do
        assertNull(notice("Vibeboard: test notice"))
    }

    @Test fun noNoticeOnceTheUserHasTypedInTheField() {
        StripNotice.userInput()
        assertFalse(StripNotice.show(latinIME, strip, "Vibeboard: late notice"))
        assertNull(notice("Vibeboard: late notice"))
        StripNotice.startField()
        assertTrue(StripNotice.show(latinIME, strip, "Vibeboard: late notice"))
    }

    @Test fun theNoticeGoesAwayByItselfAfterAWhile() {
        assertTrue(StripNotice.show(latinIME, strip, "Vibeboard: temporary"))
        ShadowLooper.idleMainLooper(7, java.util.concurrent.TimeUnit.SECONDS)
        assertNull(notice("Vibeboard: temporary"))
    }

    @Test fun tappingTheNoticeOpensTheDataScreen() {
        assertTrue(StripNotice.show(latinIME, strip, "Vibeboard: tap me"))
        notice("Vibeboard: tap me")!!.performClick()
        val started = shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull(started)
        assertEquals("vibeboard_data", started.getStringExtra("vb_destination"))
    }
}
