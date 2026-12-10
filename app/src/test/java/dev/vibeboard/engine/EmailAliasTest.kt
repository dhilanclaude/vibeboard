// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.FieldClass
import dev.vibeboard.collect.FieldLearn
import dev.vibeboard.engine.decode.Cov2
import dev.vibeboard.engine.decode.Key
import dev.vibeboard.engine.decode.KeyParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.decode.TouchModel
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * E-mail fields use the ordinary layout's learned key shapes for the keys the two layouts share (the e-mail layout differs from the ordinary one only by the @ key), also
 * when the e-mail layout has a model of its own that is empty (the printed-center default) or sparse (a few taps learned there). Synthetic layouts and numbers only.
 */
@RunWith(RobolectricTestRunner::class)
class EmailAliasTest {
    private val ordinarySig = "ordinary-layout"
    private val emailSig = "email-layout"

    /** a 1000 px wide letters layout (P = 100): three letter rows and a space bar; [withAt] adds an @ key left of the bar's row, which is all that differs */
    private fun layout(withAt: Boolean): KeyboardGeometry {
        val keys = ArrayList<Key>()
        val rows = listOf("qwertyuiop" to 50.0, "asdfghjkl" to 100.0, "zxcvbnm" to 150.0)
        for ((r, row) in rows.withIndex()) for ((i, c) in row.first.withIndex()) keys += Key(c.code, row.second + 100.0 * i, 50.0 + 100.0 * r, 100.0, 100.0)
        keys += Key(32, 500.0, 350.0, 500.0, 100.0)
        if (withAt) keys += Key('@'.code, 150.0, 350.0, 100.0, 100.0)
        return KeyboardGeometry(1000.0, 100.0, keys)
    }
    private val ordinary = layout(false)
    private val email = layout(true)
    private val cov = Cov2(0.09, 0.0, 0.09)

    /** a model whose keys sit [shift] (P units) right of the printed place for the codes in [shifted], with [n] taps behind each */
    private fun model(g: KeyboardGeometry, shifted: Map<Int, Double>, n: Double) =
        TouchModel(g, g.keys.map { KeyParams(it.code, shifted[it.code] ?: 0.0, 0.0, cov, n) }, 0.0, 4.0, 0.002)

    /** the learned centers of [g]: [shiftX] px right for the codes in it, the others at their printed place, with [n] taps behind each */
    private fun table(sig: String, g: KeyboardGeometry, shiftX: Map<Int, Float>, n: Int) =
        OffsetTable(sig, g.keys.map { KeyOffset(it.code, shiftX[it.code] ?: 0f, 0f, n, 0f) }, emptyList())

    @Test fun learnedCentersAreFilledKeyByKeyToo() {
        val src = table(ordinarySig, ordinary, mapOf('a'.code to 30f, 's'.code to -10f), 60)
        val none = AliasFill.fillOffsets(emailSig, null, src, email, ordinary)!!
        assertEquals(30f, none[('a').code]!!.x); assertEquals(-10f, none[('s').code]!!.x); assertNull(none['@'.code], "no counterpart for the @ key")
        val sparse = OffsetTable(emailSig, email.keys.map { when (it.code) { 'e'.code -> KeyOffset(it.code, 7f, 0f, 40, 0f); 's'.code -> KeyOffset(it.code, 1f, 0f, 2, 0f); else -> KeyOffset(it.code, 0f, 0f, 0, 0f) } }, emptyList())
        val out = AliasFill.fillOffsets(emailSig, sparse, src, email, ordinary)!!
        assertEquals(7f, out['e'.code]!!.x, "own data kept"); assertEquals(-10f, out['s'.code]!!.x, "a few own taps: the ordinary layout's"); assertEquals(30f, out['a'.code]!!.x)
        assertEquals(0, out['@'.code]!!.n)
        assertSame(sparse, AliasFill.fillOffsets(emailSig, sparse, table(ordinarySig, ordinary, emptyMap(), 0), email, ordinary), "nothing to borrow: the same table")
    }

    @BeforeTest fun reset() { HitEngine.reset(); KeyPriors.resetForTest(); FieldLearn.set(false, false, FieldClass.NORMAL) }
    @AfterTest fun after() { HitEngine.reset(); KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; FieldLearn.set(true, true, FieldClass.NORMAL) }

    @Test fun theLayoutsDifferOnlyByTheAtKey() {
        assertTrue(KeyPriors.sameLetterCells(ordinary, email))
        assertNull(ordinary.byCode['@'.code]); assertNotNull(email.byCode['@'.code])
    }

    @Test fun anEmptyOwnModelTakesEveryKeyTheLayoutsShare() {
        val own = TouchModel.simple(email, 0.3)   // the printed-center default: no taps
        val src = model(ordinary, mapOf('a'.code to 0.3, 'e'.code to -0.2), 60.0)
        val out = AliasFill.fill(own, src)
        assertEquals(0.3, out.param('a'.code).ox, 1e-9); assertEquals(-0.2, out.param('e'.code).ox, 1e-9)
        assertEquals(60.0, out.param('s'.code).n, 0.0, "every shared key has the ordinary layout's taps behind it")
        assertEquals(0.0, out.param('@'.code).n, 0.0, "the @ key has no counterpart: it stays as it was")
        assertEquals(0.0, out.param('@'.code).ox, 0.0)
    }

    @Test fun aSparseOwnModelKeepsWhatItKnowsAndIsFilledWhereItLacks() {
        val own = TouchModel(email, email.keys.map { when (it.code) {
            'e'.code -> KeyParams(it.code, -0.1, 0.0, cov, 40.0)    // enough own taps: stays
            's'.code -> KeyParams(it.code, 0.05, 0.0, cov, 3.0)      // a few taps: the ordinary layout has more
            else -> KeyParams(it.code, 0.0, 0.0, cov, 0.0)
        } }, 0.0, 4.0, 0.002)
        val src = model(ordinary, mapOf('a'.code to 0.3, 'e'.code to -0.2, 's'.code to 0.15), 60.0)
        val out = AliasFill.fill(own, src)
        assertEquals(-0.1, out.param('e'.code).ox, 1e-9, "a key with its own data is not overwritten")
        assertEquals(40.0, out.param('e'.code).n, 0.0)
        assertEquals(0.15, out.param('s'.code).ox, 1e-9); assertEquals(60.0, out.param('s'.code).n, 0.0)
        assertEquals(0.3, out.param('a'.code).ox, 1e-9)
    }

    @Test fun nothingIsBorrowedFromASourceWithNoMoreData() {
        val own = model(email, mapOf('a'.code to 0.1), 20.0)
        assertSame(own, AliasFill.fill(own, TouchModel.simple(ordinary, 0.3)), "a default source adds nothing: the same model")
        assertSame(own, AliasFill.fill(own, model(ordinary, mapOf('a'.code to 0.3), 15.0)), "own keys are past the minimum: untouched")
    }

    @Test fun aKeyInAnotherCellIsNotBorrowed() {
        val moved = KeyboardGeometry(1000.0, 100.0, ordinary.keys.map { if (it.code == 'a'.code) Key(it.code, it.cx + 20, it.cy, it.w, it.h) else it })
        val out = AliasFill.fill(TouchModel.simple(email, 0.3), model(moved, mapOf('a'.code to 0.3), 60.0))
        assertEquals(0.0, out.param('a'.code).n, 0.0, "the source's key sits elsewhere: its center means something else")
        assertEquals(60.0, out.param('s'.code).n, 0.0)
    }

    @Test fun inAnEmailFieldTheEmptyOwnModelIsFilledFromTheOrdinaryLayoutAndNoOtherClassChanges() {
        KeyPriors.enabled = true; KeyPriors.setMode(TapMode.FREE)
        val own = TouchModel.simple(email, 0.3)
        KeyPriors.setTouchForTest(ordinarySig, model(ordinary, mapOf('a'.code to 0.3), 60.0))
        HitEngine.enabled = true; HitEngine.install(table(ordinarySig, ordinary, mapOf('a'.code to 30f), 60))   // the learned centers of the ordinary layout; the e-mail layout has no table
        KeyPriors.setTouchForTest(emailSig, own)   // the e-mail layout has a model of its own, empty: aliasFor alone would never be asked
        for (cls in FieldClass.values()) {
            FieldLearn.set(false, false, cls)
            if (cls == FieldClass.EMAIL) continue
            assertSame(own, KeyPriors.filledTouch(emailSig, own), "$cls: no alias outside e-mail fields")
        }
        FieldLearn.set(false, false, FieldClass.EMAIL)
        val out = KeyPriors.filledTouch(emailSig, own)
        assertEquals(0.3, out.param('a'.code).ox, 1e-9, "the e-mail field shows the learned shape of a")
        assertSame(out, KeyPriors.filledTouch(emailSig, own), "kept while nothing changes")
        // and it is what the layout's no-context decision function is built from: a tap past the printed border of a and s, inside a's learned cell, is an a
        val z = assertNotNull(KeyPriors.zeroField(emailSig))
        assertEquals('a'.code, z.decide(100.0 + 58.0, 150.0, 'a'.code), "learned center 0.3 right of the printed one: the printed border moved")
        FieldLearn.set(false, false, FieldClass.NORMAL)
        KeyPriors.setTouchForTest(emailSig, own)
        val plain = assertNotNull(KeyPriors.zeroField(emailSig))
        assertEquals('s'.code, plain.decide(100.0 + 58.0, 150.0, 'a'.code), "outside an e-mail field the own (empty) model decides as before")
    }

    @Test fun theOrdinaryLayoutIsAskedForWhenNoneIsKnownYetAndTheOwnModelStandsUntilThen() {
        KeyPriors.enabled = true
        FieldLearn.set(false, false, FieldClass.EMAIL)
        val own = TouchModel.simple(email, 0.3)
        assertSame(own, KeyPriors.filledTouch(emailSig, own), "no source yet: unchanged")
    }
}
