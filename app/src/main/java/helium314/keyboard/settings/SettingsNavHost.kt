// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import helium314.keyboard.latin.common.LocaleUtils.constructLocale
import helium314.keyboard.latin.settings.SettingsSubtype.Companion.toSettingsSubtype
import helium314.keyboard.latin.settings.getTransitionAnimationScale
import helium314.keyboard.settings.screens.AboutScreen
import dev.vibeboard.llm.LanguageModelScreen // vibeboard
import helium314.keyboard.settings.screens.AdvancedSettingsScreen
import helium314.keyboard.settings.screens.AppearanceScreen
import helium314.keyboard.settings.screens.ColorsScreen
import helium314.keyboard.settings.screens.DebugScreen
import helium314.keyboard.settings.screens.DictionaryScreen
import helium314.keyboard.settings.screens.GestureTypingScreen
import helium314.keyboard.settings.screens.LanguageScreen
import helium314.keyboard.settings.screens.MainSettingsScreen
import helium314.keyboard.settings.screens.PersonalDictionariesScreen
import helium314.keyboard.settings.screens.PersonalDictionaryScreen
import helium314.keyboard.settings.screens.PreferencesScreen
import helium314.keyboard.settings.screens.SecondaryLayoutScreen
import helium314.keyboard.settings.screens.SubtypeScreen
import helium314.keyboard.settings.screens.TextCorrectionScreen
import helium314.keyboard.settings.screens.ToolbarScreen
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun SettingsNavHost(
    onClickBack: () -> Unit,
    startDestination: String? = null,
) {
    val navController = rememberNavController()
    val dir = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val request = SettingsDestination.navRequest.collectAsState().value

    // duration does not change when system setting changes, but that's rare enough to not care
    val duration = (250 * getTransitionAnimationScale(LocalContext.current)).toInt()
    val animation = tween<IntOffset>(durationMillis = duration)

    fun goBack() {
        if (!navController.popBackStack()) onClickBack()
    }

    NavHost(
        navController = navController,
        startDestination = startDestination ?: SettingsDestination.Settings,
        enterTransition = { slideInHorizontally(initialOffsetX = { +it * dir }, animationSpec = animation) },
        exitTransition = { slideOutHorizontally(targetOffsetX = { -it * dir }, animationSpec = animation) },
        popEnterTransition = { slideInHorizontally(initialOffsetX = { -it * dir }, animationSpec = animation) },
        popExitTransition = { slideOutHorizontally(targetOffsetX = { +it * dir }, animationSpec = animation) }
    ) {
        composable(SettingsDestination.Settings) {
            MainSettingsScreen(
                onClickAbout = { navController.navigate(SettingsDestination.About) },
                onClickTextCorrection = { navController.navigate(SettingsDestination.TextCorrection) },
                onClickPreferences = { navController.navigate(SettingsDestination.Preferences) },
                onClickToolbar = { navController.navigate(SettingsDestination.Toolbar) },
                onClickGestureTyping = { navController.navigate(SettingsDestination.GestureTyping) },
                onClickAdvanced = { navController.navigate(SettingsDestination.Advanced) },
                onClickAppearance = { navController.navigate(SettingsDestination.Appearance) },
                onClickLanguage = { navController.navigate(SettingsDestination.Languages) },
                onClickLayouts = { navController.navigate(SettingsDestination.Layouts) },
                onClickDictionaries = { navController.navigate(SettingsDestination.Dictionaries) },
                onClickBack = ::goBack,
            )
        }
        composable(SettingsDestination.About) {
            AboutScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.VibeboardData) { // vibeboard
            dev.vibeboard.collect.ui.VibeboardDataScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.ShareStats) { // vibeboard
            dev.vibeboard.collect.ui.ShareScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.YourTyping) { // vibeboard
            dev.vibeboard.collect.ui.TypingStatsScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.TypingTest) { // vibeboard
            dev.vibeboard.typingtest.TypingTestScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.CorrectionLog) { // vibeboard
            dev.vibeboard.collect.ui.CorrectionLogScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.TypingAccuracy) { // vibeboard
            dev.vibeboard.collect.ui.TypingAccuracyScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.KeyShapesByField) { // vibeboard
            dev.vibeboard.collect.ui.KeyShapesByFieldScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.SwipeTyping) { // vibeboard
            dev.vibeboard.settings.SwipeTypingScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.PopupMenus) { // vibeboard
            dev.vibeboard.settings.PopupMenusScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Developer) { // vibeboard
            dev.vibeboard.collect.ui.DeveloperScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.YourChanges) { // vibeboard
            dev.vibeboard.settings.YourChangesScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.TextCorrection) {
            TextCorrectionScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Preferences) {
            PreferencesScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Toolbar) {
            ToolbarScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.GestureTyping) {
            GestureTypingScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Advanced) {
            AdvancedSettingsScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.AutoSettings) { // vibeboard
            dev.vibeboard.auto.AutoSettingsScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.StartSuggestions) { // vibeboard
            dev.vibeboard.start.StartSuggestionsScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.LanguageModel) { // vibeboard
            LanguageModelScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Debug) {
            DebugScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Appearance) {
            AppearanceScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.PersonalDictionary + "{locale}") {
            val locale = it.arguments?.getString("locale")?.takeIf { loc -> loc.isNotBlank() }?.constructLocale()
            PersonalDictionaryScreen(
                onClickBack = ::goBack,
                locale = locale
            )
        }
        composable(SettingsDestination.PersonalDictionaries) {
            PersonalDictionariesScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Languages) {
            LanguageScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Dictionaries) {
            DictionaryScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Layouts) {
            SecondaryLayoutScreen(onClickBack = ::goBack)
        }
        composable(SettingsDestination.Colors + "{theme}") {
            ColorsScreen(isNight = false, theme = it.arguments?.getString("theme"), onClickBack = ::goBack)
        }
        composable(SettingsDestination.ColorsNight + "{theme}") {
            ColorsScreen(isNight = true, theme = it.arguments?.getString("theme"), onClickBack = ::goBack)
        }
        composable(SettingsDestination.Subtype + "{subtype}") {
            SubtypeScreen(initialSubtype = it.arguments?.getString("subtype")!!.toSettingsSubtype(), onClickBack = ::goBack)
        }
    }
    // vibeboard: a request waits here until this host has navigated; launchSingleTop: a search result on the screen it opens must not stack a second copy
    LaunchedEffect(request) {
        val r = request ?: return@LaunchedEffect
        navController.navigate(route = r.route) { launchSingleTop = true }
        SettingsDestination.consumed(r)
    }
    DisposableEffect(Unit) { onDispose { SettingsDestination.clearPending() } }
}

object SettingsDestination {
    const val Settings = "settings"
    const val About = "about"
    const val VibeboardData = "vibeboard_data" // vibeboard
    const val CorrectionLog = "vibeboard_correction_log" // vibeboard
    const val TypingTest = "vibeboard_typing_test" // vibeboard
    const val YourTyping = "vibeboard_your_typing" // vibeboard
    const val ShareStats = "vibeboard_share_stats" // vibeboard
    const val TypingAccuracy = "typing_accuracy" // vibeboard
    const val KeyShapesByField = "key_shapes_by_field" // vibeboard
    const val SwipeTyping = "swipe_typing" // vibeboard
    const val Developer = "developer" // vibeboard
    const val YourChanges = "vibeboard_your_changes" // vibeboard
    const val PopupMenus = "popup_menus" // vibeboard
    const val TextCorrection = "text_correction"
    const val Preferences = "preferences"
    const val Toolbar = "toolbar"
    const val GestureTyping = "gesture_typing"
    const val Advanced = "advanced"
    const val Debug = "debug"
    const val LanguageModel = "language_model" // vibeboard
    const val StartSuggestions = "start_suggestions" // vibeboard
    const val AutoSettings = "auto_settings" // vibeboard
    const val Appearance = "appearance"
    const val Colors = "colors/"
    const val ColorsNight = "colors_night/"
    const val PersonalDictionaries = "personal_dictionaries"
    const val PersonalDictionary = "personal_dictionary/"
    const val Languages = "languages"
    const val Subtype = "subtype/"
    const val Layouts = "layouts"
    const val Dictionaries = "dictionaries"
    // vibeboard: the request to open a screen waits until the navigation host has taken it (it used to be a 50 ms pulse that a timer reset: a host that did not compose within those
    // 50 ms, as on a stalled main thread, never saw it). Every request is a new object, so the same screen asked for twice is two requests.
    class NavRequest(val route: String)
    val navRequest = MutableStateFlow<NavRequest?>(null)

    /** [jumpTo]: the title of a row to scroll to and highlight on the screen that opens ("show in settings", see [SettingsJump]) */
    fun navigateTo(target: String, jumpTo: String? = null) {
        SettingsJump.request(jumpTo) // vibeboard
        navRequest.value = NavRequest(target)
    }

    /** the host took [request] (a newer request that came in meanwhile stays) */
    fun consumed(request: NavRequest) { navRequest.compareAndSet(request, null) }

    /** the host left the screen: nothing that is still waiting may fire the next time settings open (the jump to a row included) */
    fun clearPending() { navRequest.value = null; SettingsJump.request(null) }
}
