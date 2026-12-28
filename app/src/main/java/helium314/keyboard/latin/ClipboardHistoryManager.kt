// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import android.os.Build
import android.view.MotionEvent
import dev.vibeboard.strip.PasteStrip
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.isValidNumber
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ClipboardHistoryManager(
        private val latinIME: LatinIME
) : ClipboardManager.OnPrimaryClipChangedListener {

    private lateinit var clipboardManager: ClipboardManager
    private var clipboardSuggestionView: View? = null
    private var clipboardDao: ClipboardDao? = null
    private var tempPrimaryClip = false

    fun onCreate() {
        clipboardManager = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(this)
        clipboardDao = ClipboardDao.getInstance(latinIME)
        if (latinIME.mSettings.current.mClipboardHistoryEnabled)
            fetchPrimaryClip(atStart = true)
    }

    fun onDestroy() {
        clipboardManager.removePrimaryClipChangedListener(this)
    }

    override fun onPrimaryClipChanged() {
        vbOnCopy() // vibeboard
        // Make sure we read clipboard content only if history settings is set
        if (latinIME.mSettings.current.mClipboardHistoryEnabled) {
            fetchPrimaryClip(atStart = false)
            dontShowCurrentSuggestion = false
        } else vbMarkPrivateClip() // vibeboard: a clip copied in a private field stays unrecorded even if the history is switched on later
    }

    // vibeboard: a clip that was first seen while a private field (password, no personalized learning, incognito) was in use is never recorded later. The keyboard
    // reads the clip that is already on the clipboard when it starts (a restart, or the incognito switch turned off), and then no field is in view; so the clip's
    // time stamp (the number Android gives it when it is copied: no text, no hash of the text) is kept in a preference when it is seen in a private field, and a
    // clip with that stamp is not recorded (PrivateClipMark).
    private fun vbClipStamp(description: ClipDescription?): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) (description?.timestamp ?: 0L) else 0L

    private fun vbKeepPrivateStamp(stamp: Long?) {
        if (stamp == null) return
        val p = latinIME.prefs()
        if (p.getLong(dev.vibeboard.personal.PrivateClipMark.PREF, 0L) != stamp) p.edit().putLong(dev.vibeboard.personal.PrivateClipMark.PREF, stamp).apply()
    }

    /** a copy while the history is off: only the field and the clip's description are looked at, never its content */
    private fun vbMarkPrivateClip() {
        if (dev.vibeboard.personal.ClipRule.mayRecord(latinIME.mSettings.current, null)) return
        val description = try { clipboardManager.primaryClipDescription } catch (e: Exception) { null }
        vbKeepPrivateStamp(dev.vibeboard.personal.PrivateClipMark.toKeep(false, vbClipStamp(description)))
    }

    // todo for later
    //  setting whether to store sensitive clip data?
    //  care about other clip items than first?
    private fun fetchPrimaryClip(atStart: Boolean) {
        if (tempPrimaryClip) return // avoid updating history
        val clipData = clipboardManager.primaryClip ?: return
        if (clipData.itemCount == 0) return
        val clipItem = clipData.getItemAt(0) ?: return
        val description = clipData.description ?: return
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        // vibeboard: nothing is kept from private fields (see ClipRule); the clip is still in the system clipboard and can be pasted
        val stamp = vbClipStamp(description)
        // vibeboard: "Ignore the sensitive mark": the app on screen when it was copied, asked only for a clip marked as sensitive with the switch on (ForegroundApp: needs "Usage access")
        val sensitive = ClipboardManagerCompat.getClipSensitivity(description)
        val source by lazy(LazyThreadSafetyMode.NONE) { dev.vibeboard.personal.ForegroundApp.at(latinIME) }
        val onlyMove = !dev.vibeboard.personal.ClipRule.mayRecord(latinIME.mSettings.current, sensitive) { source }
        if (onlyMove) {
            vbKeepPrivateStamp(dev.vibeboard.personal.PrivateClipMark.toKeep(false, stamp))
            // vibeboard: a copy in an incognito field of something the history has already moves it to the top; nothing is added (ClipRule.mayMove)
            if (atStart || !dev.vibeboard.personal.ClipRule.mayMove(latinIME.mSettings.current, sensitive) { source }) return
        }
        // vibeboard: nor a clip that was first seen in a private field, when it is read again at the start of the keyboard
        else if (!dev.vibeboard.personal.PrivateClipMark.mayRecord(stamp, latinIME.prefs().getLong(dev.vibeboard.personal.PrivateClipMark.PREF, 0L), atStart)) return

        if (description.hasMimeType("text/*")) {
            val content = clipItem.coerceToText(latinIME)
            if (TextUtils.isEmpty(content)) return
            clipboardDao?.addClip(timeStamp, false, content.toString(), onlyMove)
        } else if (maySaveFromUri(clipItem.uri, latinIME)) {
            clipboardDao?.addClipUri(timeStamp, false, clipItem.uri, description, latinIME, onlyMove)
        }
    }

    fun getPrimaryClipIfText(): String? {
        if (tempPrimaryClip) return null // avoid updating history
        val clipData = clipboardManager.primaryClip ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        return if (clipData.description?.hasMimeType("text/*") == true)
            clipItem.coerceToText(latinIME).toString().takeIf { it.isNotEmpty() }
        else null
    }

    // fallback method because in some apps there is no supported mime type and commitContend does nothing,
    // but KeyEvent.KEYCODE_PASTE for pasting from primary clip works fine
    // (actually we do change the primary clip, but (try to) revert immediately)
    fun pasteWithoutChangingClips(content: InputContentInfoCompat) {
        Log.d(TAG, "trying fallback pasting with system clipboard")
        val primaryClip = clipboardManager.primaryClip
        val tempClip = ClipData(content.description, ClipData.Item(content.contentUri))
        tempPrimaryClip = true
        clipboardManager.setPrimaryClip(tempClip)
        latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
            Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        tempPrimaryClip = false
        if (primaryClip == null)
            return
        // we need to wait a little before switching back to the original primary clip
        // a. it can happen that we switch back before the pasting has started, in that case we only past the primary clip
        // b. if we switch while the clip is pasted, it might crash the app (tested with joplin and logseq)
        // todo: replacing the current primary clip is far from ideal, try finding a different way
        GlobalScope.launch {
            delay(500)
            try {
                clipboardManager.setPrimaryClip(primaryClip)
            } catch (e: Exception) {
                Log.i(TAG, "could not go back to old primary clip", e)
                // happens wen the clip was a file
                // try to find it in out clipboard entries
                val clip = clipboardDao?.getAll()?.firstOrNull { it.timeStamp == ClipboardManagerCompat.getClipTimestamp(primaryClip) }
                if (clip?.filename != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription(clip.text, clip.mimeTypes?.toTypedArray()),
                        ClipData.Item(clip.getContentUri(latinIME))
                    ))
                else if (clip != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription("", arrayOf("text/*")),
                        ClipData.Item(clip.text)
                    ))
            }
        }
    }

    fun toggleClipPinned(id: Long) {
        clipboardDao?.togglePinned(id)
    }

    fun clearHistory() {
        clipboardDao?.clearNonPinned()
        ClipboardManagerCompat.clearPrimaryClip(clipboardManager)
        removeClipboardSuggestion()
    }

    fun canRemove(index: Int) = clipboardDao?.isPinned(index) == false

    fun removeEntry(index: Int) {
        if (canRemove(index))
            clipboardDao?.deleteClipAt(index)
    }

    fun sortHistoryEntries() {
        clipboardDao?.sort()
    }

    // We do not want to update history while user is visualizing it, so we check retention only
    // when history is about to be shown
    fun prepareClipboardHistory() = clipboardDao?.clearOldClips(true)

    fun getHistorySize() = clipboardDao?.count() ?: 0

    fun getHistoryEntry(position: Int) = clipboardDao?.getAt(position)

    fun getHistoryEntryContent(id: Long) = clipboardDao?.get(id)

    fun setHistoryChangeListener(listener: ClipboardDao.Listener?) {
        clipboardDao?.listener = listener
    }

    private fun isClipSensitive(inputType: Int): Boolean {
        ClipboardManagerCompat.getClipSensitivity(clipboardManager.primaryClip?.description)?.let { return it }
        return InputTypeUtils.isPasswordInputType(inputType)
    }

    fun getClipboardSuggestionView(editorInfo: EditorInfo?, parent: ViewGroup?): View? {
        // maybe no need to create a new view
        // but a cache has to consider a few possible changes, so better don't implement without need
        clipboardSuggestionView = null
        if (vbPasteOn()) return null // vibeboard: the strip's paste chip (vbPasteChip) is the only paste affordance while its setting is on

        // get the content, or return null
        if (!latinIME.mSettings.current.mSuggestClipboardContent) return null
        if (dontShowCurrentSuggestion) return null
        if (parent == null) return null
        val clipData = clipboardManager.primaryClip ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        val hasText = clipData.description?.hasMimeType("text/*") == true
        val hasImage = clipData.description?.hasMimeType("image/*") == true && clipItem.uri != null
        if (!hasText && !hasImage) return null
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        if (System.currentTimeMillis() - timeStamp > RECENT_TIME_MILLIS) return null
        val content = clipItem.coerceToText(latinIME)

        // create the view
        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(latinIME), parent, false)
        val textView = binding.clipboardSuggestionText
        val clipIcon = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())
        clipIcon?.setBounds(0, 0, textView.lineHeight, textView.lineHeight) // scale the icon to the text
        textView.setCompoundDrawablesRelative(clipIcon, null, null, null)
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL
        if (hasText) {
            if (TextUtils.isEmpty(content)) return null
            if (InputTypeUtils.isNumberInputType(inputType) && !content.isValidNumber()) return null
            val shortenedContent = content.take(200) // for display only
            KeyboardTypeface.applyToTextView(textView)
            textView.text = (if (isClipSensitive(inputType)) "*".repeat(shortenedContent.length) else shortenedContent)
        }
        val onClickListener = View.OnClickListener {
            dontShowCurrentSuggestion = true
            if (hasText) latinIME.onTextInput(content.toString())
            else latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
                Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            binding.root.isGone = true
        }
        textView.setOnClickListener(onClickListener)

        if (hasImage) {
            if (InputTypeUtils.isNumberInputType(inputType)) return null
            val imageView = binding.clipboardSuggestionImage
            imageView.isVisible = true
            try {
                imageView.setImageURI(clipItem.uri)
            } catch (e: Exception) {
                Log.w(TAG, "error setting clipboard image", e) // happens with SecurityException: Permission Denial
                return null
            }
            imageView.setOnClickListener(onClickListener)
        }

        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        // don't, because this makes the button harder to hit (but the size is nice)
        // closeButton.layoutParams.width = textView.lineHeight // scale the icon to the text
        // closeButton.layoutParams.height = textView.lineHeight
        // just shrink the image a little, but don't change button size
        closeButton.scaleX = 0.8f
        closeButton.scaleY = 0.8f
        closeButton.setOnClickListener { removeClipboardSuggestion() }

        val colors = latinIME.mSettings.current.mColors
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        clipIcon?.let { colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON) }
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)

        clipboardSuggestionView = binding.root
        return clipboardSuggestionView
    }

    // vibeboard: the paste chip of the suggestion strip (setting vb_strip_paste; the rule, the events and their documentation are in dev.vibeboard.strip.PasteStrip
    // and PasteOffer). With the setting on, HeliBoard's own chip above is never built, so the strip never offers two pastes; LatinIME.vbApplyPasteChip puts this
    // one in the third slot. The clip is identified by its timestamp; nothing of its content is stored (the number of the last ended offer is the only thing kept).
    private var vbChangedAt = 1L // when the clipboard last changed in this process: the clip's identity where Android gives no timestamp
    private var vbEndedLoaded = false
    private var vbKeepNow = false // "Keep the paste suggestion until used or dismissed" applies to the clip last read (on, and Android says it is not sensitive)

    /** the field the keyboard serves allows the long-lived offer: not a password, incognito or no-learning field (the ordinary offer is shown in every field, as before) */
    private fun vbFieldOk(): Boolean {
        val sv = latinIME.mSettings.current
        return PasteStrip.fieldAllowed(sv.mInputAttributes.mIsPasswordField, sv.mIncognitoModeEnabled, sv.mInputAttributes.mNoLearning)
    }

    fun vbKeepActive(): Boolean = vbKeepNow && vbFieldOk()

    fun vbPasteOn(): Boolean = latinIME.prefs().getBoolean(PasteStrip.PREF, PasteStrip.DEFAULT)

    private fun vbStamp(clipData: ClipData): Long {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val t = clipData.description?.timestamp ?: 0L
            if (t > 0) return t
        }
        return vbChangedAt
    }

    /** reads the clipboard and lets the offer see which clip is on it (a different timestamp = a new copy = a new offer) */
    private fun vbSync(): ClipData? {
        if (!vbEndedLoaded) { vbEndedLoaded = true; PasteStrip.offer.endedStamp = latinIME.prefs().getLong(PasteStrip.PREF_ENDED, 0L) }
        val clipData = try { clipboardManager.primaryClip } catch (e: Exception) { null } ?: return null
        PasteStrip.offer.sync(vbStamp(clipData))
        vbKeepNow = PasteStrip.keeps(latinIME.prefs().getBoolean(PasteStrip.PREF_KEEP, PasteStrip.DEFAULT_KEEP), ClipboardManagerCompat.getClipSensitivity(clipData.description), vbFieldOk())
        return clipData
    }

    private fun vbSaveEnded() { latinIME.prefs().edit().putLong(PasteStrip.PREF_ENDED, PasteStrip.offer.endedStamp).apply() }

    /** a field opened or restarted: typing is counted from here */
    fun vbFieldStart(restarting: Boolean) {
        clipboardDao?.clearOldClips(true); PasteStrip.offer.onFieldStart()
        // the keep timeout is looked at only here, when the keyboard opens: a chip on screen at expiry stays until the keyboard closes
        if (restarting || !vbPasteOn() || !latinIME.prefs().getBoolean(PasteStrip.PREF_KEEP, PasteStrip.DEFAULT_KEEP)) return
        val clip = vbSync() ?: return
        val minutes = latinIME.prefs().getInt(PasteStrip.PREF_KEEP_MINUTES, PasteStrip.DEFAULT_KEEP_MINUTES)
        if (PasteStrip.onOpen(PasteStrip.offer, vbKeepActive(), minutes, vbStamp(clip), System.currentTimeMillis(), false)) vbSaveEnded()
    } // vibeboard: the retention time is applied at every start of a field

    /** a character was typed ([chipVisible]: the chip is on screen, which makes it the user's choice not to paste) */
    fun vbTyped(chipVisible: Boolean) {
        val wasLive = PasteStrip.offer.live
        PasteStrip.offer.onTyped(chipVisible, vbKeepActive())
        if (wasLive && !PasteStrip.offer.live) { vbSaveEnded(); dev.vibeboard.collect.VbCollect.countOnly("strip.paste.typed_instead") }
    }

    /** the keyboard pasted the clipboard (its paste key, the toolbar's, the chip's) */
    fun vbPasted() {
        if (!vbPasteOn()) return
        vbSync()
        if (PasteStrip.offer.live) { PasteStrip.offer.onPasted(); vbSaveEnded() }
    }

    /** text was entered as a block (a pick from the clipboard history, the chip): when it is the clip's text, the clip was pasted */
    fun vbTextPasted(text: CharSequence?) {
        if (text.isNullOrEmpty() || !PasteStrip.offer.live || !vbPasteOn()) return
        val clip = vbSync() ?: return
        if (PasteStrip.offer.live && clip.itemCount > 0 && clip.getItemAt(0)?.coerceToText(latinIME)?.toString() == text.toString()) {
            PasteStrip.offer.onPasted(); vbSaveEnded()
        }
    }

    private fun vbDismiss() {
        if (PasteStrip.offer.live) { PasteStrip.offer.onDismissed(); vbSaveEnded() }
        dev.vibeboard.collect.VbCollect.countOnly("strip.paste.dismissed")
        latinIME.setNeutralSuggestionStrip()
        latinIME.mHandler.postResumeSuggestions(false)
    }

    /** a copy (first thing in onPrimaryClipChanged) */
    private fun vbOnCopy() {
        vbChangedAt = System.currentTimeMillis()
        if (vbPasteOn()) latinIME.vbClipChanged()
    }

    /** [blocked]: a word is being composed or text is selected (no chip then) */
    fun vbPasteChip(editorInfo: EditorInfo?, blocked: Boolean, parent: ViewGroup?): View? {
        if (parent == null || blocked || !vbPasteOn()) return null
        val inputType = editorInfo?.inputType ?: InputType.TYPE_NULL
        if (InputTypeUtils.isPasswordInputType(inputType)) return null
        val clipData = vbSync() ?: return null
        val keep = vbKeepActive()
        if (!PasteStrip.offer.visible(keep) || clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        val description = clipData.description
        val hasText = description?.hasMimeType("text/*") == true
        val hasImage = !hasText && description?.hasMimeType("image/*") == true && clipItem.uri != null
        val content: CharSequence = if (hasText) clipItem.coerceToText(latinIME) ?: "" else ""
        val inputs = PasteStrip.Inputs(
            on = true, passwordField = false, offerVisible = true, clipHasText = hasText, clipHasImage = hasImage, clipTextBlank = content.isBlank(),
            numberField = InputTypeUtils.isNumberInputType(inputType), clipIsNumber = hasText && content.isValidNumber(), composing = false, hasSelection = false,
        )
        if (!PasteStrip.show(inputs)) return null
        val sensitive = ClipboardManagerCompat.getClipSensitivity(description) == true

        val binding = ClipboardSuggestionBinding.inflate(LayoutInflater.from(latinIME), parent, false)
        val textView = binding.clipboardSuggestionText
        val clipIcon = KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.PASTE.name.lowercase())
        clipIcon?.setBounds(0, 0, textView.lineHeight, textView.lineHeight)
        textView.setCompoundDrawablesRelative(clipIcon, null, null, null)
        KeyboardTypeface.applyToTextView(textView)
        textView.text = if (hasText) PasteStrip.preview(content, sensitive) else latinIME.getString(R.string.vb_strip_paste_image)
        // TalkBack: the chip is ONE stop that says what it does ("Paste: text"; the text is not read twice; a sensitive clip is not read out as dots)
        binding.root.contentDescription = PasteStrip.spoken(latinIME, textView.text, sensitive && hasText)
        textView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val closeButton = binding.clipboardSuggestionClose
        closeButton.setImageDrawable(KeyboardIconsSet.instance.getIconDrawable(ToolbarKey.CLOSE_HISTORY.name.lowercase()))
        // the close x is always on the chip (every clip, kept or not): it dismisses the offer; PasteChipLayout reserves its width, the text gives way
        closeButton.setOnClickListener { vbDismiss() }
        binding.root.setPaddingRelative(0, 0, 0, 0)
        val onClick = View.OnClickListener {
            PasteStrip.offer.onPasted(); vbSaveEnded() // first: the paste below must not be seen as a second event
            if (hasText) latinIME.onTextInput(content.toString())
            else latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS)
            dev.vibeboard.collect.VbCollect.countOnly("strip.paste.pasted")
            binding.root.isGone = true
        }
        val slop = 48 * latinIME.resources.displayMetrics.density
        var downX = 0f; var downY = 0f
        val onTouch = View.OnTouchListener { _, e -> // a horizontal swipe dismisses the clip
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; false }
                MotionEvent.ACTION_UP ->
                    if (Math.abs(e.rawX - downX) > slop && Math.abs(e.rawX - downX) > 2 * Math.abs(e.rawY - downY)) { vbDismiss(); true } else false
                else -> false
            }
        }
        val onLongClick = View.OnLongClickListener { vbDismiss(); true } // a long press does too
        for (v in listOf<View>(binding.root, textView)) { v.setOnClickListener(onClick); v.setOnLongClickListener(onLongClick); v.setOnTouchListener(onTouch) }

        val colors = latinIME.mSettings.current.mColors
        textView.setTextColor(colors.get(ColorType.KEY_TEXT))
        clipIcon?.let { colors.setColor(it, ColorType.CLIPBOARD_SUGGESTION_ICON) }
        colors.setColor(closeButton, ColorType.REMOVE_SUGGESTION_ICON)
        colors.setBackground(binding.root, ColorType.CLIPBOARD_SUGGESTION_BACKGROUND)
        return binding.root
    }

    private fun removeClipboardSuggestion() {
        dontShowCurrentSuggestion = true
        val csv = clipboardSuggestionView ?: return
        if (csv.parent != null && !csv.isGone) {
            // clipboard view is shown ->
            latinIME.setNeutralSuggestionStrip()
            latinIME.mHandler.postResumeSuggestions(false)
        }
        csv.isGone = true
    }

    companion object {
        private val TAG = "ClipboardHistoryManager"

        // avoid showing the current suggestion because it has been dismissed or pasted
        private var dontShowCurrentSuggestion: Boolean = false

        const val RECENT_TIME_MILLIS = 3 * 60 * 1000L // 3 minutes (for clipboard suggestions)

        private fun maySaveFromUri(uri: Uri?, context: Context): Boolean {
            val maxSize = context.prefs().getInt(Settings.PREF_CLIPBOARD_FILES_SIZE_LIMIT, Defaults.PREF_CLIPBOARD_FILES_SIZE_LIMIT)
            val saveUriData = context.prefs().getBoolean(Settings.PREF_CLIPBOARD_USE_FILES, Defaults.PREF_CLIPBOARD_USE_FILES)
            if (uri == null || !saveUriData) return false
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null).use {
                    if (it?.moveToFirst() != true) return false
                    val size = it.getLong(0)
                    return size <= maxSize * 1000000 // maxSize is megabytes
                }
            } catch (e: Exception) {
                Log.w(TAG, "error checking clip size", e) // happens with SecurityException: Permission Denial
                return false
            }
        }
    }
}
