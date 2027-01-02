// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.testing

import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * THE SHARED STATE OF THE UNIT TESTS, put back before every test (so that a test passes in any order, alone or after any other).
 *
 * Vibeboard keeps its state in singletons (Kotlin objects: the Keep gate, the key priors, the learners, the shadows, the settings caches...), and all
 * tests of one JVM share them. A test that switches something on, closes the gate (a private field) or injects a clock leaves it for the next test, which
 * then fails for no fault of its own: this is how the strict gate failed again and again (KeyVizFieldTest left the Keep gate closed, a Gamma test left a
 * key-prior setting, ...). Two measures, both applied here before every Robolectric test (the [VbTestEnvironmentPlugin] runs it as Robolectric sets the
 * application state up, before the application and the test object exist; [IsolatedState] is the same for a test that does not use Robolectric):
 *
 *  1. every listed singleton's own test reset ("resetForTest" and the few resets that tests call in their set-up),
 *  2. every plain value of every listed singleton (switch, number, text, enum, injected function: `Keep.lateMs`, `KeyPriors.touchTail`,
 *     `DecoderShadow.enabled`, `nowForTest`...) goes back to the value it had when this JVM first met the singleton, that is, in a fresh JVM. Caches
 *     (objects, collections, null references) are left alone: a test that starts from a cold cache is not what is wanted, and the singletons' own resets clear them.
 *
 * A new singleton with state of its own is added to [SINGLETONS]; a new test needs nothing. [TestIsolationGuardTest] fails when a singleton that has a
 * `resetForTest` is missing from the list.
 */
object TestState {
    /** every singleton (Kotlin object) that holds state tests change, by class name; a name that does not exist (renamed, removed) is skipped */
    val SINGLETONS = listOf(
        "dev.vibeboard.collect.Keep", "dev.vibeboard.collect.SaveHub", "dev.vibeboard.collect.VbCollect", "dev.vibeboard.collect.Timing",
        "dev.vibeboard.collect.ModesShadow", "dev.vibeboard.collect.PunctShadow", "dev.vibeboard.collect.MarkShadow", "dev.vibeboard.engine.MarkContext", "dev.vibeboard.collect.VbLearner", "dev.vibeboard.collect.LearnerSeed",
        "dev.vibeboard.collect.Cpu", "dev.vibeboard.collect.TapLedger", "dev.vibeboard.auto.AutoSettings", "dev.vibeboard.collect.NumRowShadow",
        "dev.vibeboard.engine.KeyPriors", "dev.vibeboard.engine.KeyViz", "dev.vibeboard.engine.KeyLabels", "dev.vibeboard.engine.KeyBorders",
        "dev.vibeboard.engine.HitEngine", "dev.vibeboard.engine.SymbolPos", "dev.vibeboard.engine.ModelKeyPriors", "dev.vibeboard.engine.FnKeys",
        "dev.vibeboard.engine.ContextWeight", "dev.vibeboard.engine.TestHook",
        "dev.vibeboard.typing.SepStats", "dev.vibeboard.typing.SchedStat", "dev.vibeboard.typing.PerfHints", "dev.vibeboard.typing.ThreadPrio", "dev.vibeboard.typing.IcStats", "dev.vibeboard.typing.IcReadHelper","dev.vibeboard.typing.EchoStats", "dev.vibeboard.typing.InputDelay",
        "dev.vibeboard.personal.VbPersonal",
        "dev.vibeboard.typing.LearnedCorrections", "dev.vibeboard.typing.VbComplete", "dev.vibeboard.typing.TextReplacements", "dev.vibeboard.typing.EmailTokens",
        "dev.vibeboard.shadow.DecoderShadow", "dev.vibeboard.shadow.StrayJoin", "dev.vibeboard.shadow.SpaceRepair", "dev.vibeboard.shadow.KeyTargetShadow", "dev.vibeboard.shadow.DriftShadow",
        "dev.vibeboard.shadow.PrevCheck", "dev.vibeboard.shadow.AdaptiveWait", "dev.vibeboard.shadow.DualModel", "dev.vibeboard.shadow.CascadeLive",
        "dev.vibeboard.shadow.HandleCorrect", "dev.vibeboard.shadow.LiveDecoder", "dev.vibeboard.shadow.ShadowTouch",
        "dev.vibeboard.glue.LlmGlue",
        "dev.vibeboard.predict.ShippedStarters", "dev.vibeboard.predict.DualPredict", "dev.vibeboard.predict.PredictIndexStore",
        "dev.vibeboard.predict.PrevMessageShadow", "dev.vibeboard.predict.StartTiming",
        "dev.vibeboard.swipe.SwipeModel", "dev.vibeboard.swipe.SwipeTyping",
        "dev.vibeboard.inspect.SuggestInspector", "dev.vibeboard.inspect.DecisionInspector",
        // found by running the whole suite in random order (tests assign to these and leave them)
        "dev.vibeboard.typing.AcroWord", "dev.vibeboard.typing.LearnedCapitals", "dev.vibeboard.typing.VbTypingSettings", "dev.vibeboard.typing.ForceAutocorrect",
        "dev.vibeboard.predict.VbPredict", "dev.vibeboard.predict.StripHold",
        "dev.vibeboard.collect.Quiet", "dev.vibeboard.collect.VbPosture", "dev.vibeboard.collect.BuildMark", "dev.vibeboard.collect.SecureStore",
        "dev.vibeboard.swipe.GestureGuard", "dev.vibeboard.glue.ContextProbe", "dev.vibeboard.layout.PopupEdits", "dev.vibeboard.layout.SelfPopup",
        "dev.vibeboard.llm.ModelProfiles", "dev.vibeboard.llm.ThreadCpu",
        "helium314.keyboard.settings.SettingsJump", "helium314.keyboard.latin.utils.JniUtils",
        "helium314.keyboard.latin.RichInputMethodManager", "helium314.keyboard.latin.define.DebugFlags",
        "dev.vibeboard.strip.EmojiWords", "dev.vibeboard.strip.EmojiWeights", "dev.vibeboard.strip.EmojiStrip", "helium314.keyboard.keyboard.emoji.KeyboardEmojiSearch",
        "helium314.keyboard.ShadowInputMethodService", "helium314.keyboard.latin.FakeDictionary", "helium314.keyboard.latin.FakeKeyboard",
    )

    /**
     * the keyboards and the layouts built so far are cached by name (and some settings) and a test's settings are not a reason for the app to drop them (a new application
     * per test starts with empty preferences, but these caches are static): the next test would get a keyboard built under the earlier test's settings (the number keys'
     * menus built under "super" showed up in the next class). Cleared before every test: owner class -> its function.
     */
    private val KEYBOARD_CACHES = listOf(
        "helium314.keyboard.keyboard.KeyboardLayoutSet" to "onKeyboardThemeChanged",
        "helium314.keyboard.keyboard.internal.keyboard_parser.LayoutParser" to "clearCache",
        "helium314.keyboard.keyboard.internal.keyboard_parser.LocaleKeyboardInfos" to "clearCache",
        "helium314.keyboard.latin.utils.SubtypeLocaleUtils" to "clearSubtypeDisplayNameCache",
    )

    /** singleton -> zero-argument functions that put its state back, in the order they run (besides "resetForTest", which is always called when it exists) */
    private val EXTRA_RESETS = mapOf(
        "dev.vibeboard.engine.HitEngine" to listOf("reset"),
        "dev.vibeboard.shadow.DecoderShadow" to listOf("awaitBuilderForTest", "resetRetryForTest"),
        // the emoji strip's memory of the word being typed and of the model's answers (references, so the plain-value reset leaves them): a test that fails before its own forget() leaves them
        "dev.vibeboard.strip.EmojiWeights" to listOf("forget", "free"),
        // the test doubles keep their state in statics too (the editor's text and input type, the fake dictionary): the keyboard of a test is built from them
        "helium314.keyboard.ShadowInputMethodService" to listOf("reset"),
        "helium314.keyboard.latin.FakeDictionary" to listOf("reset"),
    )

    /** singleton -> a one-argument function that a test uses to install its own data and that is called with null to forget it (the asset is read again when it is next asked) */
    private val NULL_ARG_RESETS = listOf("dev.vibeboard.strip.EmojiWords" to "setForTest")

    /** singleton -> its properties that hold learned data or recorded calls (a model, a list): emptied with their own `clear()` before every test */
    private val FIELDS_CLEARED = listOf(
        "dev.vibeboard.typing.LearnedCapitals" to listOf("model"),   // a word typed in capitals by one test ("HELLO") came out in capitals in a later one
        "dev.vibeboard.predict.VbPredict" to listOf("messages"),
        "dev.vibeboard.swipe.SwipeTyping" to listOf("outcomesForTest"),
        "helium314.keyboard.latin.VbShadowFacilitator" to listOf("learnedWords", "restoredWords"),
        "helium314.keyboard.latin.VbShadowFeedback" to listOf("haptics", "sounds"),
    )

    private fun clearFields() {
        for ((owner, names) in FIELDS_CLEARED) try {
            val c = Class.forName(owner, true, loader)
            for (n in names) try {
                val f = c.getDeclaredField(n); f.isAccessible = true
                val v = f.get(null) ?: continue
                v.javaClass.methods.firstOrNull { it.name == "clear" && it.parameterCount == 0 }?.invoke(v)
            } catch (_: Throwable) {}
        } catch (_: Throwable) {}
    }

    /** references that start as null and that a test sets (not caches): they go back to null */
    private val NULL_BACK = listOf("dev.vibeboard.collect.Timing.log", "helium314.keyboard.latin.RichInputMethodManager.forcedSubtypeForTesting")

    private class Knob(val field: Field, val value: Any?, val atomic: Boolean)

    private val loader: ClassLoader get() = TestState::class.java.classLoader
    private var knobs: List<Knob>? = null
    private var singletonClasses: List<Class<*>> = emptyList()
    private var reported = 0

    private fun plain(type: Class<*>, v: Any?): Boolean =
        type.isPrimitive || type == String::class.java || Number::class.java.isAssignableFrom(type) || type == java.lang.Boolean::class.java || type == java.lang.Character::class.java ||
            type.isEnum || kotlin.Function::class.java.isAssignableFrom(type) ||
            (v != null && (v is String || v is Number || v is Boolean || v is Char || v is Enum<*> || v is kotlin.Function<*>))

    /** the first call of this JVM (or Robolectric sandbox): what each singleton looks like when nothing has touched it */
    private fun take() {
        val classes = ArrayList<Class<*>>(); val list = ArrayList<Knob>()
        for (n in SINGLETONS) {
            val c = try { Class.forName(n, true, loader) } catch (_: Throwable) { continue }
            classes += c
            for (f in c.declaredFields) {
                if (!Modifier.isStatic(f.modifiers) || f.isSynthetic || f.name == "INSTANCE") continue
                try {
                    f.isAccessible = true
                    val final = Modifier.isFinal(f.modifiers)
                    val v = f.get(null)
                    when {
                        !final && "$n.${f.name}" in NULL_BACK -> list += Knob(f, null, false)
                        !final && plain(f.type, v) && !(v == null && !f.type.isPrimitive && !kotlin.Function::class.java.isAssignableFrom(f.type)) -> list += Knob(f, v, false)
                        v is AtomicBoolean -> list += Knob(f, v.get(), true)
                        v is AtomicInteger -> list += Knob(f, v.get(), true)
                        v is AtomicLong -> list += Knob(f, v.get(), true)
                    }
                } catch (_: Throwable) {}
            }
        }
        singletonClasses = classes; knobs = list
        println("TESTSTATE: ${classes.size} singletons, ${list.size} values remembered")
    }

    /** a zero-argument function of a Kotlin object (static, on INSTANCE, or on a companion), if the class has one of that name */
    private fun call(c: Class<*>, name: String) {
        try {
            val own = c.methods.firstOrNull { it.name == name && it.parameterCount == 0 }
            if (own != null) { own.invoke(if (Modifier.isStatic(own.modifiers)) null else c.getField("INSTANCE").get(null)); return }
            val comp = try { c.getField("Companion").get(null) } catch (_: Throwable) { null } ?: return
            comp.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 }?.invoke(comp)
        } catch (e: Throwable) {
            if (reported++ < 5) println("TESTSTATE: ${c.simpleName}.$name failed: ${(e.cause ?: e)}")
        }
    }

    private val mode = System.getenv("VB_TESTSTATE_MODE") ?: "all"
    private val skip = (System.getenv("VB_TESTSTATE_SKIP") ?: "").split(",").filter { it.isNotEmpty() }

    /**
     * lists that an object only ever adds to (SubtypeSettings.init adds the enabled subtypes of each application to the earlier ones and no test or app code empties them
     * between applications; a test that enables Spanish leaves a Spanish keyboard for every later test): emptied before every test, the next application's start fills them.
     */
    private val LISTS_EMPTIED = listOf("helium314.keyboard.latin.utils.SubtypeSettings" to listOf("enabledSubtypes", "additionalSubtypes", "systemSubtypes"))

    private fun emptyLists() {
        for ((owner, names) in LISTS_EMPTIED) try {
            val c = Class.forName(owner, true, loader)
            for (n in names) try {
                val f = c.getDeclaredField(n); f.isAccessible = true
                (f.get(null) as? MutableCollection<*>)?.clear()
            } catch (_: Throwable) {}
        } catch (_: Throwable) {}
    }

    /**
     * the input method manager of the app is one object for the whole process that starts itself once (its `imm` is the first application's) and holds the current subtype:
     * a test that enables or selects another language left it on that language for every later test. Un-initialized, it starts again from the next application and its
     * (fresh) preferences.
     */
    private fun restartRichInputMethodManager() {
        try {
            val c = Class.forName("helium314.keyboard.latin.RichInputMethodManager", true, loader)
            val inst = c.getDeclaredField("instance").also { it.isAccessible = true }.get(null) ?: return
            for (n in listOf("imm", "context", "inputMethodInfoCache", "currentRichInputMethodSubtype")) try {
                c.getDeclaredField(n).also { it.isAccessible = true }.set(inst, null)
            } catch (_: Throwable) {}
            try { c.getDeclaredField("shortcuts").also { it.isAccessible = true }.set(inst, emptyList<Any>()) } catch (_: Throwable) {}
        } catch (e: Throwable) { if (reported++ < 5) println("TESTSTATE: input method manager not restarted: $e") }
    }

    /**
     * the preferences: the app keeps the SharedPreferences object of the first application it saw in a static (DeviceProtectedUtils.prefs) and hands it to every later one, so
     * everything one test wrote (`vb_number_keys = super`, a setting switched off, the first start's defaults) was still there for every later test of the same Robolectric
     * sandbox, whatever it cleaned up or not. The object itself must stay (RecentEmojis and others keep it in a field of their own, as they do in the app, where there is one
     * for the process), so it is emptied before every test: the next application starts from empty preferences, like the first start of a fresh install (what the first test
     * of a fresh JVM sees).
     */
    private fun forgetPreferences() {
        try {
            val f = Class.forName("helium314.keyboard.latin.utils.DeviceProtectedUtils", true, loader).getDeclaredField("prefs")
            f.isAccessible = true
            (f.get(null) as? android.content.SharedPreferences)?.edit()?.clear()?.commit()
        } catch (e: Throwable) { if (reported++ < 5) println("TESTSTATE: preferences not emptied: $e") }
    }

    @Synchronized fun resetAll() {
        if (mode == "off") return
        if (knobs == null) take()
        if (mode != "knobs") for (c in singletonClasses) {
            if (c.simpleName in skip) continue
            for (n in EXTRA_RESETS[c.name].orEmpty()) call(c, n)
            call(c, "resetForTest")
        }
        if (mode != "knobs") for ((owner, fn) in NULL_ARG_RESETS) try {
            val c = Class.forName(owner, true, loader)
            val m = c.methods.firstOrNull { it.name == fn && it.parameterCount == 1 } ?: continue
            m.invoke(if (Modifier.isStatic(m.modifiers)) null else c.getField("INSTANCE").get(null), *arrayOf<Any?>(null))
        } catch (e: Throwable) { if (reported++ < 5) println("TESTSTATE: $owner.$fn(null) failed: ${(e.cause ?: e)}") }
        if (mode != "knobs" && "KeyboardLayoutSet" !in skip) for ((owner, fn) in KEYBOARD_CACHES) try { call(Class.forName(owner, true, loader), fn) } catch (_: Throwable) {}
        if (mode != "knobs") { forgetPreferences(); emptyLists(); clearFields(); restartRichInputMethodManager() }
        if (mode != "resets") for (k in knobs!!) {
            if (k.field.declaringClass.simpleName in skip) continue
            try {
                if (k.atomic) when (val a = k.field.get(null)) {
                    is AtomicBoolean -> a.set(k.value as Boolean)
                    is AtomicInteger -> a.set(k.value as Int)
                    is AtomicLong -> a.set(k.value as Long)
                } else k.field.set(null, k.value)
            } catch (_: Throwable) {}
        }
    }
}

/**
 * The key borders and the key picture end with a self-check at 60 places drawn from the clock (KeyBorders.build, KeyViz.renderFast): when it finds a miss the app falls
 * back to drawing the keys as they are, which is what it is for, and a test that only needs the picture to exist would fail now and then on a map the product itself
 * accepts as "no picture this time". Such a test asks up to six times; a trace that fails the check every time still fails the test.
 */
fun <T : Any> retryRandomSelfCheck(block: () -> T?): T? { repeat(6) { block()?.let { return it } }; return null }

/** Robolectric's hook: runs as the application state of each test is set up (before the application and the test object exist) */
class VbTestEnvironmentPlugin : org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() { TestState.resetAll() }
}

/** for a test that does not use Robolectric: `@get:Rule val isolated = IsolatedState()` puts the shared state back before and after each test */
class IsolatedState : org.junit.rules.TestWatcher() {
    override fun starting(description: org.junit.runner.Description?) { TestState.resetAll() }
    override fun finished(description: org.junit.runner.Description?) { TestState.resetAll() }
}
