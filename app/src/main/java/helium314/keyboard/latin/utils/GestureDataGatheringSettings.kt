// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.utils

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.latin.common.Constants.Separators
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.util.SortedSet

// Upstream's gesture data gathering is permanently off in Vibeboard (see AVAILABLE). What is left of it is non-UI code that the input logic still
// calls; its screens, dialogs, toasts and strings were removed.

object GestureDataGatheringSettings {
    private const val PREF_WORD_EXCLUSIONS = "gesture_data_word_exclusions"
    private const val PREF_APP_EXCLUSIONS = "gesture_data_app_exclusions"
    private const val PREF_APP_EXCLUSIONS_INCLUDE_BY_DEFAULT = "gesture_data_app_exclusions_ignore_by_default"
    private const val PREF_DELETED_ACTIVE = "gesture_data_deleted_active_words"
    private const val PREF_DELETED_BACKGROUND = "gesture_data_deleted_background_words"
    private const val PREF_BACKGROUND_NOTIFY_COUNT = "gesture_data_background_notify_count"
    const val PREF_BACKGROUND_GATHERING_ENABLED = "gesture_data_background_gathering_enabled"
    private const val PREF_BACKGROUND_MANUAL_SAVE = "gesture_data_background_gathering_manual_save"
    const val PREF_BACKGROUND_DISABLED_BEFORE_TIME_MILLIS = "gesture_data_background_gathering_disabled_before"
    private const val PREF_END_NOTIFICATION_LAST_SHOWN = "gesture_data_end_notification_shown"
    private const val PREF_SHOW_PROMOTION_DIALOG_NEXT = "gesture_data_show_promotion_dialog_next_time"
    private const val PREF_SHOW_REMINDER_DIALOG_NEXT = "gesture_data_show_reminder_dialog_next_time"


    /**
     * Vibeboard: upstream's gesture data gathering (it stores swiped words with their traces and offers to share them with upstream) is
     * switched off for good in this fork. With this false: no settings entry or reminder, no recording (background or active mode, whatever
     * an old preference says), no database access (GestureDataDao.getInstance is null), and the toolbar keys do nothing and are hidden.
     * The upstream logic stays so that merges stay small; its screens and strings are gone; the table is dropped from the database on upgrade (Database).
     */
    const val AVAILABLE = false

    fun isInActiveGatheringMode(editorInfo: EditorInfo) =
        AVAILABLE && dictTestImeOption == editorInfo.privateImeOptions && gestureDataActiveFacilitator != null

    fun isBackgroundGatheringEnabled(prefs: SharedPreferences): Boolean {
        if (!AVAILABLE) return false
        if (!prefs.getBoolean(PREF_BACKGROUND_GATHERING_ENABLED, false)) return false
        val disabledBefore = prefs.getLong(PREF_BACKGROUND_DISABLED_BEFORE_TIME_MILLIS, 0L)
        if (disabledBefore > SystemClock.elapsedRealtime() + 5 * 60 * 1000L) {
            // elapsedRealtime decreased -> phone was rebooted -> reset
            prefs.edit { remove(PREF_BACKGROUND_DISABLED_BEFORE_TIME_MILLIS) }
            return true
        }
        return SystemClock.elapsedRealtime() > disabledBefore
    }

    fun setBackgroundGatheringEnabled(prefs: SharedPreferences, enabled: Boolean) = prefs.edit {
        if (!AVAILABLE) return@edit
        putBoolean(PREF_BACKGROUND_GATHERING_ENABLED, enabled)
        remove(PREF_BACKGROUND_DISABLED_BEFORE_TIME_MILLIS)
    }

    fun tempDisableBackgroundGathering(prefs: SharedPreferences) {
        // disable for 5 min
        prefs.edit { putLong(PREF_BACKGROUND_DISABLED_BEFORE_TIME_MILLIS, SystemClock.elapsedRealtime() + 5 * 60 * 1000L) }
    }

    fun String.filterBackgroundGatheringToolbarKeys(prefs: SharedPreferences) = split(Separators.ENTRY).filter {
        if (hasBackgroundGatheringPref(prefs)) true
        // only show keys if background gathering was enabled at some point
        else ToolbarKey.BACKGROUND_GATHERING.name !in it
    }.joinToString(Separators.ENTRY)

    fun hasBackgroundGatheringPref(prefs: SharedPreferences) = AVAILABLE && prefs.contains(PREF_BACKGROUND_GATHERING_ENABLED)

    fun addWordExclusion(context: Context, exclusion: String) {
        setWordExclusions(context, getWordExclusions(context) + exclusion)
    }

    fun setWordExclusions(context: Context, list: Collection<String>) {
        excludedWords = null
        val json = Json.encodeToString(list)
        context.prefs().edit { putString(PREF_WORD_EXCLUSIONS, json) }
        GlobalScope.launch { GestureDataDao.getInstance(context)?.deleteBackgroundWords(list) }
    }

    fun getWordExclusions(context: Context): Set<String> {
        excludedWords?.let { return it }
        val json = context.prefs().getString(PREF_WORD_EXCLUSIONS, "[]") ?: "[]"
        excludedWords = if (json.isEmpty()) sortedSetOf()
        else Json.decodeFromString<List<String?>>(json).toSortedSet(compareBy(String.CASE_INSENSITIVE_ORDER) { it ?: "" })
        return excludedWords!!
    }

    private var excludedWords: SortedSet<String>? = null

    private var excludedApps: Set<String>? = null

    fun setAppExclusions(context: Context, list: Collection<String>) {
        context.prefs().edit { putString(PREF_APP_EXCLUSIONS, list.joinToString(",")) }
        excludedApps = null
    }

    fun getAppExclusions(context: Context): Collection<String> {
        excludedApps?.let { return it }
        val string = context.prefs().getString(PREF_APP_EXCLUSIONS, "") ?: ""
        excludedApps = string.split(",").filterNot { it.isEmpty() }.toHashSet()
        return excludedApps!!
    }

    fun setAppIncludeByDefault(context: Context, value: Boolean) =
        context.prefs().edit { putBoolean(PREF_APP_EXCLUSIONS_INCLUDE_BY_DEFAULT, value) }

    fun getAppIncludeByDefault(context: Context) =
        context.prefs().getBoolean(PREF_APP_EXCLUSIONS_INCLUDE_BY_DEFAULT, false)

    fun isDiscardByDefault(context: Context) =
        context.prefs().getBoolean(PREF_BACKGROUND_MANUAL_SAVE, false)

    fun setDiscardByDefault(context: Context, value: Boolean) =
        context.prefs().edit { putBoolean(PREF_BACKGROUND_MANUAL_SAVE, value) }

    fun isForbiddenForDataGathering(packageName: String?, context: Context): Boolean {
        val exclusions = getAppExclusions(context)
        return if (getAppIncludeByDefault(context)) packageName in exclusions
        else packageName !in exclusions
    }

    fun addExportedActiveDeletionCount(context: Context, count: Int) {
        val oldCount = getExportedActiveDeletionCount(context)
        context.prefs().edit { putInt(PREF_DELETED_ACTIVE, oldCount + count) }
    }

    fun getExportedActiveDeletionCount(context: Context) = context.prefs().getInt(PREF_DELETED_ACTIVE, 0)

    fun addExportedBackgroundDeletionCount(context: Context, count: Int) {
        val oldCount = getExportedBackgroundDeletionCount(context)
        context.prefs().edit { putInt(PREF_DELETED_BACKGROUND, oldCount + count) }
    }

    fun getExportedBackgroundDeletionCount(context: Context) = context.prefs().getInt(PREF_DELETED_BACKGROUND, 0)

    fun onExported(context: Context) {
        val dao = GestureDataDao.getInstance(context) ?: return
        if (dao.count(exported = false, activeMode = false) < context.prefs().getInt(PREF_BACKGROUND_NOTIFY_COUNT, 0))
            context.prefs().edit { remove(PREF_BACKGROUND_NOTIFY_COUNT) } // reset if we exported background data
    }

}
