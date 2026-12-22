// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import helium314.keyboard.latin.utils.prefs
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import dev.vibeboard.collect.CollectPrefs
import dev.vibeboard.collect.CorrLog
import dev.vibeboard.collect.LearnedBackup
import dev.vibeboard.collect.VbLearner
import dev.vibeboard.engine.FieldShapes
import dev.vibeboard.engine.HitEngine
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.KeyViz
import dev.vibeboard.engine.ModelKeyPriors
import dev.vibeboard.llm.LlmPrefs
import dev.vibeboard.personal.PersonalPrefs
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.isVibeboardPinned
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.settings.LocalCloseSearch
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.preferences.Preference

/**
 * The settings search of the screens that Vibeboard added to HeliBoard's settings.
 *
 * HeliBoard's search ([helium314.keyboard.settings.SettingsContainer]) only knows the [Setting]s that the screens of
 * HeliBoard create. Vibeboard's own Compose screens build their rows directly, so nothing of them was searchable.
 * Every setting, button and switch of those screens is listed here once ([entries]) with where it is shown, and
 * [createSettings] turns the list into search results that open that screen. A screen listed in [VbScreen] gets an entry
 * of its own. VbSearchTest fails when a row of one of these screens has no entry, when an entry is not on its screen,
 * and when a screen is not in the navigation graph.
 *
 * The typing, haptic, space and layout settings of Vibeboard are on HeliBoard's screens and are created there as
 * [Setting]s (search results show them in place, like all of HeliBoard's), VbSearchTest checks those too.
 */
enum class VbScreen(val route: String, @StringRes val title: Int, @StringRes val summary: Int?, val keywords: String) {
    DATA(SettingsDestination.VibeboardData, R.string.vb_data_title, R.string.vb_data_summary,
        "privacy statistics collect logging export erase delete forget personal learned weights measurements backup quiet battery data settings configuration review"),
    TYPING(SettingsDestination.TypingAccuracy, R.string.vb_typing_accuracy_title, R.string.vb_typing_accuracy_summary,
        "key targets protected free balanced labels hints hit regions space bar edge posture calibration key centers thumbs accuracy typos"),
    KEY_SHAPES(SettingsDestination.KeyShapesByField, R.string.vb_key_shapes_title, R.string.vb_key_shapes_summary,
        "key shapes field type password e-mail email web address url private incognito lock screen shift learned move moving context"),
    SWIPE(SettingsDestination.SwipeTyping, R.string.vb_swipe_screen_title, R.string.vb_swipe_screen_summary,
        "swipe gesture typing slide word shape preview bubble"),
    DEVELOPER(SettingsDestination.Developer, R.string.vb_developer_title, R.string.vb_developer_summary,
        "debug developer overlay trace inspector correction log key shapes tuning context weight gamma benchmark comparison model compatibility"),
    SHARE(SettingsDestination.ShareStats, R.string.vb_share_title, R.string.vb_share_summary,
        "share send developer friends anonymous statistics numbers file identifier look preview allowlist opt in manual"),
    CORRECTION_LOG(SettingsDestination.CorrectionLog, R.string.vb_corrlog_title, R.string.vb_corrlog_view_summary,
        "view review corrections autocorrect debug export clear"),
    TYPING_TEST(SettingsDestination.TypingTest, R.string.vb_tt_title, R.string.vb_tt_open_summary,
        "typing test known phrases speed words per minute errors ground truth evaluation developer testing numbers"),
    STATS(SettingsDestination.YourTyping, R.string.vb_stats_title, R.string.vb_stats_summary,
        "typing statistics stats numbers accuracy wrong letters hand fixes per week chart missed keys miss rate neighbor fast taps speed backspaces autocorrections suggestions picks words taps characters your typing personal read only"),
    START(SettingsDestination.StartSuggestions, R.string.vb_start_title, R.string.vb_start_enabled_summary,
        "empty text box own three suggestions words phrases greeting"),
    POPUPS(SettingsDestination.PopupMenus, R.string.vb_popups_title, R.string.vb_popups_summary,
        "long press menu popup keys accents symbols letters entries add remove delete reorder order move reset default each key layout custom characters multi hint edit"),
    AUTO(SettingsDestination.AutoSettings, R.string.vb_auto_title, R.string.vb_auto_summary_on,
        "automatic auto let the keyboard choose technical settings speed corrections measure phone pick"),
    MODEL(SettingsDestination.LanguageModel, R.string.vb_llm_title, R.string.vb_llm_no_model_summary,
        "model llm gguf import download neural network predictions suggestions benchmark threads speed"),
    CHANGES(SettingsDestination.YourChanges, R.string.vb_yc_title, R.string.vb_yc_summary,
        "your changes changed differ differs default defaults revert reset undo restore original modified customized what i changed list diff"),
    ;

    val entryKey get() = "vb_screen_" + name.lowercase()
}

/**
 * One searchable item: [key] is the preference key, or a name of its own for rows that are buttons; [screen] is the
 * screen that shows it; a result opens [opens] instead where the row itself opens another screen.
 */
class VbEntry(
    val key: String,
    @StringRes val title: Int,
    @StringRes val summary: Int?,
    val keywords: String,
    val screen: VbScreen,
    val opens: VbScreen? = null,
)

object VbSearch {
    private const val COLLECT = "collect data statistics logging privacy"
    private const val DEBUG = "debug developer"

    val entries: List<VbEntry> = VbScreen.values().map { VbEntry(it.entryKey, it.title, it.summary, it.keywords, it) } + listOf(
        // Vibeboard data
        VbEntry(HitEngine.PREF, R.string.vb_hit_title, R.string.vb_hit_summary,
            "touch tap thumb accuracy keys typos learn regions", VbScreen.TYPING),
        VbEntry(HitEngine.SPACE_PREF, R.string.vb_hit_space_title, R.string.vb_hit_space_summary,
            "spacebar space bar top edge reach letter keys", VbScreen.TYPING),
        VbEntry(KeyPriors.MODE_PREF, R.string.vb_key_targets_title, R.string.vb_key_targets_summary,
            "key targets context aware protected free off hit regions decoder touch keyboard moving keys moving key size resize resizing balanced adaptive keys adaptive", VbScreen.TYPING),
        VbEntry(KeyPriors.LABELS_PROTECTED_PREF, R.string.vb_key_labels_title, R.string.vb_key_labels_summary,
            "key targets labels letters move moving draw protected free moving keys", VbScreen.TYPING),
        VbEntry(dev.vibeboard.engine.KeyLabels.LEARNED_PREF, R.string.vb_key_labels_learned_title, R.string.vb_key_labels_learned_summary,
            "key labels letters learned centers still static where taps land printed middle", VbScreen.TYPING),
        VbEntry(dev.vibeboard.engine.KeyLabels.HINTS_FOLLOW_PREF, R.string.vb_hints_follow_title, R.string.vb_hints_follow_summary,
            "hint symbols letters follow move labels corner long press", VbScreen.TYPING),
        VbEntry(dev.vibeboard.engine.SymbolPos.PREF, R.string.vb_symbol_keys_title, R.string.vb_symbol_keys_summary,
            "long press symbols popup hint key positions learned printed moving key targets context letters", VbScreen.TYPING),
        VbEntry(dev.vibeboard.layout.SelfPopup.PREF, R.string.vb_self_popup_title, R.string.vb_self_popup_summary,
            "long press menu popup own letter key itself blocked covered neighbor key targets slide", VbScreen.TYPING),
        VbEntry(helium314.keyboard.latin.settings.Settings.PREF_VB_SLIDE_POPUP, R.string.vb_slide_popup, R.string.vb_slide_popup_summary,
            "slide sliding move moving finger off key long press menu popup open opens hold disable turn off", VbScreen.TYPING),
        VbEntry(helium314.keyboard.latin.settings.Settings.PREF_VB_SLIDE_POPUP_DISTANCE, R.string.vb_slide_popup_distance, R.string.vb_slide_popup_distance_summary,
            "slide sliding move moving finger distance cutoff threshold how far long press menu popup open slider", VbScreen.TYPING),
        VbEntry(helium314.keyboard.latin.settings.Settings.PREF_VB_SLIDE_POPUP_LETTERS, R.string.vb_slide_popup_letters, null,
            "slide sliding letter keys long press menu popup open", VbScreen.TYPING),
        VbEntry(KeyPriors.PAUSE_KEY_PREF, R.string.vb_key_targets_pause_title, R.string.vb_key_targets_pause_summary,
            "key targets pause resizing button temporarily disable suspend toggle suggestion strip toolbar context static", VbScreen.TYPING),
        VbEntry(ModelKeyPriors.PREF, R.string.vb_key_priors_model_title, R.string.vb_key_priors_model_summary,
            "key targets language model llm next letter", VbScreen.TYPING),
        VbEntry(KeyPriors.PREF_PUNCT_MODEL, R.string.vb_punct_model_title, R.string.vb_punct_model_summary,
            "key targets comma period punctuation marks language model llm odds sure touch", VbScreen.TYPING),
        VbEntry(KeyPriors.PREF_PUNCT_CONTEXT_LEAD, R.string.vb_punct_context_lead_title, R.string.vb_punct_context_lead_summary,
            "key targets comma period punctuation marks grow larger wider likely context border letters touch", VbScreen.TYPING),
        VbEntry(KeyPriors.PREF_MARK_LEARN, R.string.vb_mark_learn_title, R.string.vb_mark_learn_summary,
            "key targets comma period punctuation marks learn aim height vertical position thumb lands", VbScreen.TYPING),
        VbEntry(KeyPriors.PREF_MARK_GUARD, R.string.vb_mark_guard_title, R.string.vb_mark_guard_summary,
            "key targets comma period punctuation stray period guard periods period guard switch accidental sentence end margin", VbScreen.TYPING),
        VbEntry(KeyPriors.PREF_MARK_BACKSPACE, R.string.vb_mark_backspace_title, R.string.vb_mark_backspace_summary,
            "backspace delete period automatic space sentence end undo accidental period guard switch", VbScreen.TYPING),
        // the long-press menus screen: the web address switch (the same setting as "vb_url_field_keys" on Preferences, shown with the opposite wording)
        VbEntry("vb_url_same", R.string.vb_url_same_title, R.string.vb_url_same_summary,
            "web address url field fields browser address bar slash comma period top level domains tld dot com long press menus ordinary keys same as elsewhere", VbScreen.POPUPS),
        // the rows and the reset button of the field types table (Key shapes by field type): found by the name of the kind of field
        VbEntry("vb_ft_row_password", R.string.vb_ft_row_password, null,
            "field types table row password fields secret shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_row_email", R.string.vb_ft_row_email, null,
            "field types table row e-mail email address fields shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_row_web", R.string.vb_ft_row_web, null,
            "field types table row web address url fields browser address bar shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_row_private", R.string.vb_ft_row_private, null,
            "field types table row no suggestions private fields search shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_row_incognito", R.string.vb_ft_row_incognito, null,
            "field types table row incognito private mode fields shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_row_own_app", R.string.vb_ft_row_own_app, null,
            "field types table row own fields settings search boxes this keyboard shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_row_locked", R.string.vb_ft_row_locked, null,
            "field types table row lock screen locked device pin shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_row_unknown", R.string.vb_ft_row_unknown, null,
            "field types table row unknown fields that do not say what they are no input type shapes shift learn keys learn words", VbScreen.KEY_SHAPES),
        VbEntry(dev.vibeboard.engine.KeyPriors.URL_SEARCH_PREF, R.string.vb_url_search_moves_title, R.string.vb_url_search_moves_summary,
            "address bar search searches move keys shift web address url browser field types table key targets", VbScreen.KEY_SHAPES),
        VbEntry("vb_ft_reset", R.string.vb_ft_reset, null,
            "field types table reset defaults restore default rows checkboxes", VbScreen.KEY_SHAPES),
        // Your changes: the group of automatic values (shown even while it is empty)
        VbEntry("vb_yc_auto", R.string.vb_yc_auto_title, R.string.vb_yc_auto_intro,
            "chosen by the keyboard automatic auto values not default kept keep as my setting why", VbScreen.CHANGES),
        VbEntry(KeyViz.PREF, R.string.vb_show_key_targets_title, R.string.vb_show_key_targets_summary,
            "key targets overlay regions visualize draw $DEBUG", VbScreen.DEVELOPER),
        VbEntry(KeyViz.PREF_MODEL, R.string.vb_show_key_targets_model_title, R.string.vb_show_key_targets_model_summary,
            "key targets overlay language model compare $DEBUG", VbScreen.DEVELOPER),
        VbEntry(KeyViz.PREF_SHAPES, R.string.vb_show_key_shapes_title, R.string.vb_show_key_shapes_summary,
            "key targets shapes outlines borders regions lines draw show visualize", VbScreen.TYPING),
        VbEntry(dev.vibeboard.engine.FnKeys.PREF, R.string.vb_function_keys_title, R.string.vb_function_keys_summary,
            "key targets shapes function keys shift emoji enter backspace 123 symbols language accidental press slip", VbScreen.TYPING),
        VbEntry(dev.vibeboard.engine.FnKeys.SET_PREF, R.string.vb_function_keys_set_title, R.string.vb_function_keys_set_summary,
            "key targets function keys which shift emoji enter backspace 123 symbols only narrow all", VbScreen.TYPING),
        VbEntry(KeyViz.PREF_EXACT, R.string.vb_show_key_targets_exact_title, R.string.vb_show_key_targets_exact_summary,
            "key targets overlay pixel exact reference slow $DEBUG", VbScreen.DEVELOPER),
        VbEntry(dev.vibeboard.typing.AcroWord.PREF, R.string.vb_acronym_trust_title, R.string.vb_acronym_trust_summary,
            "acronym acronyms initialism capitals caps lock shift uppercase gpu llm key targets context trust taps less confident predicted next keys autocorrect replace replacements", VbScreen.TYPING),
        VbEntry(dev.vibeboard.typing.UrlWord.PREF, R.string.vb_url_mode_title, R.string.vb_url_mode_summary,
            "url urls web address link website www http https domain dot com e-mail email @ path slash key targets context trust taps less confident predicted next letters autocorrect replace learn words", VbScreen.TYPING),
        VbEntry("vb_key_shapes_open", R.string.vb_key_shapes_title, R.string.vb_key_shapes_summary,
            "password e-mail email web address url private incognito field shapes shift learned centers move moving context lock screen learn words keys positions table reset defaults checkbox", VbScreen.TYPING, opens = VbScreen.KEY_SHAPES),
        VbEntry(CollectPrefs.TOUCH, R.string.vb_collect_touch_title, R.string.vb_collect_touch_summary,
            "$COLLECT thumbs taps keys", VbScreen.DATA),
        VbEntry(CollectPrefs.TUNING, R.string.vb_collect_tuning_title, R.string.vb_collect_tuning_summary,
            "$COLLECT scores ranks outcomes suggestions word boundaries", VbScreen.DATA),
        VbEntry(CollectPrefs.TIMING, R.string.vb_collect_timing_title, R.string.vb_collect_timing_summary,
            "$COLLECT speed slow performance latency", VbScreen.DATA),
        VbEntry(CollectPrefs.TAP_SAMPLE, R.string.vb_collect_tap_sample_title, R.string.vb_collect_tap_sample_summary,
            "$COLLECT touch taps offset", VbScreen.DATA),
        VbEntry(DecoderShadow.PREF, R.string.vb_decoder_shadow_title, R.string.vb_decoder_shadow_summary,
            "decoder experimental word log numbers $COLLECT", VbScreen.DATA),
        VbEntry(dev.vibeboard.collect.ModesShadow.PREF, R.string.vb_compare_modes_title, R.string.vb_compare_modes_summary,
            "key targets modes compare protected balanced free tail cap shadow measurement $COLLECT", VbScreen.DATA),
        VbEntry(CollectPrefs.WARNINGS, R.string.vb_collect_warnings_title, R.string.vb_collect_warnings_summary,
            "saving problems storage errors message suggestion strip", VbScreen.DATA),
        VbEntry(CollectPrefs.DEBUG_OVERLAY, R.string.vb_debug_overlay_title, R.string.vb_debug_overlay_summary,
            "overlay key cells tap points candidate scores draw $DEBUG", VbScreen.DEVELOPER),
        VbEntry(VbTypingSettings.PREF_DEBUG_EDITOR_TRACE, R.string.vb_debug_editor_trace_title, R.string.vb_debug_editor_trace_summary,
            "trace editor calls record text field log $DEBUG", VbScreen.DEVELOPER),
        VbEntry(VbTypingSettings.PREF_DEBUG_TRACE_PRIVATE, R.string.vb_debug_trace_private_title, R.string.vb_debug_trace_private_summary,
            "trace editor private incognito no learning no suggestions search field record $DEBUG", VbScreen.DEVELOPER),
        VbEntry("vb_debug_editor_trace_copy", R.string.vb_debug_editor_trace_copy, R.string.vb_debug_editor_trace_copy_summary,
            "trace editor clipboard export $DEBUG", VbScreen.DEVELOPER),
        VbEntry("vb_debug_editor_trace_file", R.string.vb_debug_editor_trace_file, null,
            "trace editor export save file $DEBUG", VbScreen.DEVELOPER),
        VbEntry("vb_debug_editor_trace_clear", R.string.vb_debug_editor_trace_clear, R.string.vb_debug_editor_trace_clear_summary,
            "trace editor delete $DEBUG", VbScreen.DEVELOPER),
        VbEntry(CorrLog.PREF, R.string.vb_corrlog_title, R.string.vb_corrlog_summary,
            "correction log corrections autocorrect text store review $DEBUG", VbScreen.DEVELOPER),
        VbEntry("vb_corrlog_view", R.string.vb_corrlog_view, R.string.vb_corrlog_view_summary,
            "correction log corrections review export clear", VbScreen.DEVELOPER, opens = VbScreen.CORRECTION_LOG),
        VbEntry("vb_tt_open_title", R.string.vb_tt_open_title, R.string.vb_tt_open_summary,
            "typing test known phrases speed words per minute errors ground truth evaluation $DEBUG", VbScreen.DEVELOPER, opens = VbScreen.TYPING_TEST),
        VbEntry("vb_data_export", R.string.vb_data_export, R.string.vb_data_export_summary,
            "export save file json statistics share $COLLECT", VbScreen.DATA),
        VbEntry("vb_share_open", R.string.vb_share_row, R.string.vb_share_summary,
            "share send developer friends anonymous statistics numbers file identifier new random view preview $COLLECT", VbScreen.DATA, opens = VbScreen.SHARE),
        VbEntry("vb_stats_open", R.string.vb_stats_row, R.string.vb_stats_summary,
            "typing statistics stats numbers accuracy wrong letters hand fixes per week chart missed keys miss rate neighbor fast taps speed backspaces autocorrections suggestions picks words taps characters your typing personal read only $COLLECT", VbScreen.DATA, opens = VbScreen.STATS),
        VbEntry("vb_data_erase", R.string.vb_data_erase, R.string.vb_data_erase_summary,
            "erase delete wipe remove reset privacy $COLLECT", VbScreen.DATA),
        VbEntry(LearnedBackup.PREF, R.string.vb_backup_title, R.string.vb_backup_summary,
            "backup android cloud google learned data (the file: Advanced, Backup and restore)", VbScreen.DATA),
        VbEntry("vb_backup_one", R.string.backup_restore_title, R.string.vb_backup_one_summary,
            "backup restore export import save file move new phone transfer settings typing history learned data vocabulary passphrase encrypted older", VbScreen.DATA),
        VbEntry("vb_data_caps_forget", R.string.vb_data_caps_forget, R.string.vb_data_caps_forget_summary,
            "capitals capital letters uppercase learned forget delete erase delete what it learned", VbScreen.DATA),
        VbEntry(PersonalPrefs.PREF, R.string.vb_personal_store, R.string.vb_personal_store_summary,
            "personal language store words phrases pairs memory learn privacy", VbScreen.DATA),
        VbEntry("vb_personal_forget_hour", R.string.vb_personal_forget_hour, R.string.vb_personal_forget_hour_summary,
            "personal forget delete erase recent privacy delete what it learned learned", VbScreen.DATA),
        VbEntry("vb_personal_forget_day", R.string.vb_personal_forget_day, R.string.vb_personal_forget_day_summary,
            "personal forget delete erase recent privacy delete what it learned learned", VbScreen.DATA),
        VbEntry("vb_personal_forget_all", R.string.vb_personal_forget_all, R.string.vb_personal_forget_all_summary,
            "personal forget delete erase everything privacy delete what it learned learned", VbScreen.DATA),
        VbEntry(VbLearner.PREF, R.string.vb_learned_weights, R.string.vb_learned_weights_summary,
            "learner learned decision weights decoder trust taps", VbScreen.DATA),
        VbEntry("vb_learner_reset", R.string.vb_learner_reset, R.string.vb_learner_reset_summary,
            "learner learned decision weights decoder defaults delete", VbScreen.DATA),
        VbEntry(dev.vibeboard.collect.VbPosture.PREF, R.string.vb_posture_touch_title, R.string.vb_posture_touch_summary,
            "posture one handed thumb hand key centers centres targets two thumbs", VbScreen.TYPING),
        VbEntry("vb_posture_calibrate", R.string.vb_posture_calibrate, R.string.vb_posture_calibrate_summary,
            "posture one handed thumb hand calibrate calibration $COLLECT", VbScreen.TYPING),
        VbEntry(dev.vibeboard.engine.PostureBadge.PREF, R.string.vb_show_posture_title, R.string.vb_show_posture_summary,
            "posture detected two thumbs left right handed one hand badge debug show", VbScreen.DEVELOPER),
        VbEntry("vb_posture_calibration_delete", R.string.vb_posture_calibration_delete, R.string.vb_posture_calibration_delete_summary,
            "posture calibration delete erase", VbScreen.TYPING),
        VbEntry(dev.vibeboard.inspect.DecisionInspector.PREF, R.string.vb_decision_inspector_title, R.string.vb_decision_inspector_summary,
            "decision inspector debug numbers why prediction wrong factors odds panel button evaluate word score suggestions page strip candidates sources replaced next word $DEBUG", VbScreen.DEVELOPER),
        VbEntry("vb_import_words_title", R.string.vb_import_words_title, R.string.vb_import_words_summary,
            "import words names contacts text file list paste type wordlist word list teach learn add dictionary private preview remove imported", VbScreen.DATA),
        VbEntry("vb_learned_list_title", R.string.vb_learned_list_title, R.string.vb_learned_list_summary,
            "learned list words capitals sign words addresses handles hashtags corrections entries search forget delete remove personal store see what kept", VbScreen.DATA),
        VbEntry("vb_slips_title", R.string.vb_slips_title, R.string.vb_slips_summary,
            "slips learned words typos clean up cleanup forget keep check personal store fragments", VbScreen.DATA),
        VbEntry(dev.vibeboard.collect.Quiet.PREF, R.string.vb_quiet_title, R.string.vb_quiet_summary,
            "quiet battery power only what typing needs measuring shadow stop save cpu processor $DEBUG", VbScreen.DATA),
        VbEntry("vb_quiet_details", R.string.vb_quiet_details_title, R.string.vb_quiet_details_summary,
            "quiet only what typing needs turns off stays shadow learner samples statistics traces overlays correction log list", VbScreen.DATA),
        VbEntry("vb_battery", R.string.vb_battery_title, R.string.vb_battery_none,
            "battery cpu time per 100 words processor power quiet model decisions predictions measuring", VbScreen.DATA),
        VbEntry(dev.vibeboard.engine.ContextWeight.PREF, R.string.vb_gamma_title, R.string.vb_gamma_summary,
            "key targets context weight gamma custom own number tuning protected free decision touch", VbScreen.DEVELOPER),
        VbEntry(dev.vibeboard.engine.ContextWeight.PREF_VALUE, R.string.vb_gamma_value, null,
            "key targets context weight gamma custom own number tuning", VbScreen.DEVELOPER),
        VbEntry("vb_gamma_reset", R.string.vb_gamma_reset, R.string.vb_gamma_reset_summary,
            "key targets context weight gamma custom reset default", VbScreen.DEVELOPER),
        VbEntry(dev.vibeboard.collect.VbLearner.PREF_LEARN_GAMMA, R.string.vb_learn_gamma_title, R.string.vb_learn_gamma_summary,
            "key targets context weight gamma learn learned learning automatic my typing estimate protected free", VbScreen.DEVELOPER),
        VbEntry(dev.vibeboard.engine.KeyPriors.PREF_TOUCH_TAIL, R.string.vb_touch_tail_title, R.string.vb_touch_tail_summary,
            "key targets touch term tail wide narrow width spread taps shadow compare", VbScreen.DEVELOPER),
        VbEntry(dev.vibeboard.engine.KeyPriors.PREF_NUMBER_ROW_TOUCH, R.string.vb_number_row_touch_title, R.string.vb_number_row_touch_summary,
            "key targets number row digits numbers touch context compare comparison aid", VbScreen.DEVELOPER),
        VbEntry(dev.vibeboard.engine.KeyPriors.PREF_PUNCT_TOUCH, R.string.vb_punct_touch_title, R.string.vb_punct_touch_summary,
            "key targets comma period punctuation marks touch context compare comparison aid", VbScreen.DEVELOPER),
        VbEntry(dev.vibeboard.engine.KeyPriors.PREF_FREE_REST_LIMITS, R.string.vb_free_rest_limits_title, R.string.vb_free_rest_limits_summary,
            "key targets free balanced limits cap word start first key compare comparison aid", VbScreen.DEVELOPER),
        VbEntry("vb_learned_gamma", R.string.vb_learned_gamma_title, R.string.vb_learned_gamma_summary,
            "key targets context weight gamma learned value estimate interval evidence taps default in effect", VbScreen.DEVELOPER),
        VbEntry(KeyViz.PREF_MOTION, R.string.vb_shape_glide_title, R.string.vb_shape_glide_summary,
            "key targets shapes borders lines glide motion animation smooth move", VbScreen.DEVELOPER),
        // Correction log
        VbEntry("vb_corrlog_export", R.string.vb_corrlog_export, null,
            "correction log corrections export save file jsonl", VbScreen.CORRECTION_LOG),
        VbEntry("vb_corrlog_clear", R.string.vb_corrlog_clear, null,
            "correction log corrections delete erase", VbScreen.CORRECTION_LOG),
        // Start suggestions
        VbEntry(Settings.PREF_VB_START_ENABLED, R.string.vb_start_enabled, R.string.vb_start_enabled_summary,
            "start suggestions empty text box own words phrases", VbScreen.START),
        VbEntry(Settings.PREF_VB_START_SUGGESTION_PREFIX + 1, R.string.vb_start_left, null,
            "start suggestion empty text box own word phrase", VbScreen.START),
        VbEntry(Settings.PREF_VB_START_SUGGESTION_PREFIX + 2, R.string.vb_start_middle, null,
            "start suggestion empty text box own word phrase", VbScreen.START),
        VbEntry(Settings.PREF_VB_START_SUGGESTION_PREFIX + 3, R.string.vb_start_right, null,
            "start suggestion empty text box own word phrase", VbScreen.START),
        // Language model
        VbEntry("vb_llm_import", R.string.vb_llm_import, R.string.vb_llm_import_summary,
            "model language llm gguf file import load add", VbScreen.MODEL),
        VbEntry("vb_llm_import_all", R.string.vb_model_import_all, null,
            "model language llm gguf file import add show all files list picker not listed downloads", VbScreen.MODEL),
        VbEntry("vb_llm_delete", R.string.vb_llm_delete, null,
            "model language llm gguf remove erase", VbScreen.MODEL),
        // (the row "The last load of the model did not finish" is shown only while that is true, so it is not a search entry)
        VbEntry("vb_llm_download", R.string.vb_llm_category_download, R.string.vb_llm_download_explainer,
            "model language llm gguf get internet browser licence license", VbScreen.MODEL),
        VbEntry(LlmPrefs.SHADOW, R.string.vb_llm_shadow, R.string.vb_llm_shadow_summary,
            "model language llm measure evaluation background", VbScreen.DATA),
        VbEntry(LlmPrefs.PREDICTIONS, R.string.vb_llm_predictions, R.string.vb_llm_predictions_summary,
            "model language llm next word predictions suggestions", VbScreen.MODEL),
        VbEntry(LlmPrefs.THREADS, R.string.vb_llm_threads, null,
            "model language llm advanced cpu cores threads speed performance battery power", VbScreen.MODEL),
        VbEntry(LlmPrefs.WAIT, R.string.vb_llm_threads_wait, R.string.vb_llm_threads_wait_summary,
            "model language llm advanced threads wait sleep spin spinning polling busy cpu battery power drain", VbScreen.MODEL),
        VbEntry(dev.vibeboard.typing.VbTypingSettings.PREF_LLM_WAIT_MS, R.string.vb_llm_wait, R.string.vb_llm_wait_summary,
            "model language llm wait budget milliseconds ms space commit answer late timeout pause delay lag slider", VbScreen.MODEL),
        VbEntry(LlmPrefs.IDLE_UNLOAD, R.string.vb_llm_idle, R.string.vb_llm_idle_summary,
            "model language llm unload idle memory ram load loaded keep never minutes hour", VbScreen.MODEL),
        VbEntry(LlmPrefs.STRATEGY, R.string.vb_llm_strategy, null,
            "model language llm scoring batched sequential speed performance", VbScreen.MODEL),
        VbEntry(LlmPrefs.THREAD_PRESET, R.string.vb_llm_thread_setup, null,
            "model language llm threads cpu cores speed performance", VbScreen.MODEL),
        VbEntry(dev.vibeboard.auto.AutoSettings.PREF_ON, R.string.vb_auto_title, R.string.vb_auto_switch_summary,
            "automatic auto let the keyboard choose technical settings speed corrections measure phone pick back to automatic", VbScreen.AUTO),
        VbEntry("vb_auto_back_all", R.string.vb_auto_back_all, R.string.vb_auto_back_all_summary,
            "automatic auto let the keyboard choose hand back return my changes", VbScreen.AUTO),
        VbEntry("vb_recommended_defaults", R.string.vb_recommended_title, R.string.vb_recommended_summary,
            "recommended defaults reset frozen kept earlier old values update upgrade follow", VbScreen.DEVELOPER),
        VbEntry("vb_llm_benchmark", R.string.vb_llm_benchmark, R.string.vb_llm_benchmark_summary,
            "model language llm speed performance test timing", VbScreen.DEVELOPER),
        VbEntry(LlmPrefs.CUSTOM_MIX, R.string.vb_llm_custom_mix, R.string.vb_llm_custom_mix_summary,
            "model language llm advanced mixture weights custom own n-gram ngram balance correction autocorrect tuning", VbScreen.MODEL),
        VbEntry(LlmPrefs.CUSTOM_MIX_NGRAM, R.string.vb_llm_mix_ngram, null,
            "model language llm advanced mixture weights custom own ngram number tuning", VbScreen.MODEL),
        VbEntry(LlmPrefs.CUSTOM_MIX_MODEL, R.string.vb_llm_mix_model, null,
            "model language llm advanced mixture weights custom own number tuning", VbScreen.MODEL),
        VbEntry(LlmPrefs.CUSTOM_MIX_MARGIN, R.string.vb_llm_mix_margin, R.string.vb_llm_mix_margin_summary,
            "model language llm advanced mixture custom own replacement margin threshold lead number tuning", VbScreen.MODEL),
        VbEntry("vb_llm_mix_reset", R.string.vb_llm_mix_reset, R.string.vb_llm_mix_reset_summary,
            "model language llm advanced mixture weights custom catalog default undo", VbScreen.MODEL),
        VbEntry(LlmPrefs.COMPARE, R.string.vb_llm_compare, R.string.vb_llm_compare_summary,
            "model language llm comparison compare second two models shadow background memory battery", VbScreen.DEVELOPER),
        VbEntry("vb_llm_cmp_import", R.string.vb_llm_cmp_import, R.string.vb_llm_cmp_import_summary,
            "model language llm comparison compare second gguf file import load add", VbScreen.DEVELOPER),
        VbEntry("vb_llm_cmp_remove", R.string.vb_llm_cmp_remove, null,
            "model language llm comparison compare second gguf delete erase", VbScreen.DEVELOPER),
        VbEntry("vb_llm_cmp_swap", R.string.vb_llm_cmp_swap, R.string.vb_llm_cmp_swap_summary,
            "model language llm comparison compare second swap switch exchange main roles", VbScreen.DEVELOPER),
    )

    // ---- toolbar keys: Vibeboard's keys (and HeliBoard's) are used by ADDING their key to the toolbar, so the search finds them by name and opens the toolbar keys list ----

    /** the toolbar keys a person can add: not the ones the strip pins by a setting of its own (those have an entry of that setting) and not the internal ones */
    private val addableToolbarKeys: List<ToolbarKey> = ToolbarKey.values().filter {
        it != ToolbarKey.BACKGROUND_GATHERING && it != ToolbarKey.CLOSE_HISTORY && !it.isVibeboardPinned
    }

    /** the key of the search result of a toolbar key */
    fun toolbarKeyKey(key: ToolbarKey) = "vb_toolbar_key_" + key.name.lowercase()

    /** the keys of all toolbar key results (their screen is the Toolbar screen, see SettingsContainer) */
    fun toolbarKeyKeys(): List<String> = addableToolbarKeys.map(::toolbarKeyKey)

    /** what each toolbar key does, in everyday words (the name of the key is found anyway) */
    private val toolbarKeyWords: Map<ToolbarKey, String> = mapOf(
        ToolbarKey.FIX_MESSAGE to "fix message whole text proofread check correct typos mistakes field context",
        ToolbarKey.FORCE_AUTOCORRECT to "force autocorrect autocorrection correct fields that do not correct password search until the keyboard closes",
        ToolbarKey.CLIPBOARD to "clipboard history copied paste",
        ToolbarKey.EMOJI to "emoji search smileys emoticons",
        ToolbarKey.AUTOCORRECT to "autocorrect auto correction turn off on switch",
        ToolbarKey.INCOGNITO to "incognito private mode no learning",
        ToolbarKey.VOICE to "voice input microphone dictation speech",
        ToolbarKey.NUMPAD to "numpad number pad digits numbers",
        ToolbarKey.DPAD to "dpad arrows cursor keys directions",
        ToolbarKey.ONE_HANDED to "one handed mode thumb small keyboard side",
        ToolbarKey.FLOATING to "floating keyboard move window",
        ToolbarKey.SPLIT to "split keyboard two halves tablet",
        ToolbarKey.SETTINGS to "settings open preferences",
        ToolbarKey.SELECT_ALL to "select all text",
        ToolbarKey.SELECT_WORD to "select word text",
        ToolbarKey.UNDO to "undo revert typing", ToolbarKey.REDO to "redo again typing",
        ToolbarKey.COPY to "copy text clipboard", ToolbarKey.CUT to "cut text clipboard", ToolbarKey.PASTE to "paste text clipboard",
        ToolbarKey.CLEAR_CLIPBOARD to "clear clipboard delete history",
    )

    /** the search results of the toolbar keys: found by the key's name or what it does; a tap opens the toolbar keys list (its row "Select toolbar keys" is highlighted), where the key is switched on */
    fun createToolbarKeySettings(context: Context): List<Setting> {
        val list = context.getString(R.string.toolbar_keys)
        return addableToolbarKeys.mapNotNull { key ->
            val id = context.resources.getIdentifier(key.name.lowercase(), "string", context.packageName)
            if (id == 0) return@mapNotNull null
            val keywords = "toolbar key button add pin icon strip " + toolbarKeyWords[key].orEmpty()
            Setting(context, toolbarKeyKey(key), id, null, keywords, jumpTitle = list,
                descriptionText = context.getString(R.string.vb_toolbar_key_hint, context.getString(id))) { setting ->
                val closeSearch = LocalCloseSearch.current
                Preference(
                    name = setting.title,
                    description = setting.description,
                    onClick = {
                        closeSearch()
                        SettingsDestination.navigateTo(SettingsDestination.Toolbar, jumpTo = setting.jumpTarget)
                    },
                )
            }
        }
    }

    /**
     * Words a newcomer would type for rows that HeliBoard's screens create (the row is found by them as well as by its title), by preference key: what the setting does in
     * everyday words, and what it is called elsewhere. [helium314.keyboard.settings.Setting] adds them to the words of the row.
     */
    val newcomerWords: Map<String, String> = mapOf(
        VbTypingSettings.PREF_SWIPE_START_MS to "slider milliseconds ms delay time long press popup swipe typing allowance off",
        VbTypingSettings.PREF_SWIPE_START_DISTANCE to "how far slider distance threshold move finger swipe typing gesture begins key widths sensitivity",
        Settings.PREF_AUTO_CORRECTION to "turn off corrections stop correcting disable autocorrect",
        VbTypingSettings.PREF_DECODER_CORRECTS to "turn off corrections stop correcting disable smarter",
        Settings.PREF_SHOW_EMOJI_KEY to "emoji emoticons smileys smiley key button",
        Settings.PREF_THEME_COLORS to "theme dark mode light mode appearance day colors",
        Settings.PREF_THEME_COLORS_NIGHT to "theme dark mode light mode appearance night colors",
        Settings.PREF_THEME_DAY_NIGHT to "theme dark mode light mode follow the system appearance",
    )

    /**
     * Settings that are created with HeliBoard's screens (createCorrectionSettings) and shown IN PLACE on one of Vibeboard's hand-built screens: the screen shows them
     * through [hostedOn] (it takes the list from here), and the settings search derives their route from the screen's row list ([rowsOf]), so there is nothing else to keep.
     */
    private val hosted: Map<VbScreen, List<String>> = mapOf(
        VbScreen.DEVELOPER to listOf(VbTypingSettings.PREF_CORRECT_IN_OVERRIDDEN),
    )

    /** the keys of the settings that [screen] shows in place (see [hosted]) */
    fun hostedOn(screen: VbScreen): List<String> = hosted[screen].orEmpty()

    /**
     * The rows of one of Vibeboard's hand-built screens, all of them, in every state: its entries (the screen's own entry is the result that opens the screen, not a row of it)
     * and the settings it hosts. The settings search derives the route of every one of them from this list. (The row list of the Swipe typing screen is [swipeTypingItems]: that
     * screen is built from a list.)
     */
    fun rowsOf(screen: VbScreen, context: Context): List<Any> =
        entries.filter { it.screen == screen && it.key != screen.entryKey }.map { it.key } + hostedOn(screen) +
            (if (screen == VbScreen.POPUPS) popupHintRows(context) else emptyList()) // the hint switches that the Long-press menus screen hosts

    /** the entries as search results: a result shows where the setting is and opens that screen */
    fun createSettings(context: Context): List<Setting> = entries.map { entry ->
        Setting(context, entry.key, entry.title, entry.summary, entry.keywords) { setting ->
            val target = entry.opens ?: entry.screen
            val closeSearch = LocalCloseSearch.current
            val where = if (entry.key == entry.screen.entryKey) null else stringResource(entry.screen.title)
            Preference(
                name = setting.title,
                description = listOfNotNull(where, setting.description).joinToString("\n").ifEmpty { null },
                onClick = {
                    closeSearch()
                    SettingsDestination.navigateTo(target.route, jumpTo = if (entry.opens != null || entry.key == entry.screen.entryKey) null else setting.title)
                },
            )
        }
    }
}
