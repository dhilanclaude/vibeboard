package helium314.keyboard.latin.dictionary.history

import android.content.Context
import helium314.keyboard.latin.utils.Log
import java.lang.ref.SoftReference
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object UserHistoryDictUtils {
    private const val DEBUG = false
    private val sLangUserHistoryDictCache = ConcurrentHashMap<String, SoftReference<UserHistoryDictionary>>()

    @JvmStatic
    fun getUserHistoryDictionary(context: Context?, locale: Locale): UserHistoryDictionary {
        val lookupStr = locale.toString()
        synchronized(sLangUserHistoryDictCache) {
            if (sLangUserHistoryDictCache.containsKey(lookupStr)) {
                val dict = sLangUserHistoryDictCache[lookupStr]?.get()
                if (dict != null) {
                    if (DEBUG) {
                        Log.d("UserHistoryDictUtils", "Use cached UserHistoryDictionary with lookup: $lookupStr")
                    }
                    dict.reloadDictionaryIfRequired()
                    return dict
                }
            }
            val dict = UserHistoryDictionary(context, locale)
            sLangUserHistoryDictCache[lookupStr] = SoftReference<UserHistoryDictionary>(dict)
            return dict
        }
    }

    /** vibeboard: the history dictionaries that exist in this process (the ones the keyboard uses, and any made for a file), loaded or not */
    fun cachedDictionaries(): List<UserHistoryDictionary> = synchronized(sLangUserHistoryDictCache) { sLangUserHistoryDictCache.values.mapNotNull { it.get() } }

    @JvmStatic
    fun removeAllUserHistoryDictionaries(context: Context) {
        Log.i("UserHistoryDictUtils", "remove user history dictionaries")
        synchronized(sLangUserHistoryDictCache) {
            for (entry
            in sLangUserHistoryDictCache.entries) {
                entry.value?.get()?.clear()
            }
            // vibeboard: the cache is NOT emptied (it was, upstream). The dictionaries the keyboard is using are the cached ones (a soft reference that the keyboard holds strongly): once
            // the cache forgot them, a later removal could no longer reach them, and the next field flushed their old words back into a new file (found on the emulator: words
            // that "Erase collected data" had deleted were in the history again after the next field), while a new object made for the same file disagreed with them.
            context.filesDir?.listFiles { it.name.startsWith(UserHistoryDictionary.NAME) }?.forEach {
                if (it.isDirectory) it.deleteRecursively()
                else it.delete()
            }
        }
    }
}
