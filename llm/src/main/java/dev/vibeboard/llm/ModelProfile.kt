// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/**
 * What the decision rule needs to know about the model that is installed: the weights of the mixture (docs/engine-decoder.md section 25: touch
 * log-likelihood at weight 1 + [ngramWeight] x the n-gram's score + [modelWeight] x the model's whole-word log probability; [modelWeight] is the exponent
 * of the model's probability) and the text the model reads before the user's text ([priming]). The weights are fitted per model on public text; a model
 * that is not in the table gets [ModelProfiles.GENERIC].
 */
data class ModelProfile(
    val id: String,
    val title: String,
    /** false for the generic fallback */
    val known: Boolean,
    val ngramWeight: Double,
    val modelWeight: Double,
    val priming: String,
    val note: String = "",
    /** swipes (dev.vibeboard.engine.swipe.SwipeMix): shape log-likelihood at weight 1 + [swipeNgramWeight] x the decoder's language-model score +
     *  [swipeModelWeight] x the model's whole-word log probability, fitted on public swipes with sentence context (docs/engine-swipe.md) */
    val swipeNgramWeight: Double = 0.4,
    val swipeModelWeight: Double = 1.0,
    /** a model that is listed by file identity only so that its settings apply; the Language model screen labels it "experimental" (never bundled, never recommended) */
    val experimental: Boolean = false,
)

/** A file the table knows by its identity (SHA-256 and size of the whole file) and the name it is usually called. */
class KnownModelFile(val sha256: String, val sizeBytes: Long, val fileName: String, val profile: ModelProfile)

object ModelProfiles {
    /** the text every profile so far uses (also the native default: a profile with this text needs no call to the model layer) */
    const val DEFAULT_PRIMING = "Casual text messages:\n\n"

    /** For a model that is not in the table: the weights fitted for the small models (the model weight of the fits lies between 0.49 and 0.58, the n-gram weight at 0.17 to 0.24). */
    val GENERIC = ModelProfile("generic", "Model not in the table", false, 0.2, 0.5, DEFAULT_PRIMING,
        "Generic mixture weights; the model's own fit is not known.")

    /** the weights fitted for the first model (public text, the model in the loop); the values the rule used before there was a table */
    val LFM_350M = ModelProfile("lfm2.5-350m", "LFM2.5 350M", true, 0.2, 0.45, DEFAULT_PRIMING, swipeNgramWeight = 0.5, swipeModelWeight = 0.95)

    /** fitted on the development split of public text (conditional logit, n-gram weight 0.22, model weight 0.58; the first model's own fit on the same data: 0.22 / 0.49) */
    val SMOLLM2_135M_Q8_0 = ModelProfile("smollm2-135m-q8_0", "SmolLM2 135M, Q8_0", true, 0.22, 0.58, DEFAULT_PRIMING, swipeNgramWeight = 0.3, swipeModelWeight = 1.05)

    /**
     * The word-mixture weights of the 4-bit SmolLM2 file. For now the 8-bit file's (the same network, quantized further); the file's own fit replaces them here,
     * in these two constants and nowhere else.
     */
    const val SMOLLM2_135M_Q4_K_M_NGRAM_WEIGHT = 0.22
    const val SMOLLM2_135M_Q4_K_M_MODEL_WEIGHT = 0.58

    /** the same network as [SMOLLM2_135M_Q8_0], 4-bit K-quant (Apache-2.0); the swipe weights and the priming are the 8-bit file's */
    val SMOLLM2_135M_Q4_K_M = ModelProfile("smollm2-135m-q4_k_m", "SmolLM2 135M, Q4_K_M", true,
        SMOLLM2_135M_Q4_K_M_NGRAM_WEIGHT, SMOLLM2_135M_Q4_K_M_MODEL_WEIGHT, DEFAULT_PRIMING,
        swipeNgramWeight = SMOLLM2_135M_Q8_0.swipeNgramWeight, swipeModelWeight = SMOLLM2_135M_Q8_0.swipeModelWeight)

    /** distilgpt2, Q8_0 (88M parameters, Apache-2.0): corrections within noise of the first model on public text, about 35% less time per call on x86; fitted mixture weights 0.25 / 0.52, the generic swipe weights */
    val DISTILGPT2_Q8_0 = ModelProfile("distilgpt2-q8_0", "distilgpt2, Q8_0", true, 0.25, 0.52, DEFAULT_PRIMING)

    /** pythia-70m, Q8_0 (Apache-2.0): about 57% less time per call than the first model, corrections about 0.1 point worse; fitted weights 0.24 / 0.53, the generic swipe weights */
    val PYTHIA_70M_Q8_0 = ModelProfile("pythia-70m-q8_0", "Pythia 70M, Q8_0", true, 0.24, 0.53, DEFAULT_PRIMING)

    /** an experimental small model (18.9M parameters, 16,384-token vocabulary), trained for the keyboard; Q8_0; settings refitted on public text (0.25 / 0.53), the generic swipe weights */
    val EXPERIMENTAL_20M = ModelProfile("experimental-20m-q8_0", "Experimental 20M, Q8_0", true, 0.25, 0.53, DEFAULT_PRIMING, experimental = true)

    /** the same for the larger experimental model (37.9M parameters); refitted settings 0.27 / 0.53, the generic swipe weights */
    val EXPERIMENTAL_38M = ModelProfile("experimental-38m-q8_0", "Experimental 38M, Q8_0", true, 0.27, 0.53, DEFAULT_PRIMING, experimental = true)

    val files: List<KnownModelFile> = listOf(
        KnownModelFile("7e6f72643caafc9a68256686638c4d7916f2cec76d1df478d4c3ddcd95a6aed4", 229_312_224L, "LFM2.5-350M-Q4_K_M.gguf", LFM_350M),
        KnownModelFile("85e32858daafad55b7bcd6b97a1343ee0661188e8036f9862d14d6b563142f50", 219_309_792L, "LFM2.5-350M-Q4_0.gguf", LFM_350M),
        KnownModelFile("be036a757295e550098b85e13f6af2735d0fa73b41e1156a40c7d8e8e32a5766", 379_217_632L, "LFM2.5-350M-Q8_0.gguf", LFM_350M),
        KnownModelFile("813966e2b5e5aba261f6f198849a13b815db3c77bf4e389e72aa1e0f35a0d455", 144_810_560L, "SmolLM2-135M-Q8_0.gguf", SMOLLM2_135M_Q8_0),
        KnownModelFile("e3131339bf4e8065265593d4fd8f7bb7ff2d3abff1edb5618aa1197b89cad9f5", 101_016_128L, "SmolLM2-135M-Q4_K_M.gguf", SMOLLM2_135M_Q4_K_M),
        KnownModelFile("021c0c5d62043f6a0e87397884d973e2d4ac1d2778600d47e4a25132921ecaab", 91_293_952L, "distilgpt2-Q8_0.gguf", DISTILGPT2_Q8_0),
        KnownModelFile("ce6edb37d9f0ad999efac787f733fb28c28a1f35c1309756f9dcbb6dbbeeecfa", 76_721_760L, "pythia-70m-Q8_0.gguf", PYTHIA_70M_Q8_0),
        KnownModelFile("54f86b88c9a3d18f835f4fdde43a923a2816d8a5cffd5edcfa1fa459e0c65c65", 20_651_424L, "tt20m-500M-Q8_0-EXPERIMENTAL.gguf", EXPERIMENTAL_20M),
        KnownModelFile("9f71c06817c84afd99543324c20dd7cc717583f5898417c644cd8c29261c63f1", 40_862_656L, "tt38m-500M-Q8_0-EXPERIMENTAL.gguf", EXPERIMENTAL_38M),
    )

    /** The table's entry for the file with this identity, null for a file it does not know. */
    fun knownFile(sha256: String, sizeBytes: Long): KnownModelFile? =
        files.firstOrNull { it.sha256.equals(sha256, true) && it.sizeBytes == sizeBytes }

    /** The profile of the file with this identity: its entry, else [GENERIC]. */
    fun forFile(sha256: String?, sizeBytes: Long): ModelProfile = sha256?.let { knownFile(it, sizeBytes)?.profile } ?: GENERIC

    /**
     * The profile the decision rule reads now: that of the installed model (set by [LlmRuntime] when the model is installed, replaced, deleted or
     * found changed). Before any model is known it is the first model's, the rule's values from before there was a table.
     */
    @Volatile @JvmStatic var active: ModelProfile = LFM_350M
    /** which file the profile above is for (the first 8 hex digits of its SHA-256 as a number, 0 for none; set with [active]): two files that share a profile (the generic one) are still two models */
    @Volatile @JvmStatic var activeIdentity: Long = 0L
}
