// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.common

object Links {
    const val DICTIONARY_URL = "https://codeberg.org/Helium314/aosp-dictionaries"
    const val DICTIONARY_DOWNLOAD_SUFFIX = "/raw/branch/main/"
    const val DICTIONARY_NORMAL_SUFFIX = "dictionaries/"
    const val DICTIONARY_EMOJI_CLDR_SUFFIX = "emoji_cldr_signal_dictionaries/"
    /** The home of this project: the target of the GitHub row of the About screen. Change it here when the repository moves. */
    const val PROJECT_HOME = "https://github.com/dhilanclaude/vibeboard"
    /** HeliBoard (upstream): its wiki and discussions document the inherited layout and colour features that the help texts link to. */
    const val UPSTREAM = "https://github.com/HeliBorg/HeliBoard"
    const val LAYOUT_WIKI_URL = "$UPSTREAM/wiki/2.-Layouts"
    const val CUSTOM_LAYOUTS = "$UPSTREAM/discussions/categories/custom-layout"
    const val CUSTOM_COLORS = "$UPSTREAM/discussions/categories/custom-colors"
}

val combiningRange = 0x300..0x35b
