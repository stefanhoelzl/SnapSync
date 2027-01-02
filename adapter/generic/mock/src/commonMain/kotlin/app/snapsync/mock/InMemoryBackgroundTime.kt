@file:OptIn(ExperimentalAtomicApi::class)

package app.snapsync.mock

import app.snapsync.inbound.Running
import app.snapsync.levers.WorldEvent
import app.snapsync.ports.BackgroundTime
import app.snapsync.ports.BackgroundTimeHold
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * One hold the system has granted, as the system's own table shows it: the label it was begun with, and the
 * expiration handler it holds for it. [expire] is what the operating system does when this hold's time is up — it
 * invokes the handler, at most once, and does **not** end the hold (the holder must).
 */
class HeldBackgroundTime internal constructor(val label: String, private val expiry: Running) {
    private val expired = AtomicBoolean(false)

    /** The operating system's expiry for this hold: the handler runs once, however often this is called. */
    fun expire() {
        if (expired.compareAndSet(expectedValue = false, newValue = true)) expiry.expire()
    }
}

/**
 * An honest in-memory [BackgroundTime] over the caller's [held] cell — the system's table of outstanding holds and
 * their expiration handlers, which is all `UIApplication` keeps for them. [begin] adds an entry and [end] removes
 * that entry exactly once, so a world or a test observes what the process holds by reading the cell, and plays the
 * operating system by calling an entry's [HeldBackgroundTime.expire] — the lever lives with whoever owns the cell,
 * never on this double (`docs/testing.md`, "Mocks", `BackgroundTimeContract`).
 */
internal class InMemoryBackgroundTime(
    private val held: MutableStateFlow<List<HeldBackgroundTime>>,
    /** Set when the system has no time left to give: it refuses the next hold asked for, and clears this. */
    private val refusing: MutableStateFlow<Boolean> = MutableStateFlow(false),
    /** Told each hold begun and ended, as the system's table records it. */
    private val watcher: OsWatcher = OsWatcher {},
) : BackgroundTime {
    override fun begin(label: String, expiry: Running): BackgroundTimeHold {
        if (refusing.getAndUpdate { false }) {
            // A refusal is an immediate expiry, as the port says, and the system's table never lists the hold.
            expiry.expire()
            return Refused
        }
        val entry = HeldBackgroundTime(label, expiry)
        held.update { it + entry }
        watcher.told(WorldEvent.HoldBegun(label))
        return Hold(entry)
    }

    /** A hold the system never granted: there is nothing to end. */
    private object Refused : BackgroundTimeHold {
        override fun end() = Unit
    }

    private inner class Hold(private val entry: HeldBackgroundTime) : BackgroundTimeHold {
        private val ended = AtomicBoolean(false)

        override fun end() {
            if (ended.compareAndSet(
                    expectedValue = false,
                    newValue = true,
                )
            ) {
                held.update { table -> table.filterNot { it === entry } }
                watcher.told(WorldEvent.HoldEnded(entry.label))
            }
        }
    }
}
