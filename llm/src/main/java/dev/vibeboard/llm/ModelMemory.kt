// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/**
 * Whether a model file fits in the memory the device has free now. The loader maps the file and adds the context buffers, the compute threads' scratch
 * space and the runtime; a file that does not fit gets the keyboard process killed by the system while it loads, and the kill repeats at every load.
 * Pure: the numbers come from the caller (ActivityManager.MemoryInfo: available memory, isLowRamDevice), so that the rule has a unit test.
 */
object ModelMemory {
    enum class Verdict {
        /** it fits with room to spare */
        OK,
        /** it fits, but not by much (or the device is a low-memory one): the model screen says so, the load goes ahead */
        WARN,
        /** it does not fit in the free memory: no load is tried (again later: the free memory changes) */
        REFUSE,
    }

    /** What the device reports at one moment. */
    class Probe(val availableBytes: Long, val lowRam: Boolean = false, val totalBytes: Long = -1L)

    /** the runtime, the context buffers and the compute threads' scratch space, on top of the file */
    const val OVERHEAD_BYTES = 128L shl 20
    /** a file larger than this on a low-memory device always gets a warning */
    const val LOW_RAM_WARN_BYTES = 200L shl 20

    /** the memory a load of a file of [fileBytes] needs: the file (mapped), a quarter more for the buffers that scale with it, and [OVERHEAD_BYTES] */
    fun neededBytes(fileBytes: Long): Long = fileBytes + fileBytes / 4 + OVERHEAD_BYTES

    fun decide(fileBytes: Long, probe: Probe): Verdict = decide(fileBytes, probe.availableBytes, probe.lowRam, probe.totalBytes)

    /**
     * [availableBytes] below 0: unknown, no objection. A reading of 0, or one larger than the phone's total memory ([totalBytes], -1 unknown), is not believable (some system images
     * report 0 free memory on a phone with gigabytes free): it never blocks, it only warns (the model may be slow or be unloaded). What is certain refuses: a file larger than the
     * phone's total memory. Only a believable reading below what the load needs refuses the LOAD (tried again later; importing is never blocked by memory).
     */
    fun decide(fileBytes: Long, availableBytes: Long, lowRam: Boolean = false, totalBytes: Long = -1L): Verdict {
        if (fileBytes <= 0) return Verdict.OK
        if (totalBytes > 0 && fileBytes > totalBytes) return Verdict.REFUSE
        if (availableBytes < 0) return Verdict.OK
        if (availableBytes == 0L || (totalBytes > 0 && availableBytes > totalBytes)) return Verdict.WARN
        val need = neededBytes(fileBytes)
        return when {
            need > availableBytes -> Verdict.REFUSE
            need > availableBytes / 10 * 7 || (lowRam && fileBytes > LOW_RAM_WARN_BYTES) -> Verdict.WARN
            else -> Verdict.OK
        }
    }
}
