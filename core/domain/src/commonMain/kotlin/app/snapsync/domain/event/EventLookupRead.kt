package app.snapsync.domain.event

import app.snapsync.domain.service.ServiceFault

/** What the server answered about a joined event, as far as a membership cares. */
sealed interface EventLookupRead {

    /** The event exists, as [event]. [photos] is the server's positive word on them. */
    data class Found(val event: Event, val photos: EventPhotos) : EventLookupRead

    /**
     * The event exists, encrypted as [encryption], but its name is sealed under a key this device does not hold and it
     * knew no name from before ([NameVerdict.Withheld]) — so no [Event] can be built. [photos] is still the
     * server's positive word on them.
     */
    data class Withheld(val encryption: Encryption, val photos: EventPhotos) : EventLookupRead

    /** The server holds no such event — which alone proves nothing: a missing row is no deletion. */
    data object NotFound : EventLookupRead

    /**
     * No answer could be had: offline, a failed request, a reply that could not be read. [fault] is how the service
     * failed, as the member is told it; [retryAfterSeconds], while it is being updated, how long it suggests waiting.
     */
    data class Unanswered(val fault: ServiceFault, val retryAfterSeconds: Long? = null) : EventLookupRead
}

/** The server's word on an event's photos: it holds them, or it deleted them — a completed event's. */
enum class EventPhotos {
    KEPT,
    DELETED,
    ;

    companion object {
        /** From when the server completed the event, if it did. */
        fun of(completedAt: String?): EventPhotos = if (completedAt == null) KEPT else DELETED
    }
}
