package app.snapsync.format

import app.snapsync.domain.event.EventId
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * **The manifest record as 0.4 kept it** — `"<eventId> <manifest json>"`, what the device last published — read by the
 * one-time copy into the shared database (`LegacyRecords`; a shim, `PENDING_CLEANUPS.md`), and gone with it. Total:
 * never throws.
 */
object LegacyManifestText {
    fun decode(text: String): LegacyManifestDecode {
        val manifest = text.substringAfter(' ', "")
        val record = parsed(manifest) as? JsonObject ?: return LegacyManifestDecode.Unparsed
        val version = (record["version"] as? JsonPrimitive)?.longOrNull ?: return LegacyManifestDecode.Unparsed
        val assets = record["assets"] as? JsonArray ?: return LegacyManifestDecode.Unparsed
        val event = EventId.parse(text.substringBefore(' ')) ?: return LegacyManifestDecode.NoEvent
        return LegacyManifestDecode.Valid(event, version, manifest, assets.size.toLong())
    }

    private fun parsed(text: String) = try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        null
    }
}

/** What [LegacyManifestText.decode] found. */
sealed interface LegacyManifestDecode {
    /** [event]'s [manifest] as published, its [version] and how many [assets] it declares. */
    data class Valid(val event: EventId, val version: Long, val manifest: String, val assets: Long) :
        LegacyManifestDecode

    /** The manifest does not read as one. */
    data object Unparsed : LegacyManifestDecode

    /** It reads, and names no event. */
    data object NoEvent : LegacyManifestDecode
}
