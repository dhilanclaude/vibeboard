// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import dev.vibeboard.engine.fixmsg.FixParams
import dev.vibeboard.llm.ModelProfiles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Which setting of "Fix message" runs with which model, found by the file's identity (SHA-256 and size), never by its name. */
class FixTuningTest {
    private val tt38m = ModelProfiles.TT38M
    private val distil = ModelProfiles.DISTILGPT2_Q8_0

    // the identities of the files the app knows (ModelProfiles' table)
    private fun profile(sha: String, size: Long) = ModelProfiles.forFile(sha, size)
    private val ttSha = "9f71c06817c84afd99543324c20dd7cc717583f5898417c644cd8c29261c63f1"
    private val distilSha = "021c0c5d62043f6a0e87397884d973e2d4ac1d2778600d47e4a25132921ecaab"
    private val smolSha = "813966e2b5e5aba261f6f198849a13b815db3c77bf4e389e72aa1e0f35a0d455"

    @Test fun tt38mAndDistilgpt2AreFoundByTheirFiles() {
        assertSame(tt38m, profile(ttSha, 40_862_656L))
        assertSame(distil, profile(distilSha, 91_293_952L))
        val a = FixTunings.of(profile(ttSha, 40_862_656L)); assertTrue(a.tuned)
        assertEquals(1.0, a.params.lambda); assertEquals(2.0, a.params.tau)
        val b = FixTunings.of(profile(distilSha, 91_293_952L)); assertTrue(b.tuned)
        assertEquals(1.5, b.params.lambda); assertEquals(4.0, b.params.tau)
    }

    @Test fun aNameIsNotAnIdentity() {
        // the same bytes under any name are the same model; another file under the name of tt38m is not (the file name never enters: only hash and size do)
        assertSame(ModelProfiles.GENERIC, profile("0".repeat(64), 40_862_656L))                      // the size of tt38m, another hash
        assertSame(ModelProfiles.GENERIC, profile(ttSha, 40_862_657L))                               // the hash of tt38m, another size
        assertTrue(!FixTunings.of(profile("0".repeat(64), 40_862_656L)).tuned)
    }

    @Test fun anyOtherModelGetsTheCautiousSettingAndANote() {
        for (p in listOf(profile(smolSha, 144_810_560L), ModelProfiles.GENERIC, ModelProfiles.forFile(null, 0L))) {
            val t = FixTunings.of(p)
            assertTrue(!t.tuned)
            assertEquals(8.0, t.params.tau); assertEquals(1.0, t.params.lambda); assertEquals(2.0, t.params.knownTau)
        }
    }

    @Test fun theCautiousSettingIsStricterThanBothTunedOnes() {
        val c = FixParams.cautious()
        for (t in listOf(FixParams.tt38m(), FixParams.distilgpt2())) {
            // the smallest model difference (nats) that passes a threshold of tau for a price: tau/lambda + price/lambda; the cautious one needs more than the tuned ones for every price
            for (price in listOf(2.6, 5.7, 6.8, 8.4, 10.2)) assertTrue((c.tau + price) / c.lambda > (t.tau + price) / t.lambda, "price $price")
        }
    }
}
