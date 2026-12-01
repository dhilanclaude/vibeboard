// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.SettingsBlock
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The long-press menus a person made, on real keyboards: applied by the keyboard like the built-in entries, reset, per layout, with the other settings that decide a menu. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PopupMenusKeyboardTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init { ShadowLog.setupLogging(); ShadowLog.stream = System.out }

    @AfterTest fun clean() {
        PopupEdits.publish(null)
        latinIME.prefs().edit { remove(PopupEdits.PREF); remove(Settings.PREF_VB_SELF_POPUP); remove(Settings.PREF_SHOW_NUMBER_ROW) }
    }

    private fun kb(layout: String = "qwerty", e: KeyboardElement = KeyboardElement.ALPHABET, mode: KeyboardMode = KeyboardMode.TEXT): Keyboard = PopupTestKit.build(latinIME, layout, e, mode)
    private fun plain(layout: String = "qwerty", e: KeyboardElement = KeyboardElement.ALPHABET, mode: KeyboardMode = KeyboardMode.TEXT): Keyboard =
        PopupEdits.withPlain { PopupTestKit.build(latinIME, layout, e, mode) }
    private fun Keyboard.key(label: String): Key = sortedKeys.first { it.label.equals(label, ignoreCase = true) }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()
    private fun store(layout: String, key: String, defaults: List<String>, wanted: List<String>) {
        val edit = PopupEdits.diff(defaults, wanted)
        PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.parse(latinIME.prefs().getString(PopupEdits.PREF, null)), layout, key, edit)).also { raw ->
            latinIME.prefs().edit { if (raw == null) remove(PopupEdits.PREF) else putString(PopupEdits.PREF, raw) }
        })
    }

    @Test fun theMenuOfEIsWhatThePersonMade() {
        val d = plain().key("e").specs()
        assertTrue(d.size >= 3, "default menu of e: $d")
        // add "€" and "ee", remove the second entry, move the first to the end
        val wanted = d.drop(2) + listOf(PopupEdits.literal("€"), PopupEdits.literal("ee"), d[0])
        store("qwerty", "e", d, wanted)
        for (element in listOf(KeyboardElement.ALPHABET, KeyboardElement.ALPHABET_MANUAL_SHIFTED)) {
            val k = kb(e = element).key("e")
            assertEquals(wanted, k.specs(), "menu of e in $element")
        }
        val k = kb().key("e")
        val euro = k.popupKeys!!.first { it.mSpec == "€" }
        assertEquals(0x20AC, euro.mCode); assertEquals("€", euro.mLabel)
        val ee = k.popupKeys!!.first { it.mSpec == "ee" }
        assertEquals(KeyCode.MULTIPLE_CODE_POINTS, ee.mCode); assertEquals("ee", ee.mOutputText); assertEquals("ee", ee.mLabel) // like a built-in entry of several characters
        assertTrue(k.hasLabelsInPopupKeys(), "a menu with a several-character entry is a menu of labels")
        assertFalse(k.popupKeys!!.any { it.mSpec == d[1] }, "the removed entry is gone")
        // every other key is exactly what it was
        val before = PopupTestKit.dump(plain(), "qwerty", KeyboardElement.ALPHABET, "x").filter { !it.contains("|e|") }
        val after = PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x").filter { !it.contains("|e|") }
        assertEquals(before, after)
    }

    @Test fun resetRestoresTheDefaultMenu() {
        val before = PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x")
        val d = plain().key("e").specs()
        store("qwerty", "e", d, listOf(PopupEdits.literal("€")) + d.reversed())
        assertNotEquals(before, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
        PopupEdits.publish(null)
        latinIME.prefs().edit { remove(PopupEdits.PREF) }
        assertEquals(before, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
    }

    @Test fun anEditBelongsToItsLayout() {
        val d = plain("qwerty").key("e").specs()
        store("qwerty", "e", d, listOf(PopupEdits.literal("€")))
        assertEquals(listOf("€"), kb("qwerty").key("e").specs())
        for (other in listOf("azerty", "qwertz", "dvorak", "swiftkey")) assertEquals(plain(other).key("e").specs(), kb(other).key("e").specs(), "layout $other")
    }

    @Test fun anEmptyMenuMakesTheKeyPlain() {
        val d = plain().key("e").specs()
        store("qwerty", "e", d, emptyList())
        val k = kb().key("e")
        assertTrue(k.popupKeys == null || k.popupKeys!!.isEmpty())
        assertFalse(k.isLongPressEnabled, "no menu: a long press opens nothing")
    }

    @Test fun aKeyThatHadNoMenuCanGetOne() {
        val key = plain().sortedKeys.first { it.label != null && it.label!!.length == 1 && Character.isLetter(it.label!![0]) && it.popupKeys == null }
        store("qwerty", key.label!!, emptyList(), listOf(PopupEdits.literal("€"), PopupEdits.literal("ee")))
        val k = kb().key(key.label!!)
        assertEquals(listOf("€", "ee"), k.specs())
        assertTrue(k.isLongPressEnabled)
    }

    @Test fun theOwnLetterSwitchLeavesAnEditedMenuAlone() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_VB_SELF_POPUP, true) }
        val d = plain().key("e").specs()
        // switch on, no edit: the own letter is entry 1 as before
        assertEquals("e", kb().key("e").specs().getOrNull(1))
        assertEquals("a", kb().key("a").specs().getOrNull(1))
        // an edit of e: exactly the person's menu, no own letter added
        store("qwerty", "e", d, listOf(PopupEdits.literal("€"), d[0]))
        assertEquals(listOf("€", d[0]), kb().key("e").specs())
        assertEquals("a", kb().key("a").specs().getOrNull(1)) // the keys that were not changed still have it
        // the person puts the own letter where the person wants it: it stays there
        val mine = d.take(3) + listOf("e")
        store("qwerty", "e", d, mine)
        assertEquals(mine, kb().key("e").specs())
        // the defaults the screen sees are those of HeliBoard, without the own letter
        assertFalse(plain().key("a").specs().contains("a"))
    }

    @Test fun theNumberRowAndTheDigitsOfTheMenuFollowTheSetting() {
        val d = plain().key("e").specs()
        store("qwerty", "e", d, d + PopupEdits.literal("€"))
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true) }
        helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
        val d2 = plain().key("e").specs()
        val live = kb().key("e").specs()
        assertEquals(d2 + "€", live, "the person's entry stays, the default follows the number row")
        // a digit key of the number row can have a menu of its own
        val digit = plain().sortedKeys.first { it.label == "3" }
        val dd = digit.specs()
        store("qwerty", "3", dd, listOf("¾") + dd)
        assertEquals(listOf("¾") + dd, kb().key("3").specs())
    }

    @Test fun theMenuOfAnyKeyIsTheEditAppliedToItsCurrentDefault() {
        // property over a whole layout, in a text field and in a web-address field (comma / period options): live menu == edit applied to the plain menu
        for (mode in listOf(KeyboardMode.TEXT, KeyboardMode.URL, KeyboardMode.EMAIL)) {
            val p = plain(mode = mode)
            var store = PopupEdits.EMPTY
            for (k in p.sortedKeys) {
                val label = k.label ?: continue
                if (k.iconName != null || label.isEmpty() || k.code <= 32 && k.code != KeyCode.MULTIPLE_CODE_POINTS) continue
                val d = k.specs()
                store = PopupEdits.with(store, "qwerty", label, PopupEdits.diff(d, listOf(PopupEdits.literal("€")) + d.drop(1).reversed() + d.take(1)))
            }
            PopupEdits.publish(PopupEdits.render(store))
            val live = kb(mode = mode)
            for (k in p.sortedKeys) {
                val label = k.label ?: continue
                val edit = store.edit("qwerty", label) ?: continue
                val want = PopupEdits.apply(k.specs(), edit)
                assertEquals(want, live.sortedKeys.first { it.label == label && it.x == k.x && it.y == k.y }.specs(), "key $label in $mode")
            }
            PopupEdits.publish(null)
        }
    }

    @Test fun anEditOfThePeriodKeepsWhatAWebAddressFieldAddsToIt() {
        val text = plain().key(".").specs()
        store("qwerty", ".", text, text.reversed() + PopupEdits.literal("€"))
        val url = plain(mode = KeyboardMode.URL).key(".").specs()
        val live = kb(mode = KeyboardMode.URL).key(".").specs()
        assertTrue(live.containsAll(url), "address-field entries $url missing from $live")
        assertTrue(live.contains("€"))
    }

    @Test fun theHintStaysUnlessItsEntryWasRemoved() {
        val p = plain().key("e")
        val hint = p.hintLabel
        val d = p.specs()
        if (hint == null || hint !in d) return // this configuration has no hint that comes from the menu
        store("qwerty", "e", d, d + PopupEdits.literal("€"))
        assertEquals(hint, kb().key("e").hintLabel, "the hint is kept while its entry is in the menu")
        store("qwerty", "e", d, d.filter { it != hint })
        assertNotEquals(hint, kb().key("e").hintLabel, "the hint went with its entry")
    }

    @Test fun theKeyboardCacheFollowsTheEdits() {
        val ei = EditorInfo()
        fun cached(): Keyboard = KeyboardLayoutSet.Builder(latinIME, ei, Settings.getValues()).setKeyboardGeometry(500, 300)
            .setSubtype(RichInputMethodSubtype.get(PopupTestKit.subtype("qwerty"))).build().getKeyboard(KeyboardElement.ALPHABET)
        val d = cached().key("e").specs()
        store("qwerty", "e", d, listOf(PopupEdits.literal("€")))
        assertEquals(listOf("€"), cached().key("e").specs(), "an edit made after the keyboard was cached")
        PopupEdits.publish(null); latinIME.prefs().edit { remove(PopupEdits.PREF) }
        assertEquals(d, cached().key("e").specs(), "a reset")
    }

    @Test fun editsAreInTheBackupAndNeverInTheStatistics() {
        val d = plain().key("e").specs()
        store("qwerty", "e", d, listOf(PopupEdits.literal("€"), PopupEdits.literal("ee")))
        val prefs = latinIME.prefs()
        val stored = prefs.getString(PopupEdits.PREF, null)
        assertNotNull(stored)
        // the data export's settings block: not even the name of the setting
        val block = SettingsBlock.renderFor(prefs)
        assertFalse(block.contains(PopupEdits.PREF), block.take(200)); assertFalse(block.contains("€")); assertFalse(block.contains(stored)); assertFalse(block.contains("popup_edits"))
        // the app's own settings backup: the preference is written and restored
        val out = ByteArrayOutputStream()
        helium314.keyboard.settings.preferences.settingsToJsonStream(prefs.all, out)
        val text = out.toString("UTF-8")
        assertTrue(text.contains(PopupEdits.PREF))
        prefs.edit { clear() }
        PopupEdits.publish(null)
        assertTrue(helium314.keyboard.settings.preferences.readJsonLinesToSettings(text.split("\n"), prefs))
        assertEquals(stored, prefs.getString(PopupEdits.PREF, null))
        PopupEdits.publish(stored)
        assertEquals(listOf("€", "ee"), kb().key("e").specs())
    }
}
