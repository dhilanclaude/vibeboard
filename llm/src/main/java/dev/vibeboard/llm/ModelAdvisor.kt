// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/** What the phone says about itself (the numbers the recommendation reads). [availRamMb] below 0: unknown. */
data class DeviceFacts(
    val totalRamMb: Long,
    val availRamMb: Long,
    val cores: Int,
    val is64Bit: Boolean,
    val sdk: Int,
)

/** The size class of a phone for the recommendation. Only the first one was measured by the project (one recent flagship phone and emulators). */
enum class DeviceClass { BELOW_MINIMUM, LOW, MIDDLE, STRONG }

enum class BelowMinimumReason { NOT_64_BIT, LITTLE_MEMORY }

/** Things the setup text says besides the file, each with its own sentence in the app. */
enum class AdviceNote {
    /** the phone is not the class the project measured: the speed check after the import is what decides */
    CLASS_NOT_MEASURED,
    /** no published file lighter than the recommended one exists; if the model is late, the model option "Ask the language model about every word" is the way to save time */
    NO_LIGHTER_FILE,
    /** a larger file is unlikely to pay: the measured corrections are the same within noise, the cost is three times or more, and bigger files answered in time less often */
    LARGER_UNLIKELY_TO_PAY,
    /** a strong phone may try the larger public file: next-word suggestions are better, corrections the same, at about three times the processor time */
    LARGER_OPTIONAL,
    /** less memory is free now than the file needs: the load guard will not load it until some is */
    LITTLE_FREE_MEMORY,
    /** the file is the lightest there is, but the phone has less memory than the project recommends it for (it still needs only about 190 MB free) */
    LITTLE_MEMORY_FOR_FILE,
    /** Android before 8.0 was not tested */
    OLD_ANDROID,
}

class ModelAdvice(
    val deviceClass: DeviceClass,
    /** the file to get first; null below the minimum */
    val primary: KnownModelFile?,
    /** a lighter file for a weaker phone (null: none exists or none is lighter) */
    val lighter: KnownModelFile?,
    /** a larger public file worth trying on a strong phone (null: none) */
    val larger: KnownModelFile?,
    val belowMinimum: BelowMinimumReason?,
    val notes: List<AdviceNote>,
    /** the stronger option (distilgpt2): offered below the recommended file when [strongerFits] (STRONG phone: 6 GB or more, 8 or more cores, memory for the file), else only on the model screen under "other models", with the note that it may answer late */
    val stronger: KnownModelFile? = null,
    val strongerFits: Boolean = false,
)

/**
 * Which model file to recommend for a phone: a small pure function of the device facts and the catalog ([ModelProfiles.files]; only entries with [KnownModelFile.published] and a page to get
 * them from are offered). The classes and why:
 *  - below the minimum: not a 64-bit phone (the model library is built for 64-bit), or under 2 GB of memory (the smallest file needs about 190 MB free next to the keyboard and the apps).
 *  - STRONG: 6 GB or more and 8 or more cores: the class of the phone the project measured (model call 48 ms of processor time, 99% of answers in time).
 *  - MIDDLE: 3 GB or more and 4 or more cores.
 *  - LOW: the rest above the minimum. The recommended file is the cheapest published one, within [LOW_BUDGET] times the cost of the project's own tt38m file (the lighter tt20m, when it is published).
 * The project measured one phone class and emulators, so the classes below STRONG are judgments, not measurements: the speed check ([ModelSpeed]) after the import is what decides.
 */
object ModelAdvisor {
    const val MIN_TOTAL_RAM_MB = 2048L
    const val STRONG_RAM_MB = 6144L
    const val STRONG_CORES = 8
    const val MIDDLE_RAM_MB = 3072L
    const val MIDDLE_CORES = 4
    /** the most processor time (relative to tt38m) a weak phone is given */
    const val LOW_BUDGET = 0.7
    /** a file this much costlier than the recommended one counts as "larger" */
    const val LARGER_FACTOR = 2.0
    const val OLD_SDK = 26

    fun offers(): List<KnownModelFile> = ModelProfiles.files.filter { it.published && it.obtainUrl != null && it.relativeCost != null }

    fun classOf(f: DeviceFacts): DeviceClass = when {
        !f.is64Bit || (f.totalRamMb in 1 until MIN_TOTAL_RAM_MB) -> DeviceClass.BELOW_MINIMUM
        f.totalRamMb <= 0 -> DeviceClass.LOW   // a reading of 0 or less is "unknown" (some system images report 0): never read as "too little"
        f.totalRamMb >= STRONG_RAM_MB && f.cores >= STRONG_CORES -> DeviceClass.STRONG
        f.totalRamMb >= MIDDLE_RAM_MB && f.cores >= MIDDLE_CORES -> DeviceClass.MIDDLE
        else -> DeviceClass.LOW
    }

    fun advise(f: DeviceFacts, offers: List<KnownModelFile> = offers()): ModelAdvice {
        val cls = classOf(f)
        if (cls == DeviceClass.BELOW_MINIMUM)
            return ModelAdvice(cls, null, null, null, if (!f.is64Bit) BelowMinimumReason.NOT_64_BIT else BelowMinimumReason.LITTLE_MEMORY, emptyList())
        val fitting = offers.filter { it.minTotalRamMb <= f.totalRamMb }.sortedBy { it.relativeCost }
        val notes = ArrayList<AdviceNote>()
        // the file: the one the project stands behind for a phone of this class = the best next-word prediction within the cost budget (tt38m for the middle and strong classes), else the cheapest
        val budget = if (cls == DeviceClass.LOW) LOW_BUDGET else 1.0
        val primary = fitting.filter { it.relativeCost!! <= budget }.maxByOrNull { it.nextWordRank } ?: fitting.firstOrNull() ?: offers.minByOrNull { it.relativeCost!! }
        if (primary == null) return ModelAdvice(cls, null, null, null, null, listOf(AdviceNote.CLASS_NOT_MEASURED))
        val lighter = fitting.filter { it.relativeCost!! < primary.relativeCost!! }.minByOrNull { it.relativeCost!! }
        val larger = fitting.filter { it.relativeCost!! >= primary.relativeCost!! * LARGER_FACTOR }.maxByOrNull { it.nextWordRank }
        if (cls != DeviceClass.STRONG) notes += AdviceNote.CLASS_NOT_MEASURED
        if (cls == DeviceClass.LOW && primary.relativeCost!! > LOW_BUDGET || lighter == null && cls != DeviceClass.STRONG) notes += AdviceNote.NO_LIGHTER_FILE
        notes += if (cls == DeviceClass.STRONG && larger != null) AdviceNote.LARGER_OPTIONAL else AdviceNote.LARGER_UNLIKELY_TO_PAY
        if (f.availRamMb > 0 && ModelMemory.decide(primary.sizeBytes, f.availRamMb shl 20, false, if (f.totalRamMb > 0) f.totalRamMb shl 20 else -1L) == ModelMemory.Verdict.REFUSE) notes += AdviceNote.LITTLE_FREE_MEMORY
        if (f.totalRamMb in 1 until primary.minTotalRamMb.toLong()) notes += AdviceNote.LITTLE_MEMORY_FOR_FILE
        if (f.sdk in 1 until OLD_SDK) notes += AdviceNote.OLD_ANDROID
        val stronger = offers.firstOrNull { it.strongerOption && it.sha256 != primary.sha256 }
        return ModelAdvice(cls, primary, lighter, if (cls == DeviceClass.STRONG) larger else null, null, notes.distinct(), stronger, stronger != null && cls == DeviceClass.STRONG && f.totalRamMb >= stronger.minTotalRamMb)
    }
}

/**
 * The speed check after the import: the keyboard counts, for the words it asked the model about, whether the answer was there in time (the same "in time" the typing log records:
 * by the commit plus the wait budget). Pure: [verdict] of the two counts.
 *
 * Threshold: after at least [MIN_ASKED] words (a few hundred, about a day of typing), an in-time share under [MIN_IN_TIME_SHARE] = 85% is "slow". Why 85%: in the project's measurements on the one
 * phone class it had, the models it recommends answered in time for 92% to 99% of the words (48 to 79 ms of processor time per call); the largest model it tried (350M parameters) was projected
 * at 85% and judged too slow. Below that share, one answer in seven or more arrives too late to count, and the model costs battery for corrections it does not deliver. At or above the
 * threshold the keyboard says nothing.
 */
object ModelSpeed {
    const val MIN_ASKED = 300
    const val MIN_IN_TIME_SHARE = 0.85

    enum class Verdict { TOO_FEW_WORDS, FAST_ENOUGH, SLOW }

    fun verdict(asked: Int, inTime: Int): Verdict = when {
        asked < MIN_ASKED -> Verdict.TOO_FEW_WORDS
        inTime.toDouble() / asked < MIN_IN_TIME_SHARE -> Verdict.SLOW
        else -> Verdict.FAST_ENOUGH
    }

    fun share(asked: Int, inTime: Int): Double = if (asked <= 0) 0.0 else inTime.toDouble() / asked

    /** the counts of the installed model (reset when the file changes: [identity] is [ModelProfiles.activeIdentity]) */
    class Counts(val identity: Long, val asked: Int, val inTime: Int) {
        fun encode() = "$identity:$asked:$inTime"
        companion object {
            fun decode(s: String?): Counts? = s?.split(':')?.takeIf { it.size == 3 }?.let { p ->
                val id = p[0].toLongOrNull() ?: return null; val a = p[1].toIntOrNull() ?: return null; val t = p[2].toIntOrNull() ?: return null
                if (a < 0 || t < 0 || t > a) null else Counts(id, a, t)
            }
        }
    }

    const val PREF = "vb_model_speed"
    private const val FLUSH_EVERY = 10

    private var counts = Counts(0L, 0, 0)
    private var unsaved = 0
    private var store: SwitchStore? = null

    /** reads the stored counts (once the preferences are known) */
    @Synchronized fun attach(s: SwitchStore) { store = s; counts = Counts.decode(s.getText(PREF)) ?: counts }

    /** the model that is installed now ([ModelProfiles.activeIdentity]): other counts are from another file and start again */
    @Synchronized fun current(identity: Long): Counts = if (counts.identity == identity) counts else Counts(identity, 0, 0)

    /** one answer of the model for the installed file: [inTime] whether it was there in time (called from the typing log, main thread) */
    @Synchronized fun note(identity: Long, inTime: Boolean) {
        val c = current(identity)
        counts = Counts(identity, c.asked + 1, c.inTime + if (inTime) 1 else 0)
        if (++unsaved >= FLUSH_EVERY) flush()
    }

    @Synchronized fun flush() { unsaved = 0; store?.putText(PREF, counts.encode()) }

    @Synchronized fun reset() { counts = Counts(0L, 0, 0); unsaved = 0; store?.remove(PREF) }

    /** for tests */
    @Synchronized fun detach() { store = null; counts = Counts(0L, 0, 0); unsaved = 0 }
}

/** The lighter published file than the installed one (the cheapest with a lower relative cost), for the speed notice: null when the installed file is already the lightest or unknown. */
fun lighterThanInstalled(sha256: String, sizeBytes: Long, offers: List<KnownModelFile> = ModelAdvisor.offers()): KnownModelFile? {
    val cost = ModelProfiles.knownFile(sha256, sizeBytes)?.relativeCost ?: return null
    return offers.filter { it.relativeCost!! < cost && it.sha256 != sha256 }.minByOrNull { it.relativeCost!! }
}
