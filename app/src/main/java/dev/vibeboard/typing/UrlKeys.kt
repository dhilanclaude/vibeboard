// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * The key changes in URL and e-mail fields (HeliBoard's: the comma key becomes "/" or "@", the period key's long press lists top level domains) and the one
 * switch for those of URL fields (vb_url_field_keys, default on = as before). Off: the ordinary comma key and the ordinary period popups in URL fields. E-mail
 * fields keep their keys. A comma stays reachable wherever the comma key is replaced: it is in the long press of the replacing key.
 */
object UrlKeys {
    const val PREF = "vb_url_field_keys"
    const val DEFAULT = true

    /** the comma key is replaced by the "/" (URL) or "@" (e-mail) key */
    @JvmStatic fun commaReplaced(url: Boolean, email: Boolean, switchOn: Boolean) = (url && switchOn) || email

    /** the period key lists top level domains (HeliBoard's own "show TLD popup keys" switch also has to be on, and the layout has to have no comma key of its own) */
    @JvmStatic fun tldPopups(url: Boolean, email: Boolean, switchOn: Boolean, tldPref: Boolean, tabletKeys: Boolean) =
        tldPref && !tabletKeys && ((url && switchOn) || email)

    /** the long press of the replacing key (and, where the key is not replaced, of the period key) holds the comma */
    @JvmStatic fun commaInPopup(url: Boolean, email: Boolean, switchOn: Boolean, tabletKeys: Boolean) = !tabletKeys && commaReplaced(url, email, switchOn)

    /** the Long-press menus screen's switch "use the same long-press menus as elsewhere" is the opposite of the stored [PREF] (never renamed: off there = as before) */
    @JvmStatic fun sameMenus(storedPref: Boolean) = !storedPref
}
