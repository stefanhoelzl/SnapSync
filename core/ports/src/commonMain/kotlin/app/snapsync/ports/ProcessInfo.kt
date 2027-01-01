package app.snapsync.ports

/**
 * What the operating system says about this process right now — ONE external system,
 * the OS's view of the running process.
 *
 * [memoryFootprint]: what the platform charges this process for in memory right now. The app records it as it
 * settles in the background, for the process-metric report that later says a suspended app was ended for memory.
 * `null` where nothing is answered.
 */
interface ProcessInfo : Port {
    /** This process's own memory accounting, or `null` where the platform's is not read. Any thread; never blocks. */
    fun memoryFootprint(): ProcessMemory?
}

/** A process's memory, in bytes, as the platform accounts for it. */
data class ProcessMemory(
    /** What the platform charges this process for — the figure a memory-pressure exit is decided on. */
    val footprintBytes: Long,
    /** The highest footprint this process has reached in its life, or `null` where the platform does not say. */
    val peakBytes: Long? = null,
    /** How far the process is from its own memory limit, or `null` where the platform does not say. */
    val headroomBytes: Long? = null,
)
