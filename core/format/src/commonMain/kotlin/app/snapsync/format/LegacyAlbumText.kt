package app.snapsync.format

import app.snapsync.domain.album.AlbumFill
import app.snapsync.domain.album.EventAlbumId
import app.snapsync.domain.event.EventId
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * **The event-album map as 0.4 kept it** — a JSON object of event to album, and a JSON array of the events whose album
 * was filled — read by the one-time copy into the shared database (`LegacyRecords`; a shim, `PENDING_CLEANUPS.md`), and
 * gone with it. An entry naming no event is dropped, and a text that does not read holds nothing: an album is found
 * again by name at the next placement. Total: never throws.
 */
object LegacyAlbumText {
    /** The albums in [map], each filled when [filled] names its event; `null` for a text never stored. */
    fun decode(map: String?, filled: String?): List<LegacyAlbum> {
        val filledEvents = events(filled)
        return albums(map).mapNotNull { (key, album) -> albumOf(key, album, AlbumFill.of(key in filledEvents)) }
    }

    private fun albumOf(key: String, album: String, fill: AlbumFill): LegacyAlbum? {
        val event = EventId.parse(key) ?: return null
        return LegacyAlbum(event, EventAlbumId(album), fill)
    }

    /** Whole or not at all: an entry that is no text makes the map unreadable, as it always did. */
    private fun albums(text: String?): Map<String, String> {
        val map = text?.let(::parsed) as? JsonObject ?: return emptyMap()
        return map.mapValues { (_, album) -> textOf(album) ?: return emptyMap() }
    }

    private fun events(text: String?): Set<String> {
        val events = text?.let(::parsed) as? JsonArray ?: return emptySet()
        return events.mapTo(HashSet()) { textOf(it) ?: return emptySet() }
    }

    private fun textOf(element: JsonElement): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun parsed(text: String): JsonElement? = try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        null
    }
}

/** An event's album as 0.4 kept it, and whether it had held a photo. */
data class LegacyAlbum(val event: EventId, val album: EventAlbumId, val fill: AlbumFill)
