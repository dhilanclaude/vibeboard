// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The file a chosen dictionary is stored as is named from the id inside the file: that text is not trusted. */
class DictFileNameTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "vb_dictname_test").apply { mkdirs() }

    private fun staysInside(id: String) {
        val f = DictionaryInfoUtils.userDictFile(dir.path, id)
        assertNotNull(f, id)
        assertEquals(dir.canonicalPath, f.canonicalFile.parentFile.path, id)
        assertTrue(!f.name.contains(".."), f.name)
    }

    @Test fun separatorsAndParentReferencesStayInsideTheFolder() {
        for (id in listOf("../../x:main", "a/b:main", "..\\..\\y:main", "....//x:main", "a/../../b:main", "/abs/path:main")) staysInside(id)
    }

    @Test fun anOrdinaryIdKeepsItsName() {
        assertEquals("main_user.dict", DictionaryInfoUtils.userDictFileName("main:x"))
        assertEquals("main_user.dict", DictionaryInfoUtils.userDictFileName("main"))
        assertEquals("emoji_user.dict", DictionaryInfoUtils.userDictFileName("emoji:en"))
        assertEquals("x_user.dict", DictionaryInfoUtils.userDictFileName("../../x:main"))
        assertEquals("ab_user.dict", DictionaryInfoUtils.userDictFileName("a/b:main"))
    }

    @Test fun nothingUsableIsRefused() {
        assertNull(DictionaryInfoUtils.userDictFileName(""))
        assertNull(DictionaryInfoUtils.userDictFileName(":main"))
        assertNull(DictionaryInfoUtils.userDictFileName("../..:main"))
        assertNull(DictionaryInfoUtils.userDictFileName("///"))
        assertNull(DictionaryInfoUtils.userDictFile(null, "main:x"))
        assertNull(DictionaryInfoUtils.userDictFile(dir.path, "//"))
    }
}
