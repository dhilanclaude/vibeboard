// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The life of the strip's paste chip (setting vb_strip_paste): one test per event on the clip ([PasteOffer]) and the show rule ([PasteStrip.show]). */
class PasteStripTest {
    private fun inputs(
        on: Boolean = true, password: Boolean = false, visible: Boolean = true, text: Boolean = true, image: Boolean = false, blank: Boolean = false,
        number: Boolean = false, isNumber: Boolean = false, composing: Boolean = false, selection: Boolean = false,
    ) = PasteStrip.Inputs(on, password, visible, text, image, blank, number, isNumber, composing, selection)

    private fun offer(stamp: Long = 100L) = PasteOffer().also { it.sync(stamp) }

    // events on the clip

    @Test fun aCopyCreatesAnOfferThatIsVisibleAtOnce() {
        val o = PasteOffer()
        assertFalse(o.visible())
        o.sync(100)
        assertTrue(o.visible())
    }

    @Test fun noTimerAnOfferStaysAsLongAsNothingHappens() {
        val o = offer()
        o.onFieldStart(); o.onFieldStart()
        o.sync(100) // asked again much later: the same clip, the same offer
        assertTrue(o.visible())
    }

    @Test fun aFieldOpeningStartsTheCountAgain() {
        val o = offer()
        o.onTyped(chipVisible = false) // typed while the chip was not on screen (another field's strip, a word being typed): the offer lives
        assertFalse(o.visible()) // but not in this field
        o.onFieldStart()
        assertTrue(o.visible()) // in the next field it is there
    }

    @Test fun typingWithTheChipVisibleEndsTheOfferForGood() {
        val o = offer()
        o.onTyped(chipVisible = true)
        assertFalse(o.visible())
        o.onFieldStart()
        assertFalse(o.visible()) // not shown again for this clip
        o.sync(100)
        assertFalse(o.visible())
    }

    @Test fun pastingEndsTheOffer() {
        val o = offer()
        o.onPasted()
        o.onFieldStart()
        assertFalse(o.visible())
        o.sync(100)
        assertFalse(o.visible())
    }

    @Test fun anyPasteEndsItEvenWhenTheChipWasNotTheWay() {
        val o = offer()
        o.onTyped(chipVisible = false)
        o.onPasted() // the paste key of the toolbar
        o.onFieldStart()
        assertFalse(o.visible())
    }

    @Test fun swipingOrLongPressingItAwayEndsTheOffer() {
        val o = offer()
        o.onDismissed()
        o.onFieldStart()
        assertFalse(o.visible())
    }

    @Test fun aNewerCopyReplacesAndRevivesTheOffer() {
        val o = offer(100)
        o.onTyped(chipVisible = true) // the first clip is over
        assertFalse(o.visible())
        o.sync(200) // a new copy
        assertTrue(o.visible())
        assertEquals(200L, o.stamp)
        o.onPasted()
        o.sync(300)
        assertTrue(o.visible())
    }

    @Test fun aCopyAfterTypingInTheSameFieldStillShowsThen() {
        val o = offer(100)
        o.onTyped(chipVisible = false)
        o.sync(200) // copied from inside the app while the keyboard is open: counts from the copy
        assertTrue(o.visible())
    }

    @Test fun anEndedOfferDoesNotComeBackAfterARestartOfTheKeyboard() {
        val o = offer(100); o.onPasted()
        val restarted = PasteOffer(endedStamp = o.endedStamp)
        restarted.sync(100)
        assertFalse(restarted.visible())
        restarted.sync(200)
        assertTrue(restarted.visible())
    }

    @Test fun anOldClipThatWasNeverOfferedIsOfferedOnFirstSight() {
        val o = PasteOffer(endedStamp = 50)
        o.sync(100)
        assertTrue(o.visible())
    }

    // the rule

    @Test fun showsForAVisibleOfferOfText() = assertTrue(PasteStrip.show(inputs()))

    @Test fun settingOffNeverShows() = assertFalse(PasteStrip.show(inputs(on = false)))

    @Test fun passwordFieldNeverShows() = assertFalse(PasteStrip.show(inputs(password = true)))

    @Test fun noVisibleOfferNoChip() = assertFalse(PasteStrip.show(inputs(visible = false)))

    @Test fun composingOrSelectionHides() {
        assertFalse(PasteStrip.show(inputs(composing = true)))
        assertFalse(PasteStrip.show(inputs(selection = true)))
    }

    @Test fun blankTextAndNoClipHide() {
        assertFalse(PasteStrip.show(inputs(blank = true)))
        assertFalse(PasteStrip.show(inputs(text = false, image = false)))
    }

    @Test fun imageClipShowsExceptInNumberFields() {
        assertTrue(PasteStrip.show(inputs(text = false, image = true)))
        assertFalse(PasteStrip.show(inputs(text = false, image = true, number = true)))
    }

    @Test fun numberFieldWantsANumber() {
        assertFalse(PasteStrip.show(inputs(number = true, isNumber = false)))
        assertTrue(PasteStrip.show(inputs(number = true, isNumber = true)))
    }

    // the label

    @Test fun previewCollapsesAndEllipsizes() {
        assertEquals("a b c", PasteStrip.preview("  a \n\n b\tc  ", false))
        val p = PasteStrip.preview("x".repeat(100), false)
        assertEquals(PasteStrip.PREVIEW_CHARS + 1, p.length)
        assertTrue(p.endsWith("…"))
    }

    @Test fun previewNeverCutsASurrogatePair() {
        val s = "a".repeat(PasteStrip.PREVIEW_CHARS - 1) + "😀" + "tail"
        assertFalse(PasteStrip.preview(s, false).dropLast(1).last().isHighSurrogate())
    }

    @Test fun sensitiveClipShowsDotsNeverTextOrLength() {
        val p = PasteStrip.preview("hunter2 secret", true)
        assertEquals(PasteStrip.SENSITIVE_PREVIEW, p)
        assertFalse(p.contains("hunter"))
        assertEquals(p, PasteStrip.preview("x", true))
    }
}
