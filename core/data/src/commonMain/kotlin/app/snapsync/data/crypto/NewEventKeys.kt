package app.snapsync.data.crypto

import app.snapsync.domain.event.IdentifiedKey
import app.snapsync.ports.BuildInfo
import app.snapsync.ports.NewEvents

/**
 * **Whether a new event is encrypted, and its key**: a fresh key for every event of a build that creates encrypted ones
 * ([BuildInfo.newEvents]), and none for a plain event. Asked once per create.
 */
class NewEventKeys(private val ids: EventKeyIds, private val build: BuildInfo) {
    fun forNewEvent(): NewEventKey = when (build.newEvents) {
        NewEvents.PLAIN -> NewEventKey.Plain
        NewEvents.ENCRYPTED -> NewEventKey.Encrypted(ids.mint())
    }
}

/** A new event's encryption. */
sealed interface NewEventKey {
    data object Plain : NewEventKey

    /** Encrypted under [key], made here, on the creating device. */
    class Encrypted(val key: IdentifiedKey) : NewEventKey
}
