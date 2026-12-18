// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.SharedPreferences
import android.text.InputType
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.utils.InputTypeUtils

/**
 * The Vibeboard typing preferences, read once per input field together with the other settings values
 * (see SettingsValues.mVbTyping). Defaults are the Vibeboard defaults; turning a switch off restores stock behavior.
 * [overridden]: the app asked for no suggestions and the keyboard shows them anyway (SettingsValues.mSuggestionsOverridden). With
 * vb_correct_in_overridden_fields off nothing here rewrites the user's text in such a field (no automatic I, shortcuts, learned capitals, decoder
 * decision, cascade, digit fixes or automatic spacing); on, the field is typed in like any text field.
 * [forcedAutocorrect]: the "Force autocorrect" toolbar key is on (ForceAutocorrect): the decoder decides and the cascade asks the model in such a field too, whatever
 * vb_correct_in_overridden_fields says; the rest stays as above.
 */
class VbTypingSettings(prefs: SharedPreferences, private val inputAttributes: InputAttributes, private val overridden: Boolean = false, private val forcedAutocorrect: Boolean = false) {
    /** vb_correct_in_overridden_fields: an overridden field is typed in like a normal text field (off: nothing rewrites the text there) */
    private val correctsInOverridden = !overridden || prefs.getBoolean(PREF_CORRECT_IN_OVERRIDDEN, DEFAULT_CORRECT_IN_OVERRIDDEN)
    /** the field is typed in like a normal text field: the app allows suggestions, or it does not and the keyboard corrects there anyway */
    private val normalLike = inputAttributes.mShouldShowSuggestions || (overridden && correctsInOverridden)
    /** a URL field (address bar) in which text with a space is treated as a search, see [searching] */
    val searchModeAvailable = isSearchField(prefs, inputAttributes)

    /** set by InputLogic from the cached text before the cursor: the field contains a space (only if [searchModeAvailable]) */
    @Volatile var searching = false

    /** this URL field currently behaves like an ordinary text field */
    val searchActive get() = searchModeAvailable && searching

    /** whether the automatic spaces (after a pick, after punctuation) may be inserted: ordinary fields, and URL fields while they are a search */
    fun treatsAsOrdinaryText(inputType: Int) = !InputTypeUtils.isUriOrEmailType(inputType) || searchActive

    /** standalone lowercase i, i'm, i'll, i've, i'd are committed as I, I'm, I'll, I've, I'd */
    val autoI = prefs.getBoolean(PREF_AUTO_I, DEFAULT_AUTO_I)

    /** suggestions and autocorrections never contain a capital letter the user did not ask for */
    val keepLowercase = prefs.getBoolean(PREF_KEEP_LOWERCASE, DEFAULT_KEEP_LOWERCASE)

    /** a word the user keeps typing with capitals (GPU, NASA, a name) comes out in that form when typed in lower case (see LearnedCapitals) */
    val learnedCapitals = prefs.getBoolean(PREF_LEARNED_CAPITALS, DEFAULT_LEARNED_CAPITALS)

    /** a typed string the user keeps correcting by hand the same way is corrected for them (see LearnedCorrections) */
    val learnedCorrections = prefs.getBoolean(PREF_LEARNED_CORRECTIONS, DEFAULT_LEARNED_CORRECTIONS)

    /** the word that Space will insert is the middle suggestion */
    val bestInMiddle = prefs.getBoolean(PREF_BEST_IN_MIDDLE, DEFAULT_BEST_IN_MIDDLE)

    /** completions: while a word is typed the strip offers the word the user is heading for (VbComplete) */
    val completions = prefs.getBoolean(PREF_COMPLETIONS, DEFAULT_COMPLETIONS)

    /** middle completion: a likely completion of the word being typed takes the middle slot and Space accepts it (VbComplete.middle, MiddleCompletion) */
    val completeSpace = prefs.getBoolean(PREF_COMPLETE_SPACE, DEFAULT_COMPLETE_SPACE)

    /** tapping a suggestion inserts a real space (backspace deletes it) instead of the phantom space */
    val spaceAfterPick = prefs.getBoolean(PREF_SPACE_AFTER_PICK, DEFAULT_SPACE_AFTER_PICK)

    /** the first space typed right after the automatic space of a tapped suggestion is swallowed (no second space, never a ". " from double-space-period) */
    val absorbSpaceAfterPick = prefs.getBoolean(PREF_ABSORB_SPACE_AFTER_PICK, DEFAULT_ABSORB_SPACE_AFTER_PICK)

    /** under auto-capitalization: the first word typed into an empty field is capitalized (on: as before); off: it is not */
    val autocapMessageStart = prefs.getBoolean(PREF_AUTOCAP_MESSAGE_START, DEFAULT_AUTOCAP_MESSAGE_START)

    /** under auto-capitalization: the first word of a new line inside a text is capitalized (on: as before); off: it is not */
    val autocapAfterLineBreak = prefs.getBoolean(PREF_AUTOCAP_LINE_BREAK, DEFAULT_AUTOCAP_LINE_BREAK)

    /** Enter, as a line break, corrects the word being typed like any other separator (on: as before); off: the word is committed exactly as typed (see InputLogic.handleSeparatorEvent) */
    val correctOnEnter = prefs.getBoolean(PREF_CORRECT_ON_ENTER, DEFAULT_CORRECT_ON_ENTER)

    /** the automatic space after . , ; : ! ? is a real space inserted at once, not a phantom space that appears with the next letter */
    val autospaceImmediate = correctsInOverridden && prefs.getBoolean(PREF_AUTOSPACE_IMMEDIATE, DEFAULT_AUTOSPACE_IMMEDIATE)

    /** . , ! ? typed after a word and one space take that space away, whoever typed it */
    val punctEatsTypedSpace = correctsInOverridden && prefs.getBoolean(PREF_PUNCT_EATS_TYPED_SPACE, DEFAULT_PUNCT_EATS_TYPED_SPACE)

    /** digits are word characters: a digit starts or continues the composing word like a letter does */
    val digitsInWords = prefs.getBoolean(PREF_DIGITS_IN_WORDS, DEFAULT_DIGITS_IN_WORDS)

    /** asked by SpacingAndPunctuation.isWordCodePoint: only where words are composed (not URL without a space, email, password, number fields) */
    fun digitsAreWords() = digitsInWords && ((inputAttributes.mIsGeneralTextInput && normalLike) || searchActive)

    /** a digit typed instead of the letter below it on the number row is corrected (see DigitSlips) */
    val fixDigitSlips = correctsInOverridden && prefs.getBoolean(PREF_FIX_DIGIT_SLIPS, DEFAULT_FIX_DIGIT_SLIPS)

    /** not in URL, email and password fields */
    fun digitSlipsAllowed(inputType: Int) = fixDigitSlips && treatsAsOrdinaryText(inputType) && !inputAttributes.mIsPasswordField

    /** no automatic space after a period that follows a single letter word ("e.g.", "J.R.R.") */
    val autospaceSkipSingleLetter = prefs.getBoolean(PREF_AUTOSPACE_SKIP_SINGLE_LETTER, DEFAULT_AUTOSPACE_SKIP_SINGLE_LETTER)

    /** the automatic space before com, org, net, edu, gov and io is removed again when the word is committed */
    val autospaceKeepDomains = correctsInOverridden && prefs.getBoolean(PREF_AUTOSPACE_KEEP_DOMAINS, DEFAULT_AUTOSPACE_KEEP_DOMAINS)

    /** the word that is about to be autocorrected is marked by the autocorrection indicator (a span editors draw as an underline) */
    val autocorrectIndicator = prefs.getBoolean(PREF_AUTOCORRECT_INDICATOR, DEFAULT_AUTOCORRECT_INDICATOR)

    /** composing text carries an invisible style, so editors do not underline the word being typed */
    val hideComposingUnderline = prefs.getBoolean(PREF_HIDE_COMPOSING_UNDERLINE, DEFAULT_HIDE_COMPOSING_UNDERLINE)

    /** no composing underline in fields where it is meaningless (URL, e-mail, no suggestions, numbers...), see ComposingUnderline */
    val underlineOnlyInText = prefs.getBoolean(PREF_UNDERLINE_ONLY_IN_TEXT, DEFAULT_UNDERLINE_ONLY_IN_TEXT)

    /** a tap that puts the cursor inside a word moves it to the word's end, unless it was at that end already (TapWordEnd) */
    val tapWordEnd = prefs.getBoolean(PREF_TAP_WORD_END, DEFAULT_TAP_WORD_END)

    /** Backspace deletes one character the moment the finger touches it, not when it lifts (a held key then goes on by words) */
    val backspaceOnPress = prefs.getBoolean(PREF_BACKSPACE_ON_PRESS, DEFAULT_BACKSPACE_ON_PRESS)

    /** holding Backspace deletes whole words, as soon as the key repeat starts */
    val holdBackspaceWords = prefs.getBoolean(PREF_HOLD_BACKSPACE_WORDS, DEFAULT_HOLD_BACKSPACE_WORDS)

    /** going back to a word shows the suggestions it had when it was typed (see WordMemory) */
    val wordMemory = prefs.getBoolean(PREF_WORD_MEMORY, DEFAULT_WORD_MEMORY)

    /** experimental: the word decoder (see dev.vibeboard.shadow.LiveDecoder) makes the autocorrection decision instead of the keyboard's own */
    val decoderCorrects = (correctsInOverridden || forcedAutocorrect) && prefs.getBoolean(PREF_DECODER_CORRECTS, DEFAULT_DECODER_CORRECTS)

    /** missing-space repair (dev.vibeboard.shadow.SpaceRepair): with the keyboard's own corrector acting, a token the decoder reads as two words is committed as them */
    val repairMissingSpaces = prefs.getBoolean(PREF_REPAIR_MISSING_SPACES, DEFAULT_REPAIR_MISSING_SPACES)

    /**
     * the cascade: with the decoder switch on and a model loaded, the on-device model rescores the decoder's best candidates where the decoder is unsure (see dev.vibeboard.shadow.CascadeLive);
     * it has no effect with the decoder switch off. Hidden preferences (no screen, set through adb or the debug tools): vb_cascade_threshold (nats, default 2.5) and vb_cascade_wait_ms
     * (the most that committing a word may wait for the model, default 40).
     */
    val decoderCascade = (correctsInOverridden || forcedAutocorrect) && prefs.getBoolean(PREF_DECODER_CASCADE, DEFAULT_DECODER_CASCADE)
    /** ask the on-device model about every word of 3 or more letters (no effect without an imported model): with the decoder switch and the cascade on its in-time answer decides by the mixture; with the decoder switch off the same request is made and timed in shadow, nothing visible changes */
    val modelEveryWord = prefs.getBoolean(PREF_MODEL_EVERY_WORD, DEFAULT_MODEL_EVERY_WORD)
    /** the decision weights learned on the phone act (word decision and key targets; dev.vibeboard.collect.VbLearner); off: they are learned in shadow only */
    val learnedWeights = prefs.getBoolean(dev.vibeboard.collect.VbLearner.PREF, dev.vibeboard.auto.AutoSettings.valueFor(prefs, dev.vibeboard.collect.VbLearner.PREF)?.let { it == 1 } ?: dev.vibeboard.collect.VbLearner.DEFAULT)   // an automatic value acts only where nothing is stored
    /** the user's own word-mixture weights (Language model screen, advanced; off by default and then null): they replace the catalog's and win over the learned ones (dev.vibeboard.llm.MixWeights) */
    val customMix: dev.vibeboard.llm.MixWeights.Custom? = dev.vibeboard.llm.MixWeights.read(prefs)
    val cascadeThreshold: Double = prefs.getString(PREF_CASCADE_THRESHOLD, null)?.toDoubleOrNull()?.coerceIn(0.0, 20.0) ?: DEFAULT_CASCADE_THRESHOLD
    /** how long the commit at Space waits for the model's answer (ms; the slider vb_llm_wait_ms on the Language model screen; the hidden vb_cascade_wait_ms is no longer read) */
    val cascadeWaitMs: Long = llmWaitMs(prefs).toLong()

    /** a word restored by tapping the typed string after an autocorrection is learned at once (see InputLogic.vbRestoreLearning): one restore protects it */
    val learnOnRestore = prefs.getBoolean(PREF_LEARN_ON_RESTORE, DEFAULT_LEARN_ON_RESTORE)

    /** an e-mail address typed in full is kept as one entry and offered whole; its pieces are no words ([EmailTokens]) */
    val learnEmails = prefs.getBoolean(PREF_LEARN_EMAILS, DEFAULT_LEARN_EMAILS)

    /** Shift pressed at the end of a word (or with the cursor inside it) sets the case of the suggestions for it ([VbTyping.wordInCase], Suggest); off: it is only for the next letter */
    val shiftSuggestions = prefs.getBoolean(PREF_SHIFT_SUGGESTIONS, DEFAULT_SHIFT_SUGGESTIONS)

    /** swipe typing with the Vibeboard decoder (see dev.vibeboard.swipe.SwipeTyping) */
    val swipeTyping = prefs.getBoolean(PREF_SWIPE_TYPING, DEFAULT_SWIPE_TYPING)

    /** swipe typing adapts to the user: parameters fitted from the statistics of kept swipes (see dev.vibeboard.swipe.SwipeFitStore) */
    val swipePersonal = prefs.getBoolean(PREF_SWIPE_PERSONAL, DEFAULT_SWIPE_PERSONAL)

    /** vb_swipe_start_ms: swipe start allowance in ms, 0 = off (see [swipeStartMs] and dev.vibeboard.swipe.GestureGuard) */
    val swipeStartMs = swipeStartMs(prefs)

    /** vb_swipe_start_distance: how far a finger must travel from where it went down before the press counts as a swipe, percent of a key width (see [swipeStartDistancePercent]) */
    val swipeStartDistancePercent = swipeStartDistancePercent(prefs)

    /** vb_swipe_preview_text: the swiped word shown in a bubble over the keyboard (HeliBoard's gesture floating preview), off by default */
    val swipePreviewText = swipePreviewText(prefs)

    /** how soon the horizontal space bar swipe starts (see SpaceSwipeMode and VbSpaceSwipe); Off is HeliBoard timing. The horizontal action None switches it all off */
    val spaceSwipeMode = SpaceSwipeMode.migrate(
        if (prefs.contains(PREF_SPACE_SWIPE_SENSITIVITY)) prefs.getString(PREF_SPACE_SWIPE_SENSITIVITY, null) else null,
        if (prefs.contains(PREF_SPACE_SWIPE_IMMEDIATE)) prefs.getBoolean(PREF_SPACE_SWIPE_IMMEDIATE, true) else null)

    /** vb_space_swipe_vertical: the cursor swipe also moves up and down by lines, in the same gesture */
    val spaceSwipeVertical = prefs.getBoolean(PREF_SPACE_SWIPE_VERTICAL, DEFAULT_SPACE_SWIPE_VERTICAL)

    /** vb_space_swipe_line_step in tenths of a dp: the distance per line of the up and down drag (see [PREF_SPACE_SWIPE_LINE_STEP]) */
    val spaceSwipeLineStep = spaceSwipeLineStep(prefs)

    /** vb_space_swipe_step in tenths of a dp (see [PREF_SPACE_SWIPE_STEP]) */
    val spaceSwipeStep = spaceSwipeStep(prefs)

    /** vb_space_swipe_vibration: percent of the usual strength of the cursor swipe's tick (0 = none) */
    val spaceSwipeVibration = spaceSwipeVibration(prefs)

    /** vb_space_bar_background: the space bar's key background is drawn */
    val spaceBarBackground = prefs.getBoolean(PREF_SPACE_BAR_BACKGROUND, DEFAULT_SPACE_BAR_BACKGROUND)

    /** vb_light_up_pressed: pressed keys are lit */
    val lightUpPressed = prefs.getBoolean(PREF_LIGHT_UP_PRESSED, DEFAULT_LIGHT_UP_PRESSED)

    /** vb_fill_strip_gap: the keyboard frame behind the suggestion strip and the keyboard is painted in the keyboard color, so no dark line shows between them */
    val fillStripGap = prefs.getBoolean(PREF_FILL_STRIP_GAP, DEFAULT_FILL_STRIP_GAP)

    /** vb_light_up_space: the space bar is lit too while its background is hidden (with its background shown it is lit as every key) */
    val lightUpSpace = prefs.getBoolean(PREF_LIGHT_UP_SPACE, DEFAULT_LIGHT_UP_SPACE)

    /** vb_light_up_shape: the lit key is its decision region (true) or the printed rectangle (false) */
    val lightUpRegion = (try { prefs.getString(PREF_LIGHT_UP_SHAPE, DEFAULT_LIGHT_UP_SHAPE) } catch (_: ClassCastException) { DEFAULT_LIGHT_UP_SHAPE }) != LIGHT_UP_PRINTED

    /** vb_space_long_press: what holding the space bar does: "nothing" (the swipe takes over) or "picker" (the input method picker, as in HeliBoard) */
    val spaceLongPressPicker = prefs.getString(PREF_SPACE_LONG_PRESS, DEFAULT_SPACE_LONG_PRESS) == SPACE_LONG_PRESS_PICKER

    /** vb_space_forgiving: a touch that starts on the space bar and slips off it (below the keyboard, or into the strip under it) still types a space (docs/engine-decoder.md, "Forgiving space bar") */
    val spaceForgiving = prefs.getBoolean(PREF_SPACE_FORGIVING, DEFAULT_SPACE_FORGIVING)
    /** the person set it (a stored value): it wins over what the keyboard chose ("Let the keyboard choose", dev.vibeboard.auto.AutoSpace); see SpaceForgive.effective */
    val spaceForgivingStored = prefs.contains(PREF_SPACE_FORGIVING)

    /** a shortcut from the personal dictionary is expanded when committing the word */
    val expandShortcuts = prefs.getBoolean(PREF_EXPAND_SHORTCUTS, DEFAULT_EXPAND_SHORTCUTS)

    /**
     * Whether automatic I and text replacements may act in this field: ordinary text only, no passwords, URLs,
     * email addresses or fields that ask for no suggestions.
     */
    private val fieldAllowsForcedCorrections get() = (inputAttributes.mIsGeneralTextInput || searchActive) && normalLike

    val autoIActive get() = autoI && fieldAllowsForcedCorrections
    val expandShortcutsActive get() = expandShortcuts && fieldAllowsForcedCorrections

    /** the learned capital forms apply in this field (ordinary text, like automatic I) */
    val learnedCapitalsActive get() = learnedCapitals && fieldAllowsForcedCorrections

    /** the learned corrections apply in this field (ordinary text, like automatic I) */
    val learnedCorrectionsActive get() = learnedCorrections && fieldAllowsForcedCorrections

    /** the learned form of [typedWord] if it is typed in lower case and the learned form differs; null otherwise */
    fun learnedFormFor(typedWord: String): String? =
        if (!learnedCapitalsActive || typedWord.any { it.isUpperCase() }) null else (LearnedCapitals.formFor(typedWord) ?: LearnedCapitals.compoundFormFor(typedWord))?.takeIf { it != typedWord }

    /** whether [typedWord] is committed as a correction even where the normal autocorrection is off in this field */
    fun mayForceCorrectionFor(typedWord: String) =
        (autoIActive && VbTyping.automaticIForm(typedWord) != null) || (expandShortcutsActive && TextReplacements.expansionFor(typedWord) != null)
            || learnedFormFor(typedWord) != null

    companion object {
        const val PREF_CORRECT_IN_OVERRIDDEN = "vb_correct_in_overridden_fields"
        const val DEFAULT_CORRECT_IN_OVERRIDDEN = true
        const val PREF_URL_FIELD_SEARCH_MODE = "vb_url_field_search_mode"
        const val DEFAULT_URL_FIELD_SEARCH_MODE = true

        /** URL fields only: not email addresses, not passwords */
        @JvmStatic fun isSearchField(prefs: SharedPreferences, inputAttributes: InputAttributes) =
            prefs.getBoolean(PREF_URL_FIELD_SEARCH_MODE, DEFAULT_URL_FIELD_SEARCH_MODE)
                && (inputAttributes.mInputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) == (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        const val PREF_AUTO_I = "vb_auto_i"
        const val PREF_KEEP_LOWERCASE = "vb_keep_lowercase"
        const val PREF_BEST_IN_MIDDLE = "vb_best_in_middle"
        const val PREF_PERSONAL_PREDICTIONS = "vb_personal_predictions"
        const val PREF_COMPLETIONS = "vb_completions"
        /** "Complete words with Space": a new key, off by default (nothing changes for anyone until it is switched on) */
        const val PREF_COMPLETE_SPACE = "vb_complete_space"
        /** the previous message(s) of a chat field as the model's context at the start of the next one, in memory only (dev.vibeboard.predict.MessageMemory) */
        const val PREF_PREV_MESSAGE_CONTEXT = "vb_prev_message_context"
        const val DEFAULT_PREV_MESSAGE_CONTEXT = true
        const val PREF_LEARNED_CAPITALS = "vb_learned_capitals"
        const val PREF_LEARNED_CORRECTIONS = "vb_learned_corrections"
        const val DEFAULT_LEARNED_CORRECTIONS = true
        /** the list of learned corrections on the Text correction screen (no stored value) */
        const val KEY_LEARNED_CORRECTIONS_LIST = "vb_learned_corrections_list"
        const val PREF_EXPAND_SHORTCUTS = "vb_expand_shortcuts"
        const val PREF_HOLD_BACKSPACE_WORDS = "vb_hold_backspace_words"
        const val PREF_BACKSPACE_ON_PRESS = "vb_backspace_on_press"
        const val PREF_TAP_WORD_END = "vb_tap_word_end"
        const val PREF_HIDE_COMPOSING_UNDERLINE = "vb_hide_composing_underline"
        const val PREF_UNDERLINE_ONLY_IN_TEXT = "vb_underline_only_in_text"
        const val PREF_DEBUG_EDITOR_TRACE = "vb_debug_editor_trace"
        /** the editor trace also records private fields (incognito, no learning, no suggestions), without fingerprints, marked priv=1; off by default, asks for confirmation */
        const val PREF_DEBUG_TRACE_PRIVATE = "vb_debug_trace_private"
        const val PREF_AUTOCORRECT_INDICATOR = "vb_autocorrect_indicator"
        const val PREF_WORD_MEMORY = "vb_word_memory"
        const val PREF_SPACE_AFTER_PICK = "vb_space_after_pick"
        const val PREF_ABSORB_SPACE_AFTER_PICK = "vb_absorb_space_after_pick"
        const val PREF_AUTOCAP_MESSAGE_START = "vb_autocap_message_start"
        const val PREF_AUTOCAP_LINE_BREAK = "vb_autocap_line_break"
        const val PREF_CORRECT_ON_ENTER = "vb_correct_on_enter"
        const val PREF_PUNCT_EATS_TYPED_SPACE = "vb_punct_eats_typed_space"
        const val PREF_DIGITS_IN_WORDS = "vb_digits_in_words"
        const val PREF_FIX_DIGIT_SLIPS = "vb_fix_digit_slips"
        const val PREF_AUTOSPACE_IMMEDIATE = "vb_autospace_immediate"
        const val PREF_AUTOSPACE_SKIP_SINGLE_LETTER = "vb_autospace_skip_single_letter"
        const val PREF_AUTOSPACE_KEEP_DOMAINS = "vb_autospace_keep_domains"
        const val PREF_DECODER_CORRECTS = "vb_decoder_corrects"
        const val PREF_REPAIR_MISSING_SPACES = dev.vibeboard.shadow.SpaceRepair.PREF
        const val DEFAULT_REPAIR_MISSING_SPACES = dev.vibeboard.shadow.SpaceRepair.DEFAULT
        const val PREF_REPAIR_STRAY_SPACES = dev.vibeboard.shadow.StrayJoin.PREF
        const val DEFAULT_REPAIR_STRAY_SPACES = dev.vibeboard.shadow.StrayJoin.DEFAULT
        const val PREF_STRIP_PASTE = dev.vibeboard.strip.PasteStrip.PREF
        const val DEFAULT_STRIP_PASTE = dev.vibeboard.strip.PasteStrip.DEFAULT
        const val PREF_STRIP_PASTE_KEEP = dev.vibeboard.strip.PasteStrip.PREF_KEEP
        const val DEFAULT_STRIP_PASTE_KEEP = dev.vibeboard.strip.PasteStrip.DEFAULT_KEEP
        const val PREF_STRIP_PASTE_KEEP_MINUTES = dev.vibeboard.strip.PasteStrip.PREF_KEEP_MINUTES
        const val DEFAULT_STRIP_PASTE_KEEP_MINUTES = dev.vibeboard.strip.PasteStrip.DEFAULT_KEEP_MINUTES
        const val PREF_SPELLING_CHANNEL = dev.vibeboard.shadow.LiveDecoder.PREF_SPELLING_CHANNEL
        const val DEFAULT_SPELLING_CHANNEL = dev.vibeboard.shadow.LiveDecoder.DEFAULT_SPELLING_CHANNEL
        const val PREF_BKSP_LETTER = dev.vibeboard.shadow.LiveDecoder.PREF_BKSP_LETTER
        const val DEFAULT_BKSP_LETTER = dev.vibeboard.shadow.LiveDecoder.DEFAULT_BKSP_LETTER
        const val PREF_EAGER_SPLIT = dev.vibeboard.shadow.LiveDecoder.PREF_EAGER_SPLIT
        const val DEFAULT_EAGER_SPLIT = dev.vibeboard.shadow.LiveDecoder.DEFAULT_EAGER_SPLIT
        const val PREF_PERSONAL_SPACE_RATE = dev.vibeboard.shadow.PersonalSpaceRate.PREF
        const val DEFAULT_PERSONAL_SPACE_RATE = dev.vibeboard.shadow.PersonalSpaceRate.DEFAULT
        const val PREF_DECODER_CASCADE = "vb_decoder_cascade"
        const val DEFAULT_DECODER_CASCADE = true
        /** every-word asking of the model (p2-llmfast): the cascade asks about every word of 3 or more letters, live and in shadow (CascadeLive.askEveryWord) */
        const val PREF_MODEL_EVERY_WORD = "vb_model_every_word"
        const val DEFAULT_MODEL_EVERY_WORD = true
        const val PREF_CASCADE_THRESHOLD = "vb_cascade_threshold"
        const val DEFAULT_CASCADE_THRESHOLD = 2.5
        const val PREF_CASCADE_WAIT_MS = "vb_cascade_wait_ms"
        const val DEFAULT_CASCADE_WAIT_MS = 40L
        /**
         * vb_llm_wait_ms: how long the commit at Space waits for the model's answer when it is not there yet, in ms (an int, a slider on the Language model screen, 0 to 150 in steps of 10; 0: never wait).
         * It was the hidden [PREF_CASCADE_WAIT_MS] (40 ms, which the adaptive wait also cut short or skipped); the default is now [DEFAULT_LLM_WAIT_MS] and the wait is always the whole budget
         * (docs/engine-decoder.md section 144; defaults generation 8, a correction: installs that never set it follow the new default). [OLD_LLM_WAIT_MS] is what the budget was before.
         */
        const val PREF_LLM_WAIT_MS = "vb_llm_wait_ms"
        const val OLD_LLM_WAIT_MS = 40
        /** the default before defaults generation 13 (generation 8 made it 60; the user's answer timings showed most late answers come 61 to 80 ms after the Space) */
        const val OLD2_LLM_WAIT_MS = 60
        const val DEFAULT_LLM_WAIT_MS = 80
        const val LLM_WAIT_MS_MIN = 0
        const val LLM_WAIT_MS_MAX = 150
        const val LLM_WAIT_MS_STEP = 10
        @JvmStatic fun llmWaitMs(prefs: android.content.SharedPreferences): Int {
            val d = dev.vibeboard.auto.AutoSettings.valueFor(prefs, PREF_LLM_WAIT_MS) ?: DEFAULT_LLM_WAIT_MS   // nothing stored and decided automatically: the automatic value (a stored value is the person's)
            val v = try { prefs.getInt(PREF_LLM_WAIT_MS, d) } catch (_: ClassCastException) { d }
            return v.coerceIn(LLM_WAIT_MS_MIN, LLM_WAIT_MS_MAX)
        }
        const val PREF_LEARN_ON_RESTORE = "vb_learn_on_restore"
        const val PREF_LEARN_EMAILS = "vb_learn_emails"
        const val PREF_SHIFT_SUGGESTIONS = "vb_shift_suggestions"
        const val PREF_SWIPE_TYPING = "vb_swipe_typing"
        const val PREF_SWIPE_PERSONAL = "vb_swipe_personal"
        const val PREF_SWIPE_PREVIEW_TEXT = "vb_swipe_preview_text"
        const val PREF_SWIPE_START_MS = "vb_swipe_start_ms"
        const val SWIPE_START_OFF = "off"
        const val DEFAULT_SWIPE_START = "200"
        /** the swipe start allowance as a slider: 0 (off) to [SWIPE_START_MAX_MS] in steps of [SWIPE_START_STEP_MS]; it was a choice of off, 150, 200 and 300 ms */
        const val DEFAULT_SWIPE_START_MS = 200
        const val SWIPE_START_MAX_MS = 500
        const val SWIPE_START_STEP_MS = 50
        /** the old choices (ms); the stored form is still the old one: "off" or the number as text, so that an older build reads 150, 200 and 300 and takes any other value as off */
        val SWIPE_START_CHOICES = listOf(150, 200, 300)

        /** a stored allowance (text "off" or a number, or an Int) in ms: 0 (off) to [SWIPE_START_MAX_MS]; anything else reads as off */
        @JvmStatic fun swipeStartFromStored(v: Any?): Int = when (v) {
            is String -> v.trim().toIntOrNull()
            is Int -> v
            else -> null
        }?.takeIf { it in 0..SWIPE_START_MAX_MS } ?: 0

        /** the form the slider stores: "off" for 0, else the number as text (what older builds read) */
        @JvmStatic fun swipeStartToStored(ms: Int): String = if (ms <= 0) SWIPE_START_OFF else ms.toString()

        /** Swipe start allowance in ms: 0 = off. Reads the old stored strings ("off", "150", "200", "300") and the slider's. */
        @JvmStatic fun swipeStartMs(prefs: android.content.SharedPreferences): Int {
            val v = try { prefs.getString(PREF_SWIPE_START_MS, DEFAULT_SWIPE_START) } catch (_: ClassCastException) { null }
            return swipeStartFromStored(v)
        }

        const val PREF_SWIPE_START_DISTANCE = "vb_swipe_start_distance"
        /** the swipe start distance, percent of a key width: the guard always used 50 (dev.vibeboard.swipe.GestureGuard.START_KEY_WIDTHS, still the guard own reference); the default is 75 since defaults generation 8, a correction */
        const val OLD_SWIPE_START_DISTANCE = 50
        /** the default of generations 10 to 13 (75); generation 14 makes 100 the default for fresh installs only */
        const val OLD2_SWIPE_START_DISTANCE = 75
        const val DEFAULT_SWIPE_START_DISTANCE = 100
        const val SWIPE_START_DISTANCE_MIN = 20
        const val SWIPE_START_DISTANCE_MAX = 150
        const val SWIPE_START_DISTANCE_STEP = 5
        @JvmStatic fun swipeStartDistancePercent(prefs: android.content.SharedPreferences): Int {
            val v = try { prefs.getInt(PREF_SWIPE_START_DISTANCE, DEFAULT_SWIPE_START_DISTANCE) } catch (_: ClassCastException) { DEFAULT_SWIPE_START_DISTANCE }
            return v.coerceIn(SWIPE_START_DISTANCE_MIN, SWIPE_START_DISTANCE_MAX)
        }
        const val PREF_SPELLCHECK_UNDERLINE = "vb_spellcheck_underline"
        /** the old on/off switch, only read when PREF_SPACE_SWIPE_SENSITIVITY was never set (off becomes "off", on becomes the default) */
        const val PREF_SPACE_SWIPE_IMMEDIATE = "vb_space_swipe_immediate"
        const val PREF_SPACE_SWIPE_SENSITIVITY = "vb_space_swipe_sensitivity"
        const val PREF_SPACE_SWIPE_VERTICAL = "vb_space_swipe_vertical"
        /**
         * vb_space_swipe_step: how far a horizontal space bar swipe travels per cursor step, in tenths of a dp (an int, slider). HeliBoard's fixed distance was 10 dp
         * ([OLD_SPACE_SWIPE_STEP], what installs before defaults generation 7 had); the default is about 2.2 times as sensitive ([DEFAULT_SPACE_SWIPE_STEP] = 4.5 dp, 100 / 45 = 2.22).
         * Only the cursor move uses it: the language switch swipe has its own distance setting and the vertical and delete swipes keep their own steps.
         */
        const val PREF_SPACE_SWIPE_STEP = "vb_space_swipe_step"
        const val OLD_SPACE_SWIPE_STEP = 100
        const val DEFAULT_SPACE_SWIPE_STEP = 45
        const val SPACE_SWIPE_STEP_MIN = 20
        const val SPACE_SWIPE_STEP_MAX = 200
        const val SPACE_SWIPE_STEP_STEP = 5
        /**
         * vb_space_swipe_line_step: how far the finger travels up or down on the space bar per line, in tenths of a dp (an int, slider). It was a fixed 28 dp
         * before; the default is 20 dp (1.4 times as sensitive, 28 felt a bit low). The distance before the first line moves is 1.3 times this.
         */
        const val PREF_SPACE_SWIPE_LINE_STEP = "vb_space_swipe_line_step"
        const val OLD_SPACE_SWIPE_LINE_STEP = 280
        const val DEFAULT_SPACE_SWIPE_LINE_STEP = 200
        const val SPACE_SWIPE_LINE_STEP_MIN = 100
        const val SPACE_SWIPE_LINE_STEP_MAX = 400
        const val SPACE_SWIPE_LINE_STEP_STEP = 5
        @JvmStatic fun spaceSwipeLineStep(prefs: android.content.SharedPreferences): Int {
            val v = try { prefs.getInt(PREF_SPACE_SWIPE_LINE_STEP, DEFAULT_SPACE_SWIPE_LINE_STEP) } catch (_: ClassCastException) { DEFAULT_SPACE_SWIPE_LINE_STEP }
            return v.coerceIn(SPACE_SWIPE_LINE_STEP_MIN, SPACE_SWIPE_LINE_STEP_MAX)
        }
        @JvmStatic fun spaceSwipeStep(prefs: android.content.SharedPreferences): Int {
            val v = try { prefs.getInt(PREF_SPACE_SWIPE_STEP, DEFAULT_SPACE_SWIPE_STEP) } catch (_: ClassCastException) { DEFAULT_SPACE_SWIPE_STEP }
            return v.coerceIn(SPACE_SWIPE_STEP_MIN, SPACE_SWIPE_STEP_MAX)
        }
        /**
         * vb_space_swipe_vibration: how strong the tick of a space bar cursor swipe is, percent of the strength it had before ([OLD_SPACE_SWIPE_VIBRATION] = 100); 0 = none. The default is
         * softer ([DEFAULT_SPACE_SWIPE_VIBRATION], defaults generation 11, a correction). See dev.vibeboard.feedback.SwipeHaptics.
         */
        const val PREF_SPACE_SWIPE_VIBRATION = "vb_space_swipe_vibration"
        const val OLD_SPACE_SWIPE_VIBRATION = 100
        const val DEFAULT_SPACE_SWIPE_VIBRATION = 40
        const val SPACE_SWIPE_VIBRATION_MIN = 0
        const val SPACE_SWIPE_VIBRATION_MAX = 100
        const val SPACE_SWIPE_VIBRATION_STEP = 5
        @JvmStatic fun spaceSwipeVibration(prefs: android.content.SharedPreferences): Int {
            val v = try { prefs.getInt(PREF_SPACE_SWIPE_VIBRATION, DEFAULT_SPACE_SWIPE_VIBRATION) } catch (_: ClassCastException) { DEFAULT_SPACE_SWIPE_VIBRATION }
            return v.coerceIn(SPACE_SWIPE_VIBRATION_MIN, SPACE_SWIPE_VIBRATION_MAX)
        }
        /** vb_space_bar_background: the space bar has a key background (and border) like the other keys; off: only its label and hints are drawn */
        const val PREF_SPACE_BAR_BACKGROUND = "vb_space_bar_background"
        const val DEFAULT_SPACE_BAR_BACKGROUND = true
        /** vb_light_up_pressed: a pressed key is also lit as a rounded, semi-transparent highlight over its printed rectangle */
        const val PREF_LIGHT_UP_PRESSED = "vb_light_up_pressed"
        const val DEFAULT_LIGHT_UP_PRESSED = false
        /** vb_fill_strip_gap: "No line above the keyboard" (Appearance); off: as before */
        const val PREF_FILL_STRIP_GAP = "vb_fill_strip_gap"
        const val DEFAULT_FILL_STRIP_GAP = false
        /** vb_light_up_space: "Light up the space bar" (only with "Light up keys while pressed"); off: the space bar is lit only while its background is shown, as before */
        const val PREF_LIGHT_UP_SPACE = "vb_light_up_space"
        const val DEFAULT_LIGHT_UP_SPACE = false
        /** vb_light_up_shape: what the lit key looks like: "region" = the key's current decision region (what the key targets resized it to; the printed key where the key targets are off), "printed" = the printed rounded rectangle */
        const val PREF_LIGHT_UP_SHAPE = "vb_light_up_shape"
        const val LIGHT_UP_REGION = "region"
        const val LIGHT_UP_PRINTED = "printed"
        const val DEFAULT_LIGHT_UP_SHAPE = LIGHT_UP_REGION
        const val PREF_SPACE_LONG_PRESS = "vb_space_long_press"
        const val PREF_SPACE_FORGIVING = "vb_space_forgiving"
        /** off: the maintainer decides whether it becomes the default */
        const val DEFAULT_SPACE_FORGIVING = false
        const val SPACE_LONG_PRESS_NOTHING = "nothing"
        const val SPACE_LONG_PRESS_PICKER = "picker"
        const val DEFAULT_LEARN_ON_RESTORE = true
        const val DEFAULT_LEARN_EMAILS = true
        const val DEFAULT_SHIFT_SUGGESTIONS = true
        const val DEFAULT_SWIPE_TYPING = true   // on for fresh installs only since generation 14 (not a correction: an install made before keeps its state)
        const val DEFAULT_SWIPE_PERSONAL = true
        const val DEFAULT_SWIPE_PREVIEW_TEXT = false

        /** The word preview of Vibeboard's swipe typing: the stored value, else what the user explicitly stored for HeliBoard's own
         *  "floating preview" switch (only reachable with the gesture library), else off. Nothing is written: an install that never
         *  touched either switch reads off. */
        @JvmStatic fun swipePreviewText(prefs: android.content.SharedPreferences): Boolean = when {
            prefs.contains(PREF_SWIPE_PREVIEW_TEXT) -> prefs.getBoolean(PREF_SWIPE_PREVIEW_TEXT, DEFAULT_SWIPE_PREVIEW_TEXT)
            prefs.contains(helium314.keyboard.latin.settings.Settings.PREF_GESTURE_FLOATING_PREVIEW_TEXT) ->
                prefs.getBoolean(helium314.keyboard.latin.settings.Settings.PREF_GESTURE_FLOATING_PREVIEW_TEXT, DEFAULT_SWIPE_PREVIEW_TEXT)
            else -> DEFAULT_SWIPE_PREVIEW_TEXT
        }
        const val DEFAULT_SPELLCHECK_UNDERLINE = false
        const val DEFAULT_SPACE_SWIPE_VERTICAL = true
        const val DEFAULT_SPACE_LONG_PRESS = SPACE_LONG_PRESS_NOTHING

        const val DEFAULT_AUTO_I = true
        const val DEFAULT_KEEP_LOWERCASE = false
        const val DEFAULT_BEST_IN_MIDDLE = true
        const val DEFAULT_PERSONAL_PREDICTIONS = true
        const val DEFAULT_COMPLETIONS = true
        const val DEFAULT_COMPLETE_SPACE = false
        const val DEFAULT_LEARNED_CAPITALS = true
        const val DEFAULT_EXPAND_SHORTCUTS = true
        const val DEFAULT_WORD_MEMORY = true
        const val DEFAULT_HOLD_BACKSPACE_WORDS = true
        const val DEFAULT_BACKSPACE_ON_PRESS = true
        const val DEFAULT_TAP_WORD_END = false
        const val DEFAULT_HIDE_COMPOSING_UNDERLINE = false
        const val DEFAULT_UNDERLINE_ONLY_IN_TEXT = true
        const val DEFAULT_AUTOCORRECT_INDICATOR = false
        const val DEFAULT_SPACE_AFTER_PICK = true
        const val DEFAULT_ABSORB_SPACE_AFTER_PICK = true
        const val DEFAULT_AUTOCAP_MESSAGE_START = true   // what the keyboard did before the switch existed
        const val DEFAULT_AUTOCAP_LINE_BREAK = true      // ditto
        const val DEFAULT_CORRECT_ON_ENTER = true   // what the keyboard did before the switch existed
        const val DEFAULT_AUTOSPACE_IMMEDIATE = true
        const val DEFAULT_FIX_DIGIT_SLIPS = true
        const val DEFAULT_DIGITS_IN_WORDS = true
        const val DEFAULT_PUNCT_EATS_TYPED_SPACE = true
        const val DEFAULT_AUTOSPACE_SKIP_SINGLE_LETTER = true
        const val DEFAULT_AUTOSPACE_KEEP_DOMAINS = true
        const val DEFAULT_DECODER_CORRECTS = false
    }
}
