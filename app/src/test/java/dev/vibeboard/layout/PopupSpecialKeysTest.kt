// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import android.content.Context
import helium314.keyboard.keyboard.internal.KeySpecParser
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.getCodeForToolbarKey
import helium314.keyboard.latin.utils.isVibeboardPinned
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Add special key...": every offered special key is a popup spec that HeliBoard's own parser reads as that key (icon, code), in the form KeyLabel makes of the same label. */
@RunWith(RobolectricTestRunner::class)
class PopupSpecialKeysTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()

    @Test fun everyToolbarKeyIsOfferedExceptTheOnesThatDoNothingFromAMenu() {
        val ids = SpecialKeys.all().mapNotNull { it.toolbar }.toSet()
        assertEquals(ToolbarKey.entries.filter { !it.isVibeboardPinned }.toSet() - setOf(ToolbarKey.BACKGROUND_GATHERING, ToolbarKey.CLEAR_CLIPBOARD, ToolbarKey.CLOSE_HISTORY), ids)
        for (k in listOf(ToolbarKey.SETTINGS, ToolbarKey.CLIPBOARD, ToolbarKey.EMOJI, ToolbarKey.VOICE, ToolbarKey.UNDO, ToolbarKey.REDO, ToolbarKey.COPY, ToolbarKey.PASTE, ToolbarKey.SELECT_ALL, ToolbarKey.ONE_HANDED, ToolbarKey.NUMPAD))
            assertTrue(k in ids, "$k is offered")
    }

    @Test fun aToolbarKeyIsInsertedInTheFormTheLayoutSyntaxMakesOfIt() {
        // the comma key's built-in "settings" entry is "!icon/settings_key|!code/key_settings"; a layout label "settings" becomes "!icon/settings|!code/<the toolbar's code>"
        for (s in SpecialKeys.all().filter { it.toolbar != null }) {
            val tk = s.toolbar!!
            assertEquals("!icon/${tk.name.lowercase()}|!code/${getCodeForToolbarKey(tk)}", s.spec, "spec of $tk")
            assertEquals(tk.name.lowercase(), KeySpecParser.getIconName(s.spec), "icon of $tk")
            assertEquals(getCodeForToolbarKey(tk), KeySpecParser.getCode(s.spec), "code of $tk")
            assertNull(KeySpecParser.getLabel(s.spec), "an icon entry has no label")
        }
    }

    @Test fun theOtherSpecialKeysUseTheCodesOfKeyCode() {
        val byId = SpecialKeys.all().associateBy { it.id }
        assertEquals(KeyCode.LANGUAGE_SWITCH, KeySpecParser.getCode(byId.getValue("language_switch").spec))
        assertEquals(KeyCode.DELETE, KeySpecParser.getCode(byId.getValue("delete").spec))
        assertEquals(KeyCode.EMOJI_SEARCH, KeySpecParser.getCode(byId.getValue("emoji_search").spec))
        assertEquals(KeyCode.TAB, KeySpecParser.getCode(byId.getValue("tab").spec))
        assertEquals(KeyCode.ESCAPE, KeySpecParser.getCode(byId.getValue("escape").spec))
        assertEquals(KeyCode.CTRL, KeySpecParser.getCode(byId.getValue("ctrl").spec))
        assertEquals(KeyCode.ALT, KeySpecParser.getCode(byId.getValue("alt").spec))
        assertEquals(KeyCode.FN, KeySpecParser.getCode(byId.getValue("fn").spec))
        assertEquals(KeyCode.META, KeySpecParser.getCode(byId.getValue("meta").spec))
        assertEquals(KeyCode.TIMESTAMP, KeySpecParser.getCode(byId.getValue("timestamp").spec))
        assertEquals(0x200C, KeySpecParser.getCode(byId.getValue("zwnj").spec)) // types the zero-width non-joiner
        assertEquals("zwnj_key", KeySpecParser.getIconName(byId.getValue("zwnj").spec))
        assertEquals("ESC", KeySpecParser.getLabel(byId.getValue("escape").spec)) // a text key, shown by its label
    }

    @Test fun thePageSwitchesEnterAndSpaceAreOffered() {
        val byId = SpecialKeys.all().associateBy { it.id }
        assertEquals(KeyCode.SYMBOL, KeySpecParser.getCode(byId.getValue("symbols").spec))
        assertEquals(KeyCode.ALPHA, KeySpecParser.getCode(byId.getValue("letters").spec))
        assertEquals("?123", KeySpecParser.getLabel(byId.getValue("symbols").spec))
        assertEquals("abc", KeySpecParser.getLabel(byId.getValue("letters").spec))
        assertEquals(10, KeySpecParser.getCode(byId.getValue("enter").spec))
        assertEquals(KeyboardIconsSet.NAME_ENTER_KEY, KeySpecParser.getIconName(byId.getValue("enter").spec))
        assertEquals(32, KeySpecParser.getCode(byId.getValue("space").spec))
        assertEquals(KeyboardIconsSet.NAME_SPACE_KEY_FOR_NUMBER_LAYOUT, KeySpecParser.getIconName(byId.getValue("space").spec))
    }

    @Test fun theKeysThatCannotWorkInAMenuAreListedWithAReasonAndNotOffered() {
        val un = SpecialKeys.unavailable()
        assertEquals(setOf("shift", "caps_lock", "symbol_alpha", "clear_clipboard", "close_history"), un.map { it.id }.toSet())
        for (u in un) {
            assertTrue(u.name(ctx).isNotBlank(), "name of ${u.id}")
            assertTrue(ctx.getString(u.reason).length > 20, "reason of ${u.id}")
        }
        // none of them is also offered: not by id, not by the code a spec would carry, and the press-only ones are the three modifier codes
        val offered = SpecialKeys.all()
        assertTrue(offered.none { o -> un.any { it.id == o.id } })
        val codes = offered.map { KeySpecParser.getCode(it.spec) }.toSet()
        for (c in listOf(KeyCode.SHIFT, KeyCode.CAPS_LOCK, KeyCode.SYMBOL_ALPHA)) assertFalse(c in codes, "code $c is not offered")
        assertTrue(offered.mapNotNull { it.toolbar }.none { it == ToolbarKey.CLEAR_CLIPBOARD || it == ToolbarKey.CLOSE_HISTORY })
    }

    @Test fun theListHasNoDuplicatesAndEveryEntryHasAName() {
        val all = SpecialKeys.all()
        assertEquals(all.size, all.map { it.spec }.toSet().size, "one spec per special key")
        assertEquals(all.size, all.map { it.id }.toSet().size, "one id per special key")
        for (s in all) assertTrue(s.name(ctx).isNotBlank(), "name of ${s.id}")
        assertNotNull(all.firstOrNull { it.id == "settings" })
    }
}
