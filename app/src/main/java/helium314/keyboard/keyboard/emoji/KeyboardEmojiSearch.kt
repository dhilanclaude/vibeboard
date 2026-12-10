// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.keyboard_parser.EMOJI_HINT_LABEL
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.keyboard.internal.keyboard_parser.getCode
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiDefaultVersion
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiKeyDimensions
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiNeutralVersion
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiPopupSpec
import helium314.keyboard.keyboard.internal.keyboard_parser.loadEmojiDefaultVersionsAndPopupSpecs
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.RichInputMethodManager
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.SingleDictionaryFacilitator
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.splitOnWhitespace
import helium314.keyboard.latin.dictionary.DictionaryFactory
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.prefs

/**
 * Emoji search inside the keyboard (docs/engine-decoder.md, "Emoji search inside the keyboard"). The search key of the emoji palette shows the letters with a
 * search bar and a row of found emoji in place of the suggestion strip ([KeyboardEmojiSearchPanel]); what is typed goes into the search, never into the app's
 * field, and the app stays as it is (no window of its own over it, as the search activity of before had). Tapping an emoji types it into the field and the
 * search stays open, so several can be typed from one search. Enter types the first one found (with autocorrect on) and goes back to the emoji palette, as the
 * back arrow does without an emoji. The search ends without anything typed when the keyboard is hidden or another field is started, or when the emoji or
 * clipboard key is pressed.
 *
 * Only the keyboard's own keys are taken: letters, digits and symbols, Space, Delete, Enter, and the keys that switch layouts. Keys that act on the field (cursor
 * keys, paste, the space and delete swipes) do nothing while it is open, gesture typing is off ([helium314.keyboard.keyboard.internal.GestureEnabler]), and
 * nothing typed into it is learned or collected. Memory only: the query is dropped when the search ends.
 */
object KeyboardEmojiSearch {
    private const val TAG = "emoji-search"
    /** the longest query kept */
    const val MAX_QUERY = 64
    /** at most this many emoji in the row (it scrolls) */
    const val MAX_RESULTS = 60

    @Volatile private var active = false
    /** a picked emoji is being typed into the field ([pick]): for that moment the keyboard acts as without the search */
    @Volatile private var committing = false
    private val query = StringBuilder()
    private var ime: LatinIME? = null
    private var dict: SingleDictionaryFacilitator? = null
    /** the emoji in the row: found for the query, best first; the recent ones while the query is empty */
    var results: List<String> = emptyList(); private set
    /** whether [results] are the recent emoji (the query is empty) */
    var showingRecents = false; private set
    /** the panel of the open search (set by [KeyboardSwitcher.syncEmojiSearch]); redrawn when the query or the results change */
    internal var panel: KeyboardEmojiSearchPanel? = null

    @JvmStatic fun isActive() = active && !committing

    /** whether the search is open, also while a picked emoji is being typed (its panel stays) */
    @JvmStatic fun isOpen() = active

    @JvmStatic fun query(): String = query.toString()

    /** the search key was pressed */
    @JvmStatic fun start(ime: LatinIME) {
        this.ime = ime
        active = true
        query.setLength(0)
        search()
        KeyboardSwitcher.getInstance().showEmojiSearch()
    }

    /**
     * A key of the keyboard while the search is open: true if it went into the search (a character, Delete, Enter). False for any other key: it is not sent to
     * the editor either, only to the layout switching ([LatinIME.onEvent]). [codePoint]: the character (or -1), [keyCode]: a function key (or 0).
     */
    @JvmStatic fun onKey(codePoint: Int, keyCode: Int): Boolean {
        if (!active) return false
        when {
            keyCode == KeyCode.DELETE -> {
                if (query.isEmpty()) return true
                query.setLength(query.length - Character.charCount(query.codePointBefore(query.length)))
                search()
            }
            codePoint == Constants.CODE_ENTER || keyCode == KeyCode.SHIFT_ENTER -> enter()
            codePoint > 0 -> add(String(Character.toChars(codePoint)))
            else -> return false
        }
        return true
    }

    /** text of a key with several characters (".com", an emoji of a popup): into the query */
    @JvmStatic fun onText(text: String) { if (active) add(text) }

    private fun add(s: String) {
        if (query.length + s.length > MAX_QUERY) return
        query.append(s)
        search()
    }

    /** the clear button of the search bar */
    @JvmStatic fun clear() {
        if (!active) return
        query.setLength(0)
        search()
    }

    /** Enter (Done): the first emoji found, with autocorrect on (as Done in the search field of before), and back to the palette */
    @JvmStatic fun enter() {
        val first = results.firstOrNull()
        if (first != null && !showingRecents && Settings.getValues().mAutoCorrectionEnabledPerUserSettings) pick(first)
        back()
    }

    /** an emoji of the row was tapped: typed into the field; the search stays open with its query and row */
    @JvmStatic fun pick(emoji: String) {
        val ime = ime ?: return
        if (!active) return
        Log.d(TAG, "picked $emoji")
        RecentEmojis.add(emoji)
        committing = true
        try { ime.onTextInput(emoji) } finally { committing = false }
        // the field's capitalization after the emoji is not the search's: the letters stay lower case
        KeyboardSwitcher.getInstance().updateShiftState(Constants.TextUtils.CAP_MODE_OFF, null)
    }

    /** the back arrow (or the Back button): the emoji palette, nothing typed */
    @JvmStatic fun back() {
        if (!active) return
        end()
        KeyboardSwitcher.getInstance().setEmojiKeyboard()
    }

    /** The search is closed without anything typed: the keyboard was hidden, another field started, or another layout (emoji, clipboard) was chosen. */
    @JvmStatic fun end() {
        if (!active) return
        active = false
        ime = null
        query.setLength(0)
        results = emptyList(); showingRecents = false
        KeyboardSwitcher.getInstance().syncEmojiSearch()
    }

    private fun search() {
        val q = query.toString()
        showingRecents = q.isBlank()
        results = if (showingRecents) RecentEmojis.get().take(MAX_RESULTS) else ime?.let { find(it, q) } ?: emptyList()
        panel?.refresh()
    }

    /** the emoji for [q], best first, in their default versions (skin tones as set) */
    private fun find(context: Context, q: String): List<String> {
        if (KeyboardSwitcher.getInstance().keyboard == null) return emptyList() // SingleDictionaryFacilitator.getSuggestions needs it
        val d = dictionary(context) ?: return emptyList()
        return try {
            d.getSuggestions(q.splitOnWhitespace()).filter { it.isEmoji }.map { getEmojiDefaultVersion(it.word) }.distinct().take(MAX_RESULTS)
        } catch (e: Exception) { Log.w(TAG, "search failed", e); emptyList() }
    }

    /** the emoji dictionary of the current language, kept while the language stays */
    fun dictionary(context: Context): SingleDictionaryFacilitator? {
        val locale = RichInputMethodManager.getInstance().currentSubtype.locale
        if (dict?.isForLocale(locale) != true) {
            dict?.closeDictionaries()
            dict = createEmojiDictFacilitatorForCurrentSettings(context)
        }
        return dict
    }

    @JvmStatic fun closeDictionaryFacilitator() {
        dict?.closeDictionaries()
        dict = null
    }

    @JvmStatic fun createEmojiDictFacilitatorForCurrentSettings(context: Context): SingleDictionaryFacilitator? {
        val dict = DictionaryFactory.createEmojiDictionaryCollection(context, RichInputMethodManager.getInstance().currentSubtype.locale, Settings.getValues().mSecondaryLocales)
        return if (dict == null) null else SingleDictionaryFacilitator(dict)
    }

    /** tests: closed, nothing kept */
    fun resetForTest() { active = false; committing = false; ime = null; query.setLength(0); results = emptyList(); showingRecents = false; panel = null }
}

/**
 * The search bar and the row of emoji of [KeyboardEmojiSearch], in place of the suggestion strip: the back arrow, the query with a caret (and the clear button
 * once something is typed), and below them the emoji found, one row that scrolls sideways, long press for the skin tones and the description as in the palette.
 */
class KeyboardEmojiSearchPanel(context: Context) : LinearLayout(context) {
    private val colors = Settings.getValues().mColors
    private val textColor = colors.get(ColorType.EMOJI_SEARCH_TEXT)
    internal val queryView = QueryView(context)
    private val clearButton = ImageButton(context)
    private val emojiView = EmojiPageKeyboardView(context, null)
    private val scroll = HorizontalScrollView(context)
    private val keyboardWidth = ResourceUtils.getKeyboardWidth(context, Settings.getValues())
    private val template = KeyboardLayoutSet.Builder(context, null, null).setSubtype(RichInputMethodSubtype.emojiSubtype)
        .setKeyboardGeometry(keyboardWidth, EmojiLayoutParams(context.resources).emojiKeyboardHeight).build().getKeyboard(KeyboardElement.EMOJI_RECENTS)
    private val keyParams: KeyboardParams
    private val keyWidth: Float
    private val keyHeight: Float
    private var shown: List<String>? = null
    private val blink = object : Runnable {
        override fun run() { queryView.caretOn = !queryView.caretOn; queryView.invalidate(); postDelayed(this, BLINK_MS) }
    }

    /**
     * The query, with the caret drawn at the end of the typed text, at the start of the field while it is empty (before the gray hint, as a text field shows it).
     * A caret as a view of its own after the text would stand after the hint: a TextView as wide as its content is as wide as its hint while it is empty.
     */
    internal class QueryView(c: Context) : TextView(c) {
        var caretOn = true
        private val caretPaint = android.graphics.Paint().apply { strokeWidth = 2 * c.resources.displayMetrics.density }

        /** where the caret is drawn (x in the view), null before the text is laid out */
        fun caretX(): Float? {
            val l = layout ?: return null
            val end = if (text.isEmpty()) 0f else l.getPrimaryHorizontal(text.length)
            return (compoundPaddingLeft + end - scrollX).coerceIn(compoundPaddingLeft.toFloat(), maxOf(compoundPaddingLeft.toFloat(), width - compoundPaddingRight - caretPaint.strokeWidth / 2))
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            if (!caretOn) return
            val x = caretX() ?: return
            caretPaint.color = currentTextColor
            val half = textSize * 0.6f
            canvas.drawLine(x, height / 2f - half, x, height / 2f + half, caretPaint)
        }
    }

    init {
        orientation = VERTICAL
        tag = TAG
        colors.setBackground(this, ColorType.MAIN_BACKGROUND)
        loadEmojiDefaultVersionsAndPopupSpecs(context)
        keyParams = KeyboardBuilder(context, KeyboardParams()).apply { load(template.mId) }.mParams
        getEmojiKeyDimensions(keyParams, context).let { (w, h) -> keyWidth = w; keyHeight = h }

        val bar = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val back = iconButton(R.drawable.ic_arrow_back, R.string.vb_emoji_search_back, ColorType.EMOJI_KEY_TEXT) { KeyboardEmojiSearch.back() }
        bar.addView(back, LayoutParams(dp(44), LayoutParams.MATCH_PARENT))

        val field = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val fieldColor = colors.get(ColorType.EMOJI_SEARCH_BACKGROUND) // outside the drawable, whose own "colors" would be read
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(fieldColor) }
            setPadding(dp(10), 0, dp(2), 0)
        }
        val icon = ImageView(context).apply { setImageResource(R.drawable.sym_keyboard_search_lxx); setColorFilter(textColor); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        field.addView(icon, LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(6) })
        queryView.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(textColor); setHintTextColor((textColor and 0x00FFFFFF) or 0x80000000.toInt())
            hint = context.getString(R.string.emoji_search_title); isSingleLine = true; ellipsize = TextUtils.TruncateAt.START
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        queryView.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        field.addView(queryView, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)) // the rest of the field; the clear button at the end
        clearButton.apply {
            setImageResource(R.drawable.ic_close); setColorFilter(textColor); background = null
            contentDescription = context.getString(R.string.vb_emoji_search_clear)
            setOnClickListener { KeyboardEmojiSearch.clear() }
        }
        field.addView(clearButton, LayoutParams(dp(36), LayoutParams.MATCH_PARENT))
        bar.addView(field, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { setMargins(0, dp(4), dp(8), dp(4)) })
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, context.resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height)))

        emojiView.background = null
        emojiView.setPadding(0, dp(2), 0, dp(2))
        emojiView.setEmojiViewCallback(object : EmojiViewCallback {
            override fun onPressKey(key: Key) {}
            override fun onReleaseKey(key: Key) { emojiOf(key)?.let { KeyboardEmojiSearch.pick(it) } }
            override fun getDescription(emoji: String): String? = if (Settings.getValues().mShowEmojiDescriptions)
                KeyboardEmojiSearch.dictionary(context)?.getWordProperty(getEmojiNeutralVersion(emoji))?.let { if (it.mHasShortcuts) it.mShortcutTargets[0]?.mWord else null }
                else null
            override fun onRemoveRecentsKey(key: Key?) {}
        })
        scroll.isHorizontalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.addView(emojiView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun iconButton(res: Int, desc: Int, color: ColorType, onClick: () -> Unit) = ImageButton(context).apply {
        setImageResource(res); colors.setColor(this, color); background = null
        contentDescription = context.getString(desc)
        setOnClickListener { onClick() }
    }

    private fun emojiOf(key: Key): String? = if (key.code == KeyCode.MULTIPLE_CODE_POINTS) key.getOutputText() else Character.toString(key.code)

    /** the query and the row again, from [KeyboardEmojiSearch] */
    fun refresh() {
        val q = KeyboardEmojiSearch.query()
        queryView.text = q
        queryView.caretOn = true; removeCallbacks(blink); if (isAttachedToWindow) postDelayed(blink, BLINK_MS) // the caret stays lit while typing, as in a text field
        clearButton.visibility = if (q.isEmpty()) INVISIBLE else VISIBLE
        val results = KeyboardEmojiSearch.results
        if (results == shown && emojiView.keyboard != null) return
        shown = results
        // one row: as wide as the keyboard, or as many keyboard widths as the emoji need (the row scrolls)
        var keyboard = DynamicGridKeyboard.ofRowCount(context.prefs(), template, 1, false, keyboardWidth)
        val perScreen = keyboard.occupiedColumnCount.coerceAtLeast(1)
        if (results.size > perScreen) {
            val width = keyboardWidth * ((results.size + perScreen - 1) / perScreen)
            keyboard = DynamicGridKeyboard.ofRowCount(context.prefs(), template, 1, false, width)
        }
        for (e in results) {
            val popupSpec = getEmojiPopupSpec(e)
            val p = Key.KeyParams(e, e.getCode(), if (popupSpec != null) EMOJI_HINT_LABEL else null, popupSpec, Key.LABEL_FLAGS_FONT_NORMAL, keyParams)
            p.mAbsoluteWidth = keyWidth
            p.mAbsoluteHeight = keyHeight
            keyboard.addKeyLast(p.createKey())
        }
        emojiView.setKeyboard(keyboard)
        emojiView.requestLayout()
        emojiView.invalidate()
        scroll.scrollTo(0, 0)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(blink); postDelayed(blink, BLINK_MS)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blink)
        if (KeyboardEmojiSearch.panel === this) KeyboardEmojiSearch.panel = null
        super.onDetachedFromWindow()
    }

    companion object {
        const val TAG = "vb_emoji_search_panel"
        private const val BLINK_MS = 500L
    }
}
