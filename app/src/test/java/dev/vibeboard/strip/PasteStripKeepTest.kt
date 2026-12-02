// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Keep the paste suggestion until used or dismissed" (vb_strip_paste_keep) and the fields where no paste is offered. */
class PasteStripKeepTest {
    private fun offer(stamp: Long = 100L) = PasteOffer().also { it.sync(stamp) }

    private fun inputs(
        password: Boolean = false, private: Boolean = false, visible: Boolean = true,
    ) = PasteStrip.Inputs(true, password, visible, true, false, false, false, false, false, false)

    @Test fun theSettingIsOffByDefaultAndTheTimeoutIs15MinutesInARangeOf2To60() {
        assertFalse(PasteStrip.DEFAULT_KEEP)
        assertEquals(15, PasteStrip.DEFAULT_KEEP_MINUTES)
        assertEquals(2, PasteStrip.keepMinutes(0)); assertEquals(2, PasteStrip.keepMinutes(-5)); assertEquals(60, PasteStrip.keepMinutes(9999)); assertEquals(30, PasteStrip.keepMinutes(30))
        assertEquals("vb_strip_paste_keep_minutes", PasteStrip.PREF_KEEP_MINUTES)
    }

    // where the chip goes

    @Test fun aloneInTheBarTheChipIsOneWideButton() {
        assertEquals(PasteStrip.Place.WHOLE_BAR, PasteStrip.place(5, firstBlank = true, secondBlank = true), "three blank slots")
        assertEquals(PasteStrip.Place.WHOLE_BAR, PasteStrip.place(1, firstBlank = true, secondBlank = true), "one blank slot")
        assertEquals(PasteStrip.Place.WHOLE_BAR, PasteStrip.place(0, firstBlank = true, secondBlank = true), "nothing laid out (punctuation, empty)")
        assertEquals(PasteStrip.Place.WHOLE_BAR, PasteStrip.place(3, firstBlank = false, secondBlank = false), "an unknown layout: nothing of it is kept")
    }

    @Test fun withAnotherSuggestionTheChipKeepsItsSlot() {
        assertEquals(PasteStrip.Place.THIRD_SLOT, PasteStrip.place(5, firstBlank = false, secondBlank = true))
        assertEquals(PasteStrip.Place.THIRD_SLOT, PasteStrip.place(5, firstBlank = true, secondBlank = false))
        assertEquals(PasteStrip.Place.THIRD_SLOT, PasteStrip.place(5, firstBlank = false, secondBlank = false))
        assertEquals(PasteStrip.Place.RIGHT_THIRD, PasteStrip.place(1, firstBlank = false, secondBlank = true))
    }

    // the old rule is untouched while the setting is off

    @Test fun offTypingStillEndsTheOffer() {
        val o = offer()
        o.onTyped(chipVisible = true)
        assertFalse(o.visible())
        o.onFieldStart()
        assertFalse(o.visible())
    }

    // on

    @Test fun keptTypingNeitherEndsNorHidesTheOffer() {
        val o = offer()
        o.onTyped(chipVisible = true, keep = true)
        assertTrue(o.visible(keep = true))
        o.onFieldStart()
        assertTrue(o.visible(keep = true))
        o.sync(100) // asked again: the same clip, the same offer
        assertTrue(o.visible(keep = true))
    }

    @Test fun keptStillEndsWhenPasted() {
        val o = offer()
        o.onTyped(chipVisible = true, keep = true)
        o.onPasted()
        assertFalse(o.visible(keep = true))
        o.sync(100)
        assertFalse(o.visible(keep = true), "not offered again for that clip")
    }

    @Test fun keptStillEndsWhenDismissed() {
        val o = offer()
        o.onDismissed()
        assertFalse(o.visible(keep = true))
        o.onFieldStart(); o.sync(100)
        assertFalse(o.visible(keep = true))
    }

    @Test fun keptIsReplacedByANewerCopy() {
        val o = offer()
        o.onTyped(chipVisible = true, keep = true)
        o.sync(200)
        assertTrue(o.visible(keep = true))
        assertEquals(200L, o.stamp)
    }

    @Test fun anExpiredKeptOfferEnds() {
        val o = offer()
        o.onExpired()
        assertFalse(o.visible(keep = true))
        o.sync(100)
        assertFalse(o.visible(keep = true))
    }

    // the clip's sensitivity

    @Test fun aSensitiveClipIsNeverKept() {
        assertTrue(PasteStrip.keeps(true, false))
        assertFalse(PasteStrip.keeps(true, true), "marked sensitive (EXTRA_IS_SENSITIVE)")
        assertFalse(PasteStrip.keeps(true, null), "cannot be told (before Android 7)")
        assertFalse(PasteStrip.keeps(false, false), "setting off")
    }

    @Test fun aSensitiveClipFollowsTheOldRuleWhateverTheSetting() {
        val keep = PasteStrip.keeps(true, true)
        val o = offer()
        o.onTyped(chipVisible = true, keep = keep)
        assertFalse(o.visible(keep), "typing ended the offer of a sensitive clip")
    }

    // the timeout: looked at only when the keyboard opens

    private val minute = 60_000L
    private val t0 = 1_800_000_000_000L

    @Test fun aTimeoutExpiresAfterItsMinutes() {
        assertFalse(PasteStrip.expired(true, 15, t0, t0 + 15 * minute))
        assertTrue(PasteStrip.expired(true, 15, t0, t0 + 15 * minute + 1))
        assertTrue(PasteStrip.expired(true, 2, t0, t0 + 3 * minute))
        assertFalse(PasteStrip.expired(true, 60, t0, t0 + 59 * minute))
        assertTrue(PasteStrip.expired(true, 60, t0, t0 + 61 * minute))
        assertTrue(PasteStrip.expired(true, 9999, t0, t0 + 61 * minute), "a stored value above the range counts as 60")
    }

    @Test fun aTimeoutOnlyAppliesToAKeptClip() {
        assertFalse(PasteStrip.expired(false, 2, t0, t0 + 100 * minute))
    }

    @Test fun aClipWithoutARealStampNeverExpires() {
        assertFalse(PasteStrip.expired(true, 2, 1L, t0 + 100 * minute))
        assertFalse(PasteStrip.expired(true, 2, 0L, t0))
    }

    @Test fun aChipOnScreenAtExpiryStaysUntilTheKeyboardCloses() {
        val o = offer(t0)
        // time passes beyond the timeout while it is showing: nothing looks at the clock (no timer); a restart of the field it is showing in is not an opening
        assertFalse(PasteStrip.onOpen(o, true, 15, t0, t0 + 20 * minute, restarting = true))
        assertTrue(o.visible(keep = true))
        o.onTyped(chipVisible = true, keep = true)
        assertTrue(o.visible(keep = true))
    }

    @Test fun openedAfterExpiryItIsNotShown() {
        val o = offer(t0)
        assertTrue(PasteStrip.onOpen(o, true, 15, t0, t0 + 16 * minute, restarting = false))
        assertFalse(o.visible(keep = true))
        o.sync(t0) // the same clip again: still not offered
        assertFalse(o.visible(keep = true))
    }

    @Test fun openedBeforeExpiryItIsShown() {
        val o = offer(t0)
        assertFalse(PasteStrip.onOpen(o, true, 15, t0, t0 + 14 * minute, restarting = false))
        assertTrue(o.visible(keep = true))
    }

    @Test fun openedAfterExpiryAnOrdinaryOrPrivateFieldOfferIsNotTouched() {
        val o = offer(t0)
        assertFalse(PasteStrip.onOpen(o, PasteStrip.keeps(true, false, fieldAllowed = false), 15, t0, t0 + 99 * minute, restarting = false))
        assertTrue(o.visible(), "the ordinary offer has no timeout")
    }

    // fields

    @Test fun keepNeverAppliesInPasswordIncognitoOrNoLearningFields() {
        assertTrue(PasteStrip.keeps(true, false, fieldAllowed = true))
        assertFalse(PasteStrip.keeps(true, false, fieldAllowed = PasteStrip.fieldAllowed(true, false, false)))
        assertFalse(PasteStrip.keeps(true, false, fieldAllowed = PasteStrip.fieldAllowed(false, true, false)))
        assertFalse(PasteStrip.keeps(true, false, fieldAllowed = PasteStrip.fieldAllowed(false, false, true)))
        assertTrue(PasteStrip.fieldAllowed(password = false, incognito = false, noLearning = false))
        assertFalse(PasteStrip.fieldAllowed(password = true, incognito = false, noLearning = false))
        assertFalse(PasteStrip.fieldAllowed(password = false, incognito = true, noLearning = false))
        assertFalse(PasteStrip.fieldAllowed(password = false, incognito = false, noLearning = true))
    }

    @Test fun anOrdinaryClipIsShownInAnIncognitoOrNoLearningFieldAsBefore() {
        assertTrue(PasteStrip.show(inputs(private = true)), "ordinary clip copied just now, private field: the chip is shown as before dev39")
    }

    @Test fun theRuleHidesTheChipInAPasswordFieldAndWhenTheOfferIsNotVisible() {
        assertTrue(PasteStrip.show(inputs()))
        assertFalse(PasteStrip.show(inputs(password = true)))
        assertFalse(PasteStrip.show(inputs(visible = false)))
    }

    @Test fun inAPrivateFieldTheOrdinaryRuleHoldsAfterTyping() {
        val keep = PasteStrip.keeps(true, false, fieldAllowed = false)
        val o = offer(); o.onTyped(chipVisible = true, keep = keep)
        assertFalse(o.visible(keep), "typing ends the offer as without the setting")
    }
}
