// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The recommendation by capability, the speed check, and the catalog's recommendation fields. */
class ModelAdvisorTest {
    private val tt38m = ModelProfiles.files.first { it.profile == ModelProfiles.TT38M }
    private val tt20m = ModelProfiles.files.first { it.profile == ModelProfiles.EXPERIMENTAL_20M }
    private val smol = ModelProfiles.files.first { it.profile == ModelProfiles.SMOLLM2_135M_Q8_0 }
    private val distil = ModelProfiles.files.first { it.profile == ModelProfiles.DISTILGPT2_Q8_0 }

    private fun phone(ramMb: Long, cores: Int, avail: Long = ramMb / 2, is64: Boolean = true, sdk: Int = 34) = DeviceFacts(ramMb, avail, cores, is64, sdk)
    /** the offers as the project has decided today: tt38m and the public SmolLM2 file; tt20m not published */
    private val today = ModelAdvisor.offers()
    private val withLight = today + tt20m.let { KnownModelFile(it.sha256, it.sizeBytes, it.fileName, it.profile, it.obtainUrl, true, it.minTotalRamMb, it.relativeCost, it.cpuMsPerCall, it.costBasis, it.nextWordRank) }

    @Test fun todaysOffersAreThePublishedFilesWithAPage() {
        assertEquals(setOf(tt38m.sha256, smol.sha256, distil.sha256), today.map { it.sha256 }.toSet())
        assertTrue(today.all { it.obtainUrl!!.startsWith("https://") })
        assertEquals(ModelSources.OWN_RELEASES_URL, tt38m.obtainUrl)
    }

    @Test fun belowTheMinimumTheAnswerIsNoModelWithTheReason() {
        val no64 = ModelAdvisor.advise(phone(8192, 8, is64 = false))
        assertEquals(DeviceClass.BELOW_MINIMUM, no64.deviceClass); assertNull(no64.primary); assertEquals(BelowMinimumReason.NOT_64_BIT, no64.belowMinimum)
        val small = ModelAdvisor.advise(phone(1536, 8))
        assertNull(small.primary); assertEquals(BelowMinimumReason.LITTLE_MEMORY, small.belowMinimum)
        assertEquals(DeviceClass.LOW, ModelAdvisor.classOf(phone(2048, 8)))   // exactly the minimum is allowed
    }

    @Test fun strongPhoneGetsTheOwnFileAndMayTryTheLargerOne() {
        val a = ModelAdvisor.advise(phone(8192, 9))
        assertEquals(DeviceClass.STRONG, a.deviceClass); assertEquals(tt38m, a.primary); assertEquals(smol, a.larger)
        assertTrue(AdviceNote.LARGER_OPTIONAL in a.notes); assertFalse(AdviceNote.CLASS_NOT_MEASURED in a.notes)
        assertNull(a.lighter, "nothing lighter is published today")
    }

    @Test fun middlePhoneGetsTheOwnFileAndIsToldALargerOneUnlikelyPays() {
        val a = ModelAdvisor.advise(phone(4096, 8))
        assertEquals(DeviceClass.MIDDLE, a.deviceClass); assertEquals(tt38m, a.primary); assertNull(a.larger)
        assertTrue(AdviceNote.LARGER_UNLIKELY_TO_PAY in a.notes && AdviceNote.CLASS_NOT_MEASURED in a.notes)
        assertEquals(DeviceClass.MIDDLE, ModelAdvisor.classOf(phone(6144, 6)), "6 GB with 6 cores is not the measured class")
        assertEquals(DeviceClass.MIDDLE, ModelAdvisor.classOf(phone(3072, 4)))
    }

    @Test fun weakPhoneGetsTheLighterFileWhenItIsPublishedElseTheSmallestWithTheHonestNote() {
        val weak = phone(2560, 4)   // 2.5 GB
        assertEquals(DeviceClass.LOW, ModelAdvisor.classOf(weak))
        val now = ModelAdvisor.advise(weak)
        assertEquals(tt38m, now.primary, "only tt38m is published today"); assertTrue(AdviceNote.NO_LIGHTER_FILE in now.notes && AdviceNote.LITTLE_MEMORY_FOR_FILE in now.notes)
        val later = ModelAdvisor.advise(weak, withLight)
        assertEquals(tt20m.sha256, later.primary!!.sha256, "the lighter file leads on a weak phone"); assertNull(later.lighter, "tt20m is the lightest there is")
        // the middle class still gets tt38m, with the lighter file as the alternative
        val mid = ModelAdvisor.advise(phone(4096, 6), withLight)
        assertEquals(tt38m.sha256, mid.primary!!.sha256); assertEquals(tt20m.sha256, mid.lighter!!.sha256)
        assertEquals(DeviceClass.LOW, ModelAdvisor.classOf(phone(8192, 2)), "plenty of memory but two cores")
    }

    @Test fun lowFreeMemoryAndOldAndroidAreSaidNotHidden() {
        val a = ModelAdvisor.advise(phone(8192, 8, avail = 100))
        assertTrue(AdviceNote.LITTLE_FREE_MEMORY in a.notes); assertEquals(tt38m, a.primary, "the file is still the right one; the load guard waits for memory")
        assertFalse(AdviceNote.LITTLE_FREE_MEMORY in ModelAdvisor.advise(phone(8192, 8, avail = -1)).notes)
        assertTrue(AdviceNote.OLD_ANDROID in ModelAdvisor.advise(phone(8192, 8, sdk = 24)).notes)
        assertFalse(AdviceNote.OLD_ANDROID in ModelAdvisor.advise(phone(8192, 8, sdk = 26)).notes)
    }

    @Test fun anEmptyCatalogGivesNoFileAndNoCrash() {
        val a = ModelAdvisor.advise(phone(8192, 8), emptyList())
        assertNull(a.primary); assertNull(a.belowMinimum)
    }

    @Test fun speedCheckSaysNothingBeforeAFewHundredWordsAndWhenFastEnough() {
        assertEquals(ModelSpeed.Verdict.TOO_FEW_WORDS, ModelSpeed.verdict(299, 0))
        assertEquals(ModelSpeed.Verdict.SLOW, ModelSpeed.verdict(300, 200))
        assertEquals(ModelSpeed.Verdict.FAST_ENOUGH, ModelSpeed.verdict(300, 255), "exactly 85% is fast enough")
        assertEquals(ModelSpeed.Verdict.SLOW, ModelSpeed.verdict(300, 254))
        assertEquals(ModelSpeed.Verdict.FAST_ENOUGH, ModelSpeed.verdict(1000, 970))
        assertEquals(0.97, ModelSpeed.share(1000, 970), 1e-9); assertEquals(0.0, ModelSpeed.share(0, 0), 0.0)
    }

    private class MemStore : SwitchStore {
        val m = HashMap<String, Any>()
        override fun has(key: String) = key in m
        override fun get(key: String, default: Boolean) = m[key] as? Boolean ?: default
        override fun put(key: String, value: Boolean) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
        override fun getText(key: String) = m[key] as? String
        override fun putText(key: String, value: String) { m[key] = value }
    }

    @Test fun speedCountsAreKeptPerFileAndSurviveAReload() {
        val s = MemStore()
        ModelSpeed.detach(); ModelSpeed.attach(s)
        repeat(12) { ModelSpeed.note(7L, it % 4 != 0) }   // 9 of 12 in time; flushed at 10
        assertEquals("7:10:7", s.getText(ModelSpeed.PREF))
        val c = ModelSpeed.current(7L); assertEquals(12, c.asked); assertEquals(9, c.inTime)
        assertEquals(0, ModelSpeed.current(8L).asked, "another file starts again")
        ModelSpeed.flush(); ModelSpeed.detach(); ModelSpeed.attach(s)
        assertEquals(12, ModelSpeed.current(7L).asked)
        ModelSpeed.note(8L, true); assertEquals(1, ModelSpeed.current(8L).asked)
        assertNull(ModelSpeed.Counts.decode("7:3:9")); assertNull(ModelSpeed.Counts.decode("junk")); assertNotNull(ModelSpeed.Counts.decode("1:2:2"))
        ModelSpeed.detach()
    }

    @Test fun catalogEntriesHaveWhatARecommendationNeeds() {
        for (f in today + tt20m) {
            assertTrue(f.sha256.length == 64 && f.sizeBytes > 0 && f.fileName.endsWith(".gguf") && f.minTotalRamMb >= 2048 && f.relativeCost!! > 0.0, f.fileName)
            assertTrue(f.costBasis != CostBasis.UNKNOWN, f.fileName)
            assertEquals(f, ModelProfiles.knownFile(f.sha256, f.sizeBytes))
        }
        assertEquals("vibeboard-tt38m-v1-Q8_0.gguf", tt38m.fileName); assertEquals(40_862_656L, tt38m.sizeBytes)
        assertEquals(1.0, tt38m.relativeCost!!, 0.0); assertEquals(CostBasis.MEASURED_PHONE, tt38m.costBasis)
        assertTrue(tt38m.hasName("TT38M-500M-Q8_0-EXPERIMENTAL.gguf"))
        assertTrue(tt38m.cpuMsPerCall!! in 40.0..60.0)
        assertFalse(tt38m.profile.experimental); assertTrue(tt20m.profile.experimental)
    }

    @Test fun importVerifiesTheFileAndTellsAKnownFileFromAnUnknownOrDamagedOne() {
        val dir = Files.createTempDirectory("adv").toFile()
        try {
            val store = ModelStore(dir)
            // a cut-off copy of the published file, under its old name or its public name: damaged, with the size it should have
            for (name in listOf("tt38m-500M-Q8_0-EXPERIMENTAL.gguf", "vibeboard-tt38m-v1-Q8_0.gguf")) {
                val r = store.stage({ ByteArrayInputStream("GGUF".toByteArray() + ByteArray(5000)) }, name, 5004L)
                assertIs<ImportResult.Corrupt>(r, name); assertTrue(r.reason.contains("40862656"), r.reason)
            }
            // a file that is not a GGUF at all
            assertIs<ImportResult.NotAModel>(store.stage({ ByteArrayInputStream(ByteArray(100)) }, "x.gguf", 100L))
        } finally { dir.deleteRecursively() }
    }

    @Test fun aBogusReadingNeverMakesNoModelTheAnswer() {
        // zero total memory, zero free memory, zero cores: unknown, not "too little"
        val a = ModelAdvisor.advise(DeviceFacts(0L, 0L, 0, true, 34))
        assertEquals(DeviceClass.LOW, a.deviceClass); assertNull(a.belowMinimum); assertEquals(tt38m, a.primary)
        assertNull(ModelAdvisor.advise(DeviceFacts(-1L, -1L, 8, true, 34)).belowMinimum)
        // free memory 0 on a phone with plenty: no "little free memory" note from a bogus reading
        val b = ModelAdvisor.advise(DeviceFacts(8192, 0L, 8, true, 34))
        assertEquals(DeviceClass.STRONG, b.deviceClass); assertFalse(AdviceNote.LITTLE_FREE_MEMORY in b.notes)
        assertFalse(AdviceNote.LITTLE_MEMORY_FOR_FILE in ModelAdvisor.advise(DeviceFacts(0L, 0L, 4, true, 34)).notes)
        // a believable small total is still below the minimum, and a non-64-bit phone is
        assertEquals(DeviceClass.BELOW_MINIMUM, ModelAdvisor.classOf(DeviceFacts(1024, 500, 8, true, 34)))
    }

    @Test fun aModelDirectoryThatWentMissingIsMadeAgain() {
        val dir = Files.createTempDirectory("md").toFile()
        try {
            val d = java.io.File(dir, "llm"); val store = ModelStore(d); d.deleteRecursively()
            val data = "GGUF".toByteArray() + ByteArray(200)
            val r = store.stage({ ByteArrayInputStream(data) }, "x.gguf", data.size.toLong())
            assertFalse(r is ImportResult.NoSpace || r is ImportResult.Failed, "a missing directory is made, not an error: $r")
        } finally { dir.deleteRecursively() }
    }

    @Test fun anImportIsNotBlockedByAFreeSpaceReadingOfZero() {
        assertFalse(ModelStore.spaceShort(0L, 300L shl 20)); assertFalse(ModelStore.spaceShort(-1L, 300L shl 20))
        assertTrue(ModelStore.spaceShort(100L shl 20, 300L shl 20)); assertFalse(ModelStore.spaceShort(900L shl 20, 300L shl 20))
        val dir = Files.createTempDirectory("sp").toFile()
        try {
            // the directory does not exist yet (a fresh install): the nearest existing parent answers, never 0
            assertTrue(ModelStore.usableSpaceOf(java.io.File(dir, "a/b/llm")) > 0L)
            val data = "GGUF".toByteArray() + ByteArray(200)
            for (reading in listOf(0L, -1L)) {
                val r = ModelStore(java.io.File(dir, "s$reading"), freeSpace = { reading }).stage({ ByteArrayInputStream(data) }, "x.gguf", data.size.toLong())
                assertFalse(r is ImportResult.NoSpace, "reading $reading must not block")
            }
            assertIs<ImportResult.NoSpace>(ModelStore(java.io.File(dir, "t"), freeSpace = { 10L shl 20 }).stage({ ByteArrayInputStream(data) }, "x.gguf", 400L shl 20), "a believable shortage still says so")
        } finally { dir.deleteRecursively() }
    }

    @Test fun theStrongerOptionIsOfferedInTheSetupOnlyOnCapablePhones() {
        // the rule: 64-bit, 6 GB or more, 8 or more cores (and memory for the file)
        val strong = ModelAdvisor.advise(phone(8192, 9))
        assertEquals(distil, strong.stronger); assertTrue(strong.strongerFits); assertEquals(tt38m, strong.primary, "tt38m stays the default recommendation")
        assertEquals(ModelSources.OWN_RELEASES_URL, distil.obtainUrl); assertEquals(91_293_952L, distil.sizeBytes)
        assertEquals("021c0c5d62043f6a0e87397884d973e2d4ac1d2778600d47e4a25132921ecaab", distil.sha256)
        // weaker phones: listed (model screen, "other models"), not in the setup
        for (p in listOf(phone(4096, 8), phone(8192, 6), phone(3072, 4), phone(2048, 4))) {
            val a = ModelAdvisor.advise(p)
            assertEquals(distil, a.stronger, p.toString()); assertFalse(a.strongerFits, p.toString())
        }
        // below the minimum, nothing at all
        val none = ModelAdvisor.advise(phone(1024, 8)); assertNull(none.stronger); assertFalse(none.strongerFits)
        assertNull(ModelAdvisor.advise(phone(8192, 8, is64 = false)).stronger)
        // a bogus reading does not hide it nor claim the phone is capable
        val bogus = ModelAdvisor.advise(DeviceFacts(0L, 0L, 0, true, 34)); assertEquals(distil, bogus.stronger); assertFalse(bogus.strongerFits)
        // the stronger option is never the recommended file, and an empty catalog has none
        assertNull(ModelAdvisor.advise(phone(8192, 8), emptyList()).stronger)
        assertTrue(distil.strongerOption && !tt38m.strongerOption)
    }

    @Test fun theSpeedNoticeNamesTheLighterFileForWhicheverModelIsInstalled() {
        assertEquals(tt38m, lighterThanInstalled(distil.sha256, distil.sizeBytes), "distilgpt2 installed: tt38m is the lighter one")
        assertNull(lighterThanInstalled(tt38m.sha256, tt38m.sizeBytes), "tt38m is the lightest published file today")
        assertNull(lighterThanInstalled("00", 1L), "an unknown file: nothing to name")
        assertEquals(tt38m, lighterThanInstalled(smol.sha256, smol.sizeBytes))
        // when the lighter tt20m is published it is named for tt38m
        assertEquals(tt20m.sha256, lighterThanInstalled(tt38m.sha256, tt38m.sizeBytes, withLight)!!.sha256)
    }
}
