// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.AbstractKeyData
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyData
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyLabel
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.PopupSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.SimplePopups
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

    /** the smallest share of the row the space bar keeps when optional keys (language, emoji) are on the bottom row as well */
    const val MIN_SPACE = 0.25f

    /** the width of the 123 / abc key and of the comma key (share of the row) for their settings: the same scale as the Enter key */
    @JvmStatic
    fun symbolsWidth(setting: Int): Float = enterWidth(setting)
    @JvmStatic
    fun commaWidth(setting: Int): Float = enterWidth(setting)

    /**
     * Sets the width of the 123 / abc key, the comma key or the Enter key [key] (made from [data]) of the Vibeboard layout's bottom row from
     * the settings; the space bar gives (or takes) the difference when the row is fitted. Other keys and other layouts are left alone.
     */
    @JvmStatic
    fun applyBottomKeyWidth(params: KeyboardParams, data: KeyData, key: Key.KeyParams) {
        if (params.mId.subtype.layouts[LayoutType.FUNCTIONAL] != FUNCTIONAL) return
        val values = Settings.getValues()
        when {
            isEnterSlot(data) -> key.mWidth = enterWidth(values?.mVbEnterWidth ?: Defaults.PREF_VB_ENTER_WIDTH)
            isSymbolsSlot(data) -> key.mWidth = symbolsWidth(values?.mVbSymbolsWidth ?: Defaults.PREF_VB_SYMBOLS_WIDTH)
            isCommaSlot(data) -> key.mWidth = commaWidth(values?.mVbCommaWidth ?: Defaults.PREF_VB_COMMA_WIDTH)
        }
    }

    // the three keys whose width is a setting, by the SLOT they stand in: a key that "Function keys" made (FnKeys.slotOf) keeps the width of its slot whatever label or action it got,
    // any other key is recognized by its own label as before
    private fun isEnterSlot(d: KeyData): Boolean = FnKeys.slotOf(d)?.let { it == "action" } ?: (d.label == KeyLabel.ACTION)
    private fun isSymbolsSlot(d: KeyData): Boolean = FnKeys.slotOf(d)?.let { it == "symbol_alpha" } ?: (d.code == KeyCode.SYMBOL_ALPHA || d.label == KeyLabel.SYMBOL_ALPHA)
    private fun isCommaSlot(d: KeyData): Boolean = FnKeys.slotOf(d)?.let { it == "comma" } ?: (d.label == KeyLabel.COMMA || d.groupId == KeyData.GROUP_COMMA)

    /**
     * Keeps the space bar usable: if the bottom row [keys] (all functional keys, the space bar has width -1) would leave the space bar less than
     * [MIN_SPACE] of the row, the keys the settings control (123 / abc, comma, Enter) shrink together, but not below [ENTER_NARROW]. The widths
     * of the settings alone leave the bar at least 0.40; only the optional language and emoji keys can bring it lower.
     */
    @JvmStatic
    fun keepSpaceUsable(params: KeyboardParams, keys: List<Pair<KeyData, Key.KeyParams>>) {
        if (params.mId.subtype.layouts[LayoutType.FUNCTIONAL] != FUNCTIONAL) return
        if (keys.none { it.second.mWidth == -1f }) return
        val others = keys.filter { it.second.mWidth != -1f }.sumOf { it.second.mWidth.toDouble() }.toFloat()
        val excess = MIN_SPACE - (1f - others)
        if (excess <= 0f) return
        val adjustable = keys.filter { (d, _) -> isEnterSlot(d) || isSymbolsSlot(d) || isCommaSlot(d) }.map { it.second }
        val sum = adjustable.sumOf { it.mWidth.toDouble() }.toFloat()
        if (sum <= 0f) return
        val factor = (sum - excess) / sum
        adjustable.forEach { it.mWidth = maxOf(ENTER_NARROW, it.mWidth * factor) }
    }

    /** what a long press on a number key offers (setting vb_number_keys) */
    const val NUMKEYS_NONE = "none"
    const val NUMKEYS_LATEX = "latex"
    const val NUMKEYS_SHIFT = "shift"
    const val NUMKEYS_SUPER = "super"

    /**
     * The LaTeX set, for the keys 1 2 3 4 5 6 7 8 9 0 in this order. The command and its group sit in the middle where a thumb reaches best:
     * { \ } on 4 5 6; then _ ^ on 7 8 (sub- and superscript, beside each other), $ & on 9 0 (math mode, table cells); the three least used are
     * on the left edge: ~ | on 2 3, and the tenth character, % (comment, and a percent sign), on 1.
     */
    val LATEX_SYMBOLS = listOf("%", "~", "|", "{", "\\", "}", "_", "^", "$", "&")

    /** the symbols a number key has on a shifted US keyboard, for the keys 1 2 3 4 5 6 7 8 9 0 */
    val SHIFT_SYMBOLS = listOf("!", "@", "#", "$", "%", "^", "&", "*", "(", ")")

    private fun appliesToNumberKeys(params: KeyboardParams) = params.mId.subtype.layouts[LayoutType.FUNCTIONAL] == FUNCTIONAL

    /** the mode in force for the number row of [params] ([NUMKEYS_SUPER] for layouts other than the Vibeboard one, which are not touched) */
    @JvmStatic
    fun numberKeyMode(params: KeyboardParams): String {
        if (!appliesToNumberKeys(params)) return NUMKEYS_SUPER
        return normalizeNumberKeyMode(Settings.getValues()?.mVbNumberKeys)
    }

    /** an unknown or missing stored value is the default */
    fun normalizeNumberKeyMode(value: String?): String =
        if (value == NUMKEYS_NONE || value == NUMKEYS_LATEX || value == NUMKEYS_SHIFT || value == NUMKEYS_SUPER) value else Defaults.PREF_VB_NUMBER_KEYS

    /** whether the number keys show their symbol as a small hint label */
    @JvmStatic
    fun numberKeysShowHints(params: KeyboardParams): Boolean = numberKeyMode(params).let { it == NUMKEYS_LATEX || it == NUMKEYS_SHIFT }

    /**
     * The number row [keys] (1 2 3 ... 0) with the long press of the mode in force: nothing (no popup, no hint), the LaTeX or the shift symbol
     * (one popup entry, which is also the hint label), or the keys as they are (superscripts and fractions). The same row is used on the letters
     * page and on the first symbols page, in portrait and landscape.
     */
    @JvmStatic
    fun numberKeys(params: KeyboardParams, keys: List<KeyData>): List<KeyData> {
        val symbols = when (numberKeyMode(params)) {
            NUMKEYS_NONE -> null
            NUMKEYS_LATEX -> LATEX_SYMBOLS
            NUMKEYS_SHIFT -> SHIFT_SYMBOLS
            else -> return keys
        }
        return keys.map { key ->
            val digit = key.label.singleOrNull()?.takeIf { it in '0'..'9' } ?: return@map key
            val symbol = symbols?.get((digit - '0' + 9) % 10)   // 1 is the first, 0 the tenth
            key.copy(newPopup = if (symbol == null) PopupSet<AbstractKeyData>() else SimplePopups(listOf(symbol)))
        }
    }

    /** a number key with a symbol popup (latex or shift mode) opened its popup, and the symbol chosen from it is on its way to InputLogic: it gets no automatic space after it */
    @JvmField var numberPopupOpen = false
    @JvmField var numberSymbolPending = false

    @JvmStatic fun isNumberSymbolKey(key: Key): Boolean {
        if (key.code !in '0'.code..'9'.code) return false
        val m = Settings.getValues()?.mVbNumberKeys
        return m == NUMKEYS_LATEX || m == NUMKEYS_SHIFT
    }

    /** called when a popup panel opens for [key] */
    @JvmStatic fun popupOpened(key: Key) { numberPopupOpen = isNumberSymbolKey(key); }

    /** whether the key code being processed came from the popup of a number key (read once per key event, by InputLogic) */
    @JvmStatic fun takeNumberSymbol(): Boolean { val v = numberSymbolPending; numberSymbolPending = false; return v }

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
