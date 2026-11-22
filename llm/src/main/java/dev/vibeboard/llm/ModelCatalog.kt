// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/** A model file the app knows: imported files are checked against these sizes and SHA-256 hashes. */
data class PinnedModel(
    val id: String,
    val title: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    /** direct link for the browser; the app itself has no network permission */
    val downloadUrl: String,
    val note: String = "",
)

object ModelCatalog {
    const val REPO = "LiquidAI/LFM2.5-350M-GGUF"
    /** Hugging Face commit the hashes below were taken from */
    const val COMMIT = "657e078c94084481950a2d555a941481f715536b"
    const val LICENSE_NAME = "LFM Open License v1.0 (Liquid AI, Inc.)"
    const val LICENSE_URL = "https://huggingface.co/$REPO/blob/$COMMIT/LICENSE"
    const val LICENSE_SUMMARY =
        "LFM Open License v1.0: free to use, copy, modify and redistribute (keeping the licence text and notices) " +
            "for personal, research and non-commercial use, and for commercial use by organisations with annual revenue " +
            "below US$10 million. Commercial use above that threshold is not licensed; the licence ends automatically " +
            "if its terms are broken. The model file is not part of this app: you download it yourself."

    private fun url(file: String) = "https://huggingface.co/$REPO/resolve/$COMMIT/$file"

    val Q4_K_M = PinnedModel(
        id = "lfm2.5-350m-q4_k_m",
        title = "LFM2.5 350M, Q4_K_M",
        fileName = "LFM2.5-350M-Q4_K_M.gguf",
        sizeBytes = 229_312_224L,
        sha256 = "7e6f72643caafc9a68256686638c4d7916f2cec76d1df478d4c3ddcd95a6aed4",
        downloadUrl = url("LFM2.5-350M-Q4_K_M.gguf"),
        note = "219 MB. The pinned default. Its scores shift a little with how the text is batched (about 0.03 nats for likely words); Q8_0 does not.",
    )
    val Q4_0 = PinnedModel(
        id = "lfm2.5-350m-q4_0",
        title = "LFM2.5 350M, Q4_0",
        fileName = "LFM2.5-350M-Q4_0.gguf",
        sizeBytes = 219_309_792L,
        sha256 = "85e32858daafad55b7bcd6b97a1343ee0661188e8036f9862d14d6b563142f50",
        downloadUrl = url("LFM2.5-350M-Q4_0.gguf"),
        note = "209 MB. Scores do not depend on batching, but it predicts noticeably worse than Q4_K_M and Q8_0.",
    )
    val Q8_0 = PinnedModel(
        id = "lfm2.5-350m-q8_0",
        title = "LFM2.5 350M, Q8_0",
        fileName = "LFM2.5-350M-Q8_0.gguf",
        sizeBytes = 379_217_632L,
        sha256 = "be036a757295e550098b85e13f6af2735d0fa73b41e1156a40c7d8e8e32a5766",
        downloadUrl = url("LFM2.5-350M-Q8_0.gguf"),
        note = "362 MB. Predicts as well as Q4_K_M and gives exactly repeatable scores; larger and slower.",
    )

    val all = listOf(Q4_K_M, Q4_0, Q8_0)

    /** The file the setup flow and the settings screen offer first. */
    val default get() = Q4_K_M

    fun bySha(sha256: String) = all.firstOrNull { it.sha256.equals(sha256, ignoreCase = true) }
}
