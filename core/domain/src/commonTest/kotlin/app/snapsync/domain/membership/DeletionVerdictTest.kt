package app.snapsync.domain.membership

import app.snapsync.domain.event.Encryption
import app.snapsync.domain.event.EventKeyId
import app.snapsync.domain.event.EventLookupRead
import app.snapsync.domain.event.EventPhotos
import app.snapsync.domain.event.anEvent
import app.snapsync.domain.event.ts
import app.snapsync.domain.service.ServiceFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A deletion needs a witness no backend fault can manufacture (capability `manage-membership`). */
class DeletionVerdictTest {

    private val event = anEvent()
    private val beforeDeadline = ts("2026-08-21T18:00:00Z")
    private val afterDeadline = ts("2026-08-21T18:00:01Z")

    private fun found(photos: EventPhotos) = EventLookupRead.Found(event, photos)

    @Test
    fun `the server's word that the event completed confirms it, whenever it comes`() {
        val verdict = assertIs<DeletionVerdict.Confirmed>(
            DeletionVerdict.of(event, found(EventPhotos.DELETED), beforeDeadline),
        )
        assertEquals(event.id, verdict.evidence.event)
    }

    @Test
    fun `an event still on the server is not deleted`() {
        assertEquals(
            DeletionVerdict.NotDeleted(event),
            DeletionVerdict.of(event, found(EventPhotos.KEPT), afterDeadline),
        )
    }

    @Test
    fun `not found confirms it only past the membership's own deadline`() {
        assertEquals(DeletionVerdict.Inconclusive, DeletionVerdict.of(event, EventLookupRead.NotFound, beforeDeadline))
        assertIs<DeletionVerdict.Confirmed>(DeletionVerdict.of(event, EventLookupRead.NotFound, afterDeadline))
    }

    @Test
    fun `a write the server refused because the photos are deleted confirms it, whenever it comes`() {
        assertEquals(event.id, DeletionVerdict.answeredOver(event).evidence.event)
    }

    @Test
    fun `no answer tells nothing`() {
        assertEquals(
            DeletionVerdict.Inconclusive,
            DeletionVerdict.of(event, EventLookupRead.Unanswered(ServiceFault.UNREACHABLE), afterDeadline),
        )
    }

    @Test
    fun `a name withheld tells a membership nothing`() {
        val encryption = Encryption.Encrypted(EventKeyId("0011223344556677"))
        assertEquals(
            DeletionVerdict.Inconclusive,
            DeletionVerdict.of(event, EventLookupRead.Withheld(encryption, EventPhotos.DELETED), beforeDeadline),
        )
        assertEquals(
            DeletionVerdict.Inconclusive,
            DeletionVerdict.of(event, EventLookupRead.Withheld(encryption, EventPhotos.KEPT), afterDeadline),
        )
    }
}
