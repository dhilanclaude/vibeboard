// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.collect.TestKb
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * After the cursor moved (a tap inside the text, an editor that restarts the input), the key prior of the NEW position is asked for at once, with the
 * letters before the cursor and the previous words there: a tap after any pause has a prior (the fake prior only records what it was computed for).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbKeyPriorMoveTest : VbInputHarness() {
    private val g = TestKb.geometry
    private val kg = ShadowTouch.keyboardGeometry(g)
    private val touch = TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0)
    private val asked = ArrayList<Pair<String, List<String>>>()

    @BeforeTest fun priors() {
        KeyPriors.resetForTest()
        KeyPriors.enabled = true
        KeyPriors.setShownForTest(g)
        KeyPriors.runner = { it.run() }
        KeyPriors.compute = { r ->
            asked.add(Pair(r.typed, r.context))
            val n = KeyPrior.CODES.size
            KeyPriors.Snapshot(r.stateId, g.profile.signature, KeyPrior(DoubleArray(n) { 1.0 / n }, 1.0, r.taps.size), touch, kg, ahead = r.ahead)
        }
        asked.clear()
    }

    @AfterTest fun reset() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT }

    /** a field with [text]; startField reads the preference again (default off), so the setting is switched on after it */
    private fun prep(text: String) { setText(text); KeyPriors.enabled = true; KeyPriors.setShownForTest(g); asked.clear() }

    private fun ready() = KeyPriors.latest()?.let { it.stateId == KeyPriors.currentState() } == true

    @Test fun `a tap inside a word of the text asks for the prior of that position`() {
        prep("we hello")
        ShadowInputMethodService.selectionStart = 6; ShadowInputMethodService.selectionEnd = 6   // the user tapped after "hel"
        latinIME.onUpdateSelection(8, 8, 6, 6, -1, -1)
        handleMessages()                                                                           // the delayed resume of the word under the cursor
        assertTrue(ready(), "a prior is in effect for the state after the move")
        assertEquals(Pair("hel", listOf("we")), asked.last(), "computed for the letters before the cursor and the previous words")
    }

    @Test fun `a tap between words asks for the prior of a word start`() {
        prep("we hello you")
        ShadowInputMethodService.selectionStart = 3; ShadowInputMethodService.selectionEnd = 3
        latinIME.onUpdateSelection(12, 12, 3, 3, -1, -1)
        handleMessages()
        assertTrue(ready())
        assertEquals("", asked.last().first)
    }

    @Test fun `a tap inside the word being typed asks for the prior of the letters before the cursor`() {
        prep("")
        typeAt("hel")
        asked.clear()
        ShadowInputMethodService.selectionStart = 2; ShadowInputMethodService.selectionEnd = 2
        latinIME.onUpdateSelection(3, 3, 2, 2, 0, 3)       // the cursor moved one letter back inside the composing word
        handleMessages()
        assertTrue(ready(), "the prior of the new position is in effect after the move")
        // (the word typed in this harness has no taps of its own keys, so its states were given taps and computed while it was typed: the state after the move may be a kept prior, computed before; what is asked for is what counts)
        assertEquals("he", KeyPriors.lastAsk?.first)
    }
}
