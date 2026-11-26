// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The catalog of known model files, and the resolver of the mixture weights without preferences. */
class ModelProfilesTest {
    private val q4Sha = "e3131339bf4e8065265593d4fd8f7bb7ff2d3abff1edb5618aa1197b89cad9f5"
    private val q8Sha = "813966e2b5e5aba261f6f198849a13b815db3c77bf4e389e72aa1e0f35a0d455"

    @AfterTest fun reset() { MixWeights.setCustom(null) }

    @Test fun theFourBitSmolLm2IsKnownByItsIdentity() {
        val p = ModelProfiles.SMOLLM2_135M_Q4_K_M
        assertEquals("smollm2-135m-q4_k_m", p.id); assertEquals("SmolLM2 135M, Q4_K_M", p.title); assertTrue(p.known)
        assertEquals(p, ModelProfiles.forFile(q4Sha, 101_016_128L))
        assertEquals(p, ModelProfiles.forFile(q4Sha.uppercase(), 101_016_128L))
        assertEquals(ModelProfiles.GENERIC, ModelProfiles.forFile(q4Sha, 101_016_129L), "same hash, other size: not the file")
        assertEquals(ModelProfiles.GENERIC, ModelProfiles.forFile(q4Sha.replace('e', 'f'), 101_016_128L))
        assertNull(ModelProfiles.knownFile(q4Sha, 5L))
        assertEquals("SmolLM2-135M-Q4_K_M.gguf", ModelProfiles.knownFile(q4Sha, 101_016_128L)!!.fileName)
        // for now the 8-bit file's weights, swipe weights and priming
        val q8 = ModelProfiles.SMOLLM2_135M_Q8_0
        assertEquals(q8.ngramWeight, p.ngramWeight, 0.0); assertEquals(q8.modelWeight, p.modelWeight, 0.0)
        assertEquals(q8.swipeNgramWeight, p.swipeNgramWeight, 0.0); assertEquals(q8.swipeModelWeight, p.swipeModelWeight, 0.0)
        assertEquals(q8.priming, p.priming)
        assertEquals(ModelProfiles.SMOLLM2_135M_Q4_K_M_NGRAM_WEIGHT, p.ngramWeight, 0.0); assertEquals(ModelProfiles.SMOLLM2_135M_Q4_K_M_MODEL_WEIGHT, p.modelWeight, 0.0)
        // the other entries are untouched
        assertEquals(ModelProfiles.SMOLLM2_135M_Q8_0, ModelProfiles.forFile(q8Sha, 144_810_560L))
        assertEquals(ModelProfiles.LFM_350M, ModelProfiles.forFile(ModelCatalog.Q4_K_M.sha256, ModelCatalog.Q4_K_M.sizeBytes))
        assertEquals(9, ModelProfiles.files.size)
        val dg = ModelProfiles.forFile("021c0c5d62043f6a0e87397884d973e2d4ac1d2778600d47e4a25132921ecaab", 91_293_952L)
        assertEquals(ModelProfiles.DISTILGPT2_Q8_0, dg); assertTrue(dg.known); assertEquals(0.25, dg.ngramWeight, 0.0); assertEquals(0.52, dg.modelWeight, 0.0)
        val py = ModelProfiles.forFile("ce6edb37d9f0ad999efac787f733fb28c28a1f35c1309756f9dcbb6dbbeeecfa", 76_721_760L)
        assertEquals(ModelProfiles.PYTHIA_70M_Q8_0, py); assertTrue(py.known); assertEquals(0.24, py.ngramWeight, 0.0); assertEquals(0.53, py.modelWeight, 0.0)
        for (p in listOf(dg, py)) { assertEquals(0.4, p.swipeNgramWeight, 0.0); assertEquals(1.0, p.swipeModelWeight, 0.0) }   // the generic swipe weights
        val e20 = ModelProfiles.forFile("54f86b88c9a3d18f835f4fdde43a923a2816d8a5cffd5edcfa1fa459e0c65c65", 20_651_424L)
        val e38 = ModelProfiles.forFile("9f71c06817c84afd99543324c20dd7cc717583f5898417c644cd8c29261c63f1", 40_862_656L)
        assertEquals(ModelProfiles.EXPERIMENTAL_20M, e20); assertEquals(ModelProfiles.EXPERIMENTAL_38M, e38)
        assertTrue(e20.known && e20.experimental && e38.known && e38.experimental); assertEquals(0.25, e20.ngramWeight, 0.0); assertEquals(0.53, e20.modelWeight, 0.0); assertEquals(0.27, e38.ngramWeight, 0.0); assertEquals(0.53, e38.modelWeight, 0.0)
        for (p in listOf(e20, e38)) { assertEquals(0.4, p.swipeNgramWeight, 0.0); assertEquals(1.0, p.swipeModelWeight, 0.0) }
        assertTrue(ModelProfiles.files.filter { it.profile.experimental }.size == 2 && ModelProfiles.files.none { it.profile.experimental && it.profile.id.contains("lfm") })
        assertEquals(ModelProfiles.files.size, ModelProfiles.files.map { it.sha256 }.toSet().size, "one entry per file")
        assertNotEquals(q4Sha, q8Sha)
    }

    @Test fun theResolverIsTheCataloguesWithTheSwitchOffAndTheUsersWithItOn() {
        val old = ModelProfiles.active
        try {
            for (p in ModelProfiles.files.map { it.profile } + ModelProfiles.GENERIC) {
                ModelProfiles.active = p
                MixWeights.setCustom(null)
                assertEquals(p.ngramWeight, MixWeights.ngram(), 0.0); assertEquals(p.modelWeight, MixWeights.model(), 0.0)
                MixWeights.setCustom(MixWeights.Custom(0.4, 1.1))
                assertEquals(0.4, MixWeights.ngram(), 0.0); assertEquals(1.1, MixWeights.model(), 0.0)
                assertEquals(0.4, MixWeights.custom()!!.ngram); assertEquals(1.1, MixWeights.custom()!!.model)
                // an explicit profile argument is replaced too: the custom weights are for whatever model is loaded
                assertEquals(0.4, MixWeights.ngram(ModelProfiles.LFM_350M), 0.0)
            }
        } finally { ModelProfiles.active = old }
    }

    @Test fun numbersAreParsedFormattedAndRangeChecked() {
        assertEquals(0.5, MixWeights.parse("0,5")); assertNull(MixWeights.parse("1e999")); assertNull(MixWeights.parse("-"))
        assertTrue(MixWeights.ngramInRange(1.0)); assertTrue(!MixWeights.ngramInRange(1.0001))
        assertTrue(MixWeights.modelInRange(1.5)); assertTrue(!MixWeights.modelInRange(1.5001)); assertTrue(!MixWeights.modelInRange(-0.0001))
        assertEquals("0.22", MixWeights.format(0.22)); assertEquals("0.58", MixWeights.format(0.58)); assertEquals("0.220,0.580", MixWeights.pair(0.22, 0.58))
    }
}
