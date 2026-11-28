// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.collect.Keep
import dev.vibeboard.typing.EditorTrace
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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
/**
 * The editor trace in private fields (incognito, no learning, no suggestions): nothing without the user's switch except one entry saying how many
 * events were not recorded; with the switch, entries without fingerprints marked priv=1; password-like fields never.
 */
class VbTracePrivateTest : VbInputHarness() {
    @AfterTest fun off() { EditorTrace.start(false, false, null, 0, 0, false); Keep.setPrivate(false) }

    private fun privateField(switch: Boolean) {
        EditorTrace.start(true, false, true, switch, "com.example.search", 0x80001, 0xe000003, false)
        Keep.setPrivate(true) // what VbCollect.fieldStarting does right after
    }

    @Test fun `switch off, nothing is recorded in a private field and the first entry after it says how many events were not`() {
        EditorTrace.start(true, false, "p", 0x24001, 0x6, false)
        type("a")
        val before = EditorTrace.size()
        privateField(false)
        type("qzx qzx")
        assertEquals(before, EditorTrace.size(), "nothing recorded from the private field")
        assertFalse(EditorTrace.export().contains("com.example.search"), "not even its package")
        Keep.setPrivate(false)
        EditorTrace.start(true, false, false, false, "p", 0x24001, 0x6, false)
        type("b")
        val lines = EditorTrace.export().lines()
        assertTrue(lines.any { Regex("cb=private-gap args=\\[events=[1-9]\\d*]").containsMatchIn(it) }, lines.takeLast(5).toString())
    }

    @Test fun `switch on, entries from a private field are marked and carry no fingerprints`() {
        privateField(true)
        type("qzx qzx")
        backspace()
        val lines = EditorTrace.export().lines().filter { it.isNotEmpty() }
        assertTrue(lines.size > 5, lines.size.toString())
        assertTrue(lines.all { it.endsWith(" priv=1") }, lines.firstOrNull { !it.endsWith(" priv=1") })
        assertTrue(lines.none { it.contains(" fp=") }, "no fingerprints of results")
        assertTrue(lines.none { Regex("cache=\\d+/").containsMatchIn(it) }, "no fingerprint of the cache")
        assertFalse(EditorTrace.export().contains("qzx"), "no text")
        assertTrue(lines.none { Regex("key=\\d+").containsMatchIn(it) }, "no key codes of key events: a code says which letter was typed")
        assertTrue(lines.any { Regex("res=\\[len=\\d+]").containsMatchIn(it) }, "lengths stay")
    }

    @Test fun `a password field records nothing, whatever the switch says`() {
        EditorTrace.start(true, true, true, true, "p", 0x81, 0, false)
        Keep.setPrivate(true)
        type("secret")
        assertEquals(0, EditorTrace.size())
    }

    @Test fun `a password field records nothing with the private switch on, even where only the gate says it is a password field`() {
        // the editor info says nothing about a password (hard-off false), the collection runtime closed the gate for one: the second layer
        EditorTrace.start(true, false, true, true, "p", 0x81, 0, false)
        Keep.setPrivate(true, true)
        val refused = Keep.refusedCount()
        val before = EditorTrace.size()
        type("secret qzx")
        assertEquals(before, EditorTrace.size(), "no entry")
        assertFalse(EditorTrace.export().contains("private-gap"), "not even a gap marker: the count of events is not recorded")
        assertTrue(Keep.refusedCount() > refused, "only the in-memory refusal count advanced")
        // a password field of the next kind does the same, and a field after it records again
        Keep.setPrivate(false)
        EditorTrace.start(true, false, false, false, "p", 0x24001, 0x6, false)
        type("b")
        assertTrue(EditorTrace.size() > before, "an ordinary field after it records")
        assertFalse(EditorTrace.export().contains("private-gap"), "the password field left no gap entry behind")
    }

    @Test fun `the switch does nothing while the editor trace itself is off`() {
        EditorTrace.start(false, false, true, true, "p", 0x80001, 0, false)
        Keep.setPrivate(true)
        type("ab")
        assertEquals(0, EditorTrace.size())
    }
}
