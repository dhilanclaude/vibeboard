// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
import dev.vibeboard.collect.VbTouch
import dev.vibeboard.engine.decode.CharModel
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.DecoderParams
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.engine.decode.UnigramLm
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** "Key layout" on real keyboards: the letters of a layout changed, label and output together, the shifted form, the popups of the new letter, the key priors and the decoder. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class KeyLayoutKeyboardTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init {
        ShadowLog.setupLogging(); ShadowLog.stream = System.out
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) }
    }

    @AfterTest fun clean() {
        KeyOverrides.publish(null); PopupEdits.publish(null)
        latinIME.prefs().edit { remove(KeyOverrides.PREF); remove(PopupEdits.PREF); remove(Settings.PREF_SHOW_NUMBER_ROW) }
    }

    private val swap = "{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"t\",\"t\":\"e\"}}}"

    private fun kb(e: KeyboardElement = KeyboardElement.ALPHABET): Keyboard = PopupTestKit.build(latinIME, "qwerty", e)
    private fun Keyboard.at(x: Int, y: Int): Key = sortedKeys.first { it.x == x && it.y == y }
    private fun Keyboard.key(label: String): Key = sortedKeys.first { it.label == label }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()

    @Test fun withNoChangeTheLayoutIsTheLayoutFile() {
        val a = PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x")
        KeyOverrides.publish(null)
        assertEquals(a, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
        // a layout that is not the one that was changed is untouched
        KeyOverrides.publish("{\"v\":1,\"l\":{\"azerty\":{\"e\":\"t\",\"t\":\"e\"}}}")
        assertEquals(a, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
    }

    @Test fun aSwappedPairShowsAndTypesTheNewLetters() {
        val stock = kb()
        val eAt = stock.key("e").let { it.x to it.y }; val tAt = stock.key("t").let { it.x to it.y }
        KeyOverrides.publish(swap)
        val k = kb()
        // label and output change together: the key at e's place shows t and types t (code and label)
        assertEquals("t", k.at(eAt.first, eAt.second).label); assertEquals('t'.code, k.at(eAt.first, eAt.second).code)
        assertEquals("e", k.at(tAt.first, tAt.second).label); assertEquals('e'.code, k.at(tAt.first, tAt.second).code)
        // the other keys are as they were
        fun others(b: Keyboard) = PopupTestKit.dump(b, "qwerty", KeyboardElement.ALPHABET, "x").filter { l -> l.split("|")[3].let { it != "e" && it != "t" } }
        assertEquals(others(stock), others(k))
        // the shifted form is the capital of the new letter
        val up = kb(KeyboardElement.ALPHABET_MANUAL_SHIFTED)
        assertEquals("T", up.at(eAt.first, eAt.second).label); assertEquals('T'.code, up.at(eAt.first, eAt.second).code)
    }

    @Test fun theNewLetterHasItsOwnLongPressMenu() {
        val stock = kb()
        val eMenu = stock.key("e").specs()
        assertTrue(eMenu.isNotEmpty(), "e has a menu of accents in this configuration")
        KeyOverrides.publish(swap)
        val k = kb()
        // the key that types e now (t's cell) has the menu of the letter e (its accents), the key that types t (e's cell) the one of t
        // (the number that a key has in its menu belongs to the place: the key that types e now has the number of t's place)
        fun letters(l: List<String>) = l.filter { !(it.length == 1 && it[0].isDigit()) }
        assertEquals(letters(eMenu), letters(k.key("e").specs()))
        assertEquals(letters(stock.key("t").specs()), letters(k.key("t").specs()))
    }

    @Test fun aLongPressMenuEditFollowsTheLetter() {
        KeyOverrides.publish(swap)
        val d = PopupEdits.withPlain { kb().key("e") }.specs()
        PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", "e", PopupEdits.diff(d, listOf(PopupEdits.literal("€")) + d))))
        assertEquals(listOf("€") + d, kb().key("e").specs(), "the edit is the letter's: it is on the key that types e now")
        KeyOverrides.publish(null)
        // and goes back with the letter (the number of the menu is the place's: the original e place has 3 where t's place had 5)
        assertEquals(listOf("€") + d.map { if (it == "5") "3" else it }, kb().key("e").specs())
    }

    @Test fun aLetterReplacedByAnotherOneChangesOnlyThatKey() {
        val stock = kb()
        val at = stock.key("q").let { it.x to it.y }
        KeyOverrides.publish("{\"v\":1,\"l\":{\"qwerty\":{\"q\":\"é\"}}}")
        val k = kb()
        assertEquals("é", k.at(at.first, at.second).label); assertEquals(0xe9, k.at(at.first, at.second).code)
        assertTrue(k.sortedKeys.none { it.label == "q" })
    }

    @Test fun theKeyboardCacheFollowsTheChange() {
        val ei = android.view.inputmethod.EditorInfo()
        fun cached(): Keyboard = helium314.keyboard.keyboard.KeyboardLayoutSet.Builder(latinIME, ei, Settings.getValues()).setKeyboardGeometry(500, 300)
            .setSubtype(helium314.keyboard.latin.RichInputMethodSubtype.get(PopupTestKit.subtype("qwerty"))).build().getKeyboard(KeyboardElement.ALPHABET)
        val before = cached().sortedKeys.map { it.label }
        KeyOverrides.publish(swap)
        val after = cached().sortedKeys.map { it.label }
        assertTrue(before != after && after.indexOf("t") == before.indexOf("e"))
        KeyOverrides.publish(null)
        assertEquals(before, cached().sortedKeys.map { it.label })
    }

    @Test fun theDecoderFindsWordsOnARemappedLayoutAndTheKeysKeepTheirCells() {
        val stock = VbTouch.geometryUncached(kb())!!
        KeyOverrides.publish(swap)
        val remapped = VbTouch.geometryUncached(kb())!!
        // the key that types t is in the cell where e was; the cell centers did not move
        assertEquals(stock.centreX('e'.code), remapped.centreX('t'.code)); assertEquals(stock.centreY('e'.code), remapped.centreY('t'.code))
        assertEquals(stock.centreX('t'.code), remapped.centreX('e'.code))
        // the profile (the key it names its keys by: the cell) is the one of the stock layout: what was learned there applies
        assertEquals(stock.profile.signature, remapped.profile.signature)
        val kg = ShadowTouch.keyboardGeometry(remapped)
        assertTrue(ShadowTouch.usable(kg))
        val lex = Lexicon.of("the" to 5000L, "tree" to 400L, "to" to 2800L, "he" to 1200L, "hello" to 400L, "help" to 380L, "set" to 300L, "see" to 350L, "tea" to 200L, "that" to 1500L,
            "need" to 300L, "ten" to 150L, "get" to 500L, "yes" to 400L, "what" to 900L)
        val uni = UnigramLm(lex, CharModel(lex.words))
        val d = Decoder(lex, TouchModel.simple(kg, 0.25, tailWeight = 0.1), uni, DecoderParams())
        for (word in listOf("the", "tree", "hello", "need", "get", "what")) {
            val pts = word.map { kg.byCode[it.code]!! }
            val r = d.decode(DoubleArray(pts.size) { pts[it].cx }, DoubleArray(pts.size) { pts[it].cy }, emptyList())
            assertEquals(word, r.output, "$word typed on the keys of the remapped layout")
        }
        // a slip onto the neighbor of a letter of the changed pair is corrected on the new geometry: "hrllo" (r beside the key that types e now) is "hello"
        val slip = "hrllo".map { kg.byCode[it.code]!! }
        assertEquals("hello", d.decode(DoubleArray(slip.size) { slip[it].cx }, DoubleArray(slip.size) { slip[it].cy }, emptyList()).output)
    }
}
