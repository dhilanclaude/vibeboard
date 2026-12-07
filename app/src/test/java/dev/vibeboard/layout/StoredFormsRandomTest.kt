// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** random edits of the stored forms must survive store -> text -> store, and keep their invariants. */
class StoredFormsRandomTest {
    @Test fun randomLetterChangesKeepTheMappingAndTheStoredFormIntact() {
        val rnd = Random(7)
        val letters = ('a'..'z').map { it.code } + listOf(0xe9, 0xe8, 0xdf, 0x131)
        val layoutLetters = ('a'..'z').map { it.code }
        var store = KeyOverrides.EMPTY
        for (step in 0 until 3000) {
            val scope = "qwerty"
            val shown = layoutLetters.associateWith { store.of(scope)[it] ?: it }
            val original = layoutLetters.random(rnd)
            val new = if (rnd.nextInt(5) == 0) original else letters.random(rnd)
            val ch = KeyOverrides.set(store, scope, original, new, shown)
            store = ch.store
            val m = store.of(scope)
            assertTrue(m.values.toSet().size == m.size, "step $step: not injective $m")
            val shownNow = layoutLetters.map { m[it] ?: it }
            assertEquals(shownNow.size, shownNow.toSet().size, "step $step: two keys show one letter: $m")
            assertEquals(new, m[original] ?: original, "step $step: the key did not get the letter")
            val back = KeyOverrides.parse(KeyOverrides.render(store))
            assertEquals(m, back.of(scope), "step $step: the stored form lost a change")
        }
    }

    @Test fun randomFunctionKeyEditsRoundTrip() {
        val rnd = Random(11)
        val texts = listOf("A", "é", "😀", "ab", "123456", "\$\$\$", "%", "@", "#", "€", "日本")
        var keys = emptyMap<String, FnKeys.Edit>()
        for (step in 0 until 500) {
            val id = FnKeys.IDS.random(rnd)
            val e = FnKeys.Edit(action = if (rnd.nextBoolean()) FnKeys.IDS.random(rnd) else null, text = if (rnd.nextBoolean()) texts.random(rnd) else null)
            val s = FnKeys.withOn(FnKeys.Store(keys), null, id, e)
            keys = s.keys
            val back = FnKeys.parse(FnKeys.render(s))
            assertEquals(s.keys, back.keys, "step $step")
        }
    }

    @Test fun randomMenuEditsRoundTripAndApply() {
        val rnd = Random(5)
        val pool = listOf("é", "è", "3", "!icon/settings_key|!code/-10", "a|b", "\\|", "ab", "x y", "€", "😀", "\$\$\$", "!x")
        for (step in 0 until 2000) {
            val defaults = pool.shuffled(rnd).take(rnd.nextInt(0, 6))
            val wanted = pool.shuffled(rnd).take(rnd.nextInt(0, 8))
            val hint = if (rnd.nextInt(3) == 0) listOf(PopupEdits.HINT_NONE) .random(rnd) else wanted.randomOrNull(rnd)?.takeIf { rnd.nextBoolean() }
            val edit = PopupEdits.diff(defaults, wanted, hint)
            if (edit == null) { assertEquals(defaults, wanted.distinct(), "step $step"); continue }
            assertEquals(wanted.distinct(), PopupEdits.apply(defaults, edit), "step $step: apply(diff) is not the wanted menu")
            val s = PopupEdits.with(PopupEdits.EMPTY, "qwerty", "a", edit)
            val back = PopupEdits.parse(PopupEdits.render(s)).edit("qwerty", "a")
            assertEquals(edit, back, "step $step: the stored form changed the edit")
        }
    }
}
