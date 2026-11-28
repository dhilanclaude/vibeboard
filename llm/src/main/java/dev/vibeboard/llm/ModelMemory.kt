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
    class Probe(val availableBytes: Long, val lowRam: Boolean = false)

    /** the runtime, the context buffers and the compute threads' scratch space, on top of the file */
    const val OVERHEAD_BYTES = 128L shl 20
    /** a file larger than this on a low-memory device always gets a warning */
    const val LOW_RAM_WARN_BYTES = 200L shl 20

    /** the memory a load of a file of [fileBytes] needs: the file (mapped), a quarter more for the buffers that scale with it, and [OVERHEAD_BYTES] */
    fun neededBytes(fileBytes: Long): Long = fileBytes + fileBytes / 4 + OVERHEAD_BYTES

    fun decide(fileBytes: Long, probe: Probe): Verdict = decide(fileBytes, probe.availableBytes, probe.lowRam)

    /** [availableBytes] below 0: unknown, no objection */
    fun decide(fileBytes: Long, availableBytes: Long, lowRam: Boolean = false): Verdict {
        if (availableBytes < 0 || fileBytes <= 0) return Verdict.OK
        val need = neededBytes(fileBytes)
        return when {
            need > availableBytes -> Verdict.REFUSE
            need > availableBytes / 10 * 7 || (lowRam && fileBytes > LOW_RAM_WARN_BYTES) -> Verdict.WARN
            else -> Verdict.OK
        }
    }
}
