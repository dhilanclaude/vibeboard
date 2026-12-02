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
        password: Boolean = false, private: Boolean = false, expired: Boolean = false, visible: Boolean = true,
    ) = PasteStrip.Inputs(true, password, visible, true, false, false, false, false, false, false, expired = expired)

    @Test fun theSettingIsOffByDefaultAndTheTimeoutIsNone() {
        assertFalse(PasteStrip.DEFAULT_KEEP)
        assertEquals(0, PasteStrip.DEFAULT_KEEP_HOURS)
        assertEquals(listOf(0, 1, 6, 24, 168), PasteStrip.KEEP_HOURS_CHOICES)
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

    // the timeout

    private val hour = 3_600_000L
    private val t0 = 1_800_000_000_000L

    @Test fun noTimeoutNeverExpires() {
        assertFalse(PasteStrip.expired(true, 0, t0, t0 + 400 * 24 * hour))
    }

    @Test fun aTimeoutExpiresAfterItsHours() {
        assertFalse(PasteStrip.expired(true, 6, t0, t0 + 6 * hour))
        assertTrue(PasteStrip.expired(true, 6, t0, t0 + 6 * hour + 1))
        assertFalse(PasteStrip.expired(true, 168, t0, t0 + 167 * hour))
        assertTrue(PasteStrip.expired(true, 168, t0, t0 + 169 * hour))
    }

    @Test fun aTimeoutOnlyAppliesToAKeptClip() {
        assertFalse(PasteStrip.expired(false, 1, t0, t0 + 100 * hour))
    }

    @Test fun aClipWithoutARealStampNeverExpires() {
        assertFalse(PasteStrip.expired(true, 1, 1L, t0 + 100 * hour))
        assertFalse(PasteStrip.expired(true, 1, 0L, t0))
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

    @Test fun theRuleHidesTheChipInAPrivateFieldAndWhenExpired() {
        assertTrue(PasteStrip.show(inputs()))
        assertFalse(PasteStrip.show(inputs(password = true)))
        assertFalse(PasteStrip.show(inputs(expired = true)))
        assertFalse(PasteStrip.show(inputs(visible = false)))
    }

    @Test fun inAPrivateFieldTheOrdinaryRuleHoldsAfterTyping() {
        val keep = PasteStrip.keeps(true, false, fieldAllowed = false)
        val o = offer(); o.onTyped(chipVisible = true, keep = keep)
        assertFalse(o.visible(keep), "typing ends the offer as without the setting")
    }
}
