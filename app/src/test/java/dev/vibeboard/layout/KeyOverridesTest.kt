// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyType
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.TextKeyData
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The "Key layout" changes ([KeyOverrides]): editing keeps the letters of a layout distinct, the stored form is tolerant, the layer changes a key's label and code together. */
class KeyOverridesTest {
    @AfterTest fun clean() = KeyOverrides.publish(null)

    private val e = 'e'.code
    private val t = 't'.code
    private val shown = ('a'..'z').associate { it.code to it.code }

    @Test fun anotherKeyThatHasTheLetterSwapsWithThisOne() {
        val c = KeyOverrides.set(KeyOverrides.EMPTY, "qwerty", e, t, shown)
        assertEquals(mapOf(e to t, t to e), c.store.of("qwerty"))
        assertNull(c.removed); assertEquals(t, c.swappedWith)
    }

    @Test fun aLetterThatIsOnNoKeyReplacesAndTheOldOneIsGone() {
        val c = KeyOverrides.set(KeyOverrides.EMPTY, "qwerty", e, 0xe9, shown)
        assertEquals(mapOf(e to 0xe9), c.store.of("qwerty"))
        assertEquals(e, c.removed); assertNull(c.swappedWith)
    }

    @Test fun resettingAKeyBringsItsLetterBackAndSwapsBackWithTheKeyThatTookIt() {
        val first = KeyOverrides.set(KeyOverrides.EMPTY, "qwerty", e, t, shown)
        val nowShown = shown.toMutableMap().also { it.putAll(first.store.of("qwerty")) }
        val back = KeyOverrides.set(first.store, "qwerty", e, e, nowShown)
        assertTrue(back.store.isEmpty(), "both keys are back: nothing is stored")
        // a chain: e -> x (x is on no key), then t -> e (e is free now): then resetting e puts t's letter... the letters stay distinct
        val a = KeyOverrides.set(KeyOverrides.EMPTY, "qwerty", e, 0xe9, shown)
        val shownA = shown.toMutableMap().also { it.putAll(a.store.of("qwerty")) }
        val b = KeyOverrides.set(a.store, "qwerty", t, e, shownA)
        val shownB = shownA.toMutableMap().also { it.putAll(b.store.of("qwerty")) }
        assertEquals(setOf(e), setOf(shownB.getValue(t)))
        assertEquals(26, shownB.values.toSet().size, "the letters stay distinct")
    }

    @Test fun theStoredFormRoundTripsAndABrokenOneIsNoChange() {
        val c = KeyOverrides.set(KeyOverrides.EMPTY, "qwerty", e, t, shown).store
        val raw = KeyOverrides.render(c)!!
        assertEquals(c.layouts, KeyOverrides.parse(raw).layouts)
        assertEquals(raw, KeyOverrides.render(KeyOverrides.parse(raw)))
        assertNull(KeyOverrides.render(KeyOverrides.EMPTY))
        for (bad in listOf(null, "", "{", "[]", "{\"l\":5}", "{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"tt\"}}}", "{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"1\"}}}", "{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"t\",\"r\":\"t\"}}}"))
            assertTrue(KeyOverrides.parse(bad).isEmpty(), "value: $bad")
    }

    @Test fun theLayerChangesLabelAndCodeTogetherAndOnlyOfLetterKeys() {
        val m = mapOf(e to t, t to e)
        val letter = TextKeyData(label = "e")                          // a key of a simple layout: the code is the label's
        val withCode = TextKeyData(code = e, label = "e")
        val other = TextKeyData(code = KeyCode.UNSPECIFIED, label = "comma")
        val digit = TextKeyData(label = "3")
        val special = TextKeyData(code = KeyCode.SHIFT, label = "e")
        val r1 = KeyOverrides.remap(letter, m); assertEquals("t", r1.label); assertEquals(KeyCode.UNSPECIFIED, r1.code)
        val r2 = KeyOverrides.remap(withCode, m); assertEquals("t", r2.label); assertEquals(t, r2.code)
        assertSame(other, KeyOverrides.remap(other, m)); assertSame(digit, KeyOverrides.remap(digit, m)); assertSame(special, KeyOverrides.remap(special, m))
        assertSame(letter, KeyOverrides.remap(letter, emptyMap()))
    }

    @Test fun theLayerIsAppliedPerLayoutAndIsTheSameListWhileNothingIsChanged() {
        val rows = mutableListOf(mutableListOf<helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyData>(TextKeyData(label = "e"), TextKeyData(label = "t")))
        assertSame(rows, KeyOverrides.apply("qwerty", rows))
        KeyOverrides.publish("{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"t\",\"t\":\"e\"}}}")
        assertSame(rows, KeyOverrides.apply("azerty", rows))
        val changed = KeyOverrides.apply("qwerty", rows)
        assertEquals(listOf("t", "e"), changed.single().map { it.label })
        assertEquals(listOf("e", "t"), rows.single().map { it.label }, "the parsed list (the layout cache) is not changed")
        // keyboards made as the layout file has them (the screen names the keys by their file letters)
        KeyOverrides.withoutOverrides { assertSame(rows, KeyOverrides.apply("qwerty", rows)) }
        assertEquals(listOf("t", "e"), KeyOverrides.apply("qwerty", rows).single().map { it.label })
    }

    @Test fun theCacheStampFollowsTheStoredValue() {
        val s0 = KeyOverrides.stamp()
        KeyOverrides.publish("{\"v\":1,\"l\":{\"qwerty\":{\"e\":\"t\",\"t\":\"e\"}}}")
        assertTrue(KeyOverrides.stamp() != s0)
        KeyOverrides.publish(null)
        assertEquals(0, KeyOverrides.stamp())
    }
}
