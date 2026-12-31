package app.snapsync.format

import app.snapsync.domain.event.EventId

/**
 * **The pending leaves as 0.4 kept them** — one per line, `"<eventId>"` or `"<eventId> received"` — read by the
 * one-time copy into the shared database (`LegacyRecords`; a shim, `PENDING_CLEANUPS.md`), and gone with it. Whether a
 * leave had received everything is no longer kept, and a line naming no event is dropped.
 */
object LegacyLeavesText {
    fun decode(text: String): List<EventId> = text.lines().map(String::trim).filter { it.isNotEmpty() }
        .mapNotNull { EventId.parse(it.substringBefore(' ')) }
}
