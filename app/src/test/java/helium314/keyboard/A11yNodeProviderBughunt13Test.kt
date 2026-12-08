// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import helium314.keyboard.accessibility.KeyboardAccessibilityDelegate
import helium314.keyboard.keyboard.KeyDetector
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardId
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.keyboard.KeyboardView
import helium314.keyboard.keyboard.internal.KeyboardBuilder
import helium314.keyboard.keyboard.internal.KeyboardParams
import helium314.keyboard.keyboard.internal.UniqueKeysCache
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputMethodSubtype
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Bug hunt 13 (accessibility): the node provider that tells TalkBack, Switch Access and Voice Access where each key is. The delegate built a NEW provider on every
 * request and never kept it, so the provider forgot where the keyboard view is on the screen (every key reported screen bounds relative to the view: a key at
 * y 1700 reported at y 155, seen on an emulator) and forgot which key is focused or hovered.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class A11yNodeProviderBughunt13Test {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private fun subtype(locale: String = "en_US"): InputMethodSubtype {
        val xml = File("src/main/res/xml/method.xml").readText()
        val block = xml.substringAfter("android:imeSubtypeLocale=\"$locale\"").substringBefore("/>")
        val extra = Regex("android:imeSubtypeExtraValue=\"([^\"]*)\"").find(block)!!.groupValues[1]
        return InputMethodSubtype.InputMethodSubtypeBuilder().setSubtypeLocale(locale).setLanguageTag(locale.replace('_', '-'))
            .setSubtypeMode("keyboard").setSubtypeExtraValue(extra).build()
    }

    private fun buildKeyboard(): Keyboard {
        val layoutParams = KeyboardLayoutSet.Params()
        fun set(name: String, value: Any) = KeyboardLayoutSet.Params::class.java.getDeclaredField(name).apply { isAccessible = true }.set(layoutParams, value)
        set("editorInfo", EditorInfo()); set("mode", KeyboardMode.TEXT); set("subtype", RichInputMethodSubtype.get(subtype()))
        set("keyboardWidth", 1080); set("keyboardHeight", 737); set("settingsValues", Settings.getValues())
        val builder = KeyboardBuilder(latinIME, KeyboardParams(UniqueKeysCache.NO_CACHE))
        builder.load(KeyboardId(KeyboardElement.ALPHABET, layoutParams))
        return builder.build()
    }

    @Test fun theProviderIsKeptAndKeysReportTheirPlaceOnTheScreen() {
        val kb = buildKeyboard()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = KeyboardView(latinIME, null)
        view.setKeyboard(kb)
        val delegate = KeyboardAccessibilityDelegate(view, KeyDetector().also { it.setKeyboard(kb, 0f, 0f) })
        delegate.keyboard = kb
        val frame = FrameLayout(activity)
        frame.addView(view, FrameLayout.LayoutParams(1080, 737).apply { topMargin = 0 })
        activity.setContentView(frame, ViewGroup.LayoutParams(1080, 2000))
        fun layout() { frame.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY)); frame.layout(0, 0, 1080, 2000) }
        layout()

        val provider = delegate.getAccessibilityNodeProvider(view)
        assertSame(provider, delegate.getAccessibilityNodeProvider(view), "every request got a new provider, which forgets what the last one knew")
        provider.createAccessibilityNodeInfo(View.NO_ID) // the root: the system asks for it first, while the keyboard is still at the top

        // the keyboard view moves down (it is shown at the bottom of the window), the root is not asked for again
        (view.layoutParams as FrameLayout.LayoutParams).topMargin = 1200
        view.requestLayout(); layout()
        val onScreen = IntArray(2); view.getLocationOnScreen(onScreen)
        assertEquals(1200, onScreen[1], "the view's place on the screen")

        val index = kb.sortedKeys.indexOfFirst { !it.isSpacer && it.hitBox.top > 0 }
        val key = kb.sortedKeys[index]
        val info = delegate.getAccessibilityNodeProvider(view).createAccessibilityNodeInfo(index)!!
        val bounds = android.graphics.Rect(); info.getBoundsInScreen(bounds)
        assertEquals(key.hitBox.top + 1200, bounds.top, "screen bounds of the key, not bounds in the view")
        assertTrue(bounds.top >= 1200)
    }
}
