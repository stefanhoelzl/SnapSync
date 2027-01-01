package app.snapsync.mock

import app.snapsync.ports.ProcessInfo
import app.snapsync.ports.ProcessMemory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** An honest in-memory [ProcessInfo]: answers the footprint the caller's cell holds, read as the app records it. */
internal class InMemoryProcessInfo(
    private val footprint: StateFlow<ProcessMemory?> = MutableStateFlow(DEFAULT_FOOTPRINT),
) : ProcessInfo {
    override fun memoryFootprint(): ProcessMemory? = footprint.value
}

/** A plausible small app: what a mock process reads until an operator sets otherwise. */
internal val DEFAULT_FOOTPRINT =
    ProcessMemory(footprintBytes = 40_000_000, peakBytes = 60_000_000, headroomBytes = 1_400_000_000)
