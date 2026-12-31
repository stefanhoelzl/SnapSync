package app.snapsync.domain.event

import kotlin.test.Test
import kotlin.test.assertEquals

/** What an event's stored and served answers name. */
class EventValuesTest {
    @Test
    fun `an event's photos are deleted once the server completed it`() {
        assertEquals(EventPhotos.KEPT, EventPhotos.of(completedAt = null))
        assertEquals(EventPhotos.DELETED, EventPhotos.of(completedAt = "2026-07-21T18:00:00Z"))
    }

    @Test
    fun `a new event is encrypted unless the build asks for plain ones`() {
        assertEquals(NewEventEncryption.ENCRYPTED, NewEventEncryption.of(asksForPlain = false))
        assertEquals(NewEventEncryption.PLAIN, NewEventEncryption.of(asksForPlain = true))
    }

    @Test
    fun `a sealed file is ours only when it names the key at hand`() {
        assertEquals(KeyMatch.OURS, KeyMatch.of(held = EventKeyId("k1"), named = EventKeyId("k1")))
        assertEquals(KeyMatch.OTHER, KeyMatch.of(held = EventKeyId("k1"), named = EventKeyId("k2")))
    }
}
