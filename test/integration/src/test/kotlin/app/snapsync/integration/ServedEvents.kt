package app.snapsync.integration

// An event as the service serves it, written out for the one field a behaviour spoils (`backend.answer`).

/** The default event's range, as the service serves it: instants. */
const val SERVED_START = "2026-05-15T00:00:00Z"
const val SERVED_END = "2026-06-14T00:00:00Z"

/** What `createEvent` and `changeEvent` answer of [event]. */
fun served(
    event: String,
    name: String? = Defaults.EVENT_NAME,
    sealedMeta: String? = null,
    keyId: String? = null,
): String =
    "{${fields(event, name, sealedMeta, keyId)}}"

/** What `getEvent` answers of [event]: the event, and its members. */
fun details(
    event: String,
    name: String? = Defaults.EVENT_NAME,
    sealedMeta: String? = null,
    keyId: String? = null,
    startsAt: String = SERVED_START,
    endsAt: String = SERVED_END,
    openUntil: String = SERVED_END,
    deletesAt: String = "2026-07-30T00:00:00Z",
): String = "{${fields(event, name, sealedMeta, keyId, startsAt, endsAt, openUntil, deletesAt)}," +
    """"members":{"active":1,"final":0,"waiting":0}}"""

private fun fields(
    event: String,
    name: String?,
    sealedMeta: String?,
    keyId: String?,
    startsAt: String = SERVED_START,
    endsAt: String = SERVED_END,
    openUntil: String = SERVED_END,
    deletesAt: String = "2026-07-30T00:00:00Z",
): String = listOf(
    "eventId" to event,
    "name" to name,
    "sealedMeta" to sealedMeta,
    "createdAt" to SERVED_START,
    "startsAt" to startsAt,
    "endsAt" to endsAt,
    "openUntil" to openUntil,
    "deletesAt" to deletesAt,
    "closedAt" to null,
    "completedAt" to null,
    "keyId" to keyId,
).joinToString(",") { (field, value) -> "\"$field\":${value?.let { "\"$it\"" }}" }
