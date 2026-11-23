// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.LayoutType

/** Names of the bundled SwiftKey-like layouts, used as defaults by the English subtypes in method.xml. */
object VbLayout {
    const val MAIN = "swiftkey"
    const val SYMBOLS = "swiftkey_symbols"
    const val MORE_SYMBOLS = "swiftkey_more"
    const val FUNCTIONAL = "swiftkey_functional"

    /** Enter key width (share of the row) at the left end of the setting (the width in swiftkey_functional.json) and at the right end (the width before commit a31b59f9) */
    const val ENTER_NARROW = 0.10f
    const val ENTER_WIDE = 0.15f

    /** the width of the Enter key (share of the row) for the setting [setting] 0..100: linear from [ENTER_NARROW] to [ENTER_WIDE] */
    @JvmStatic
    fun enterWidth(setting: Int): Float = ENTER_NARROW + (ENTER_WIDE - ENTER_NARROW) * setting.coerceIn(0, 100) / 100f

    fun enterWidthDescription(setting: Int): String {
        val pct = Math.round(enterWidth(setting) * 1000) / 10f
        val name = when (setting) { 0 -> "narrow"; 50 -> "halfway"; 100 -> "wide"; else -> "" }
        return if (name.isEmpty()) "$pct%" else "$name, $pct%"
    }

    /**
     * Sets the width of the Enter key [key] of the Vibeboard layout's bottom row from the setting. The space bar has a variable width, so it
     * gives (or takes) the difference when the row is fitted; the period key keeps its width and moves left.
     */
    @JvmStatic
    fun applyEnterWidth(params: KeyboardParams, key: Key.KeyParams) {
        if (params.mId.subtype.layouts[LayoutType.FUNCTIONAL] != FUNCTIONAL) return
        key.mWidth = enterWidth(Settings.getValues()?.mVbEnterWidth ?: Defaults.PREF_VB_ENTER_WIDTH)
    }

    /** popup type for the Greek letters, see [GreekPopups]; only used when listed in a subtype's popup order */
    const val POPUP_KEYS_GREEK = "greek"

    /**
     * The more symbols page of the SwiftKey-like layout starts directly with currencies; its first row
     * is not preceded by the number row (the number row belongs to the first symbols page only).
     */
    @JvmStatic
    fun hidesNumberRow(params: KeyboardParams): Boolean =
        params.mId.element == KeyboardElement.SYMBOLS_SHIFTED
            && params.mId.subtype.layouts[LayoutType.MORE_SYMBOLS] == MORE_SYMBOLS
}

/** Greek letters offered in the long-press menu of Latin letters, after the layout symbol and the diacritics. */
object GreekPopups {
    private val letters = mapOf(
        'a' to listOf("α"), 'b' to listOf("β"), 'c' to listOf("χ"), 'd' to listOf("δ"), 'e' to listOf("ε", "ϵ"),
        'f' to listOf("φ", "ϕ"), 'g' to listOf("γ"), 'h' to listOf("η"), 'i' to listOf("ι"), 'k' to listOf("κ"),
        'l' to listOf("λ"), 'm' to listOf("μ"), 'n' to listOf("ν"), 'o' to listOf("ο"), 'p' to listOf("π"),
        'q' to listOf("θ", "ϑ"), 'r' to listOf("ρ"), 's' to listOf("σ", "ς"), 't' to listOf("τ"), 'u' to listOf("υ"),
        'w' to listOf("ω"), 'x' to listOf("ξ"), 'y' to listOf("ψ"), 'z' to listOf("ζ"),
    )

    /** Variants that have no capital of their own (ϵ ϕ ϑ ς): they stay unchanged when Shift is on. */
    @JvmStatic
    fun keepsCase(label: String?): Boolean = label == "ϵ" || label == "ϕ" || label == "ϑ" || label == "ς"

    /**
     * Greek popup keys for the key [label], lowercase: Key upper-cases popups itself on shifted keyboards (the number of
     * popups must not depend on shift, which is why the variants without a capital stay as they are, see [keepsCase]).
     * Null if disabled or none.
     */
    @JvmStatic
    fun forKey(params: KeyboardParams, label: String): List<String>? {
        if (!params.mId.element.isAlphabet || label.length != 1) return null
        if (!(Settings.getValues()?.mVbGreekPopups ?: Defaults.PREF_VB_GREEK_POPUPS)) return null
        val greek = letters[label[0].lowercaseChar()] ?: return null
        return greek // capitals: Key upper-cases popups itself, except for [keepsCase] variants
    }
}
