package app.snapsync.data.upload

import app.snapsync.domain.upload.TransferEnd
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * **The ends a session told before their transfer's row was recorded requested.** The row is recorded once the session
 * accepted the transfer, never before (write-after-act) — so a transfer that ends at once, as one does on a phone
 * without a network, is told of while its row still needs a job, and an end applies to a requested row only. Recorded
 * there it moved nothing, and the row then waited for ever on a transfer that was gone (SNAPSYNC-82). Such an end is
 * held here instead, by the transfer's tag.
 *
 * A held landing is the create's to record, at once. A held failure stays until the next wake returns its row
 * ([LostTransfers]): returned at once it would be created again at once, for as long as the phone has no network, and
 * keep the photos behind it waiting.
 *
 * In memory: a process that dies here leaves a requested row, which [LostTransfers] finds where the session's transfers
 * die with the process. Told from the session's thread while a create runs on another, so every step is atomic.
 */
class EarlyEnds {
    private val held = MutableStateFlow(Held(emptySet(), emptyMap()))

    /** The transfer tagged [tag] is about to be made: an end told from here on is held. */
    fun making(tag: String) = held.update { Held(it.making + tag, it.ends - tag) }

    /** The transfer tagged [tag] [ended]: whether that is held, its row not recorded yet. */
    fun holds(tag: String, ended: TransferEnd): Boolean = tag in held.getAndUpdate { it.told(tag, ended) }.making

    /** [tag]'s row is recorded: whether a landing was held for it. A failure stays held for [failed]. */
    fun landed(tag: String): Boolean = held.getAndUpdate { it.recorded(tag) }.landed(tag)

    /** The tags whose failure is held, handed over: they are held no longer. */
    fun failed(): Set<String> = held.getAndUpdate { Held(it.making, emptyMap()) }.ends.keys

    /** The tags being [making], and the [ends] told of them and of the failed ones since. */
    private class Held(val making: Set<String>, val ends: Map<String, TransferEnd>) {
        fun told(tag: String, ended: TransferEnd): Held = when (tag in making) {
            true -> Held(making, ends + (tag to ended))
            false -> this
        }

        fun landed(tag: String): Boolean = ends[tag] == TransferEnd.LANDED

        fun recorded(tag: String): Held = when (landed(tag)) {
            true -> Held(making - tag, ends - tag)
            false -> Held(making - tag, ends)
        }
    }
}
