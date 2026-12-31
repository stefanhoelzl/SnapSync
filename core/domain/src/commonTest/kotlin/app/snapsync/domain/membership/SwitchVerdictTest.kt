package app.snapsync.domain.membership

import app.snapsync.domain.event.Encryption
import app.snapsync.domain.event.EventLookupRead
import app.snapsync.domain.event.EventPhotos
import app.snapsync.domain.event.MemberCounts
import app.snapsync.domain.receiving.HeldPosition
import app.snapsync.domain.receiving.active
import app.snapsync.domain.service.ServiceFault
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Opening another event's invite (decision record `changes/back-dated-events`, D8; capability `manage-membership`). */
class SwitchVerdictTest {

    private val joined = active()
    private val everyoneShared = SwitchFacts.EveryoneShared(joined)

    @Test
    fun `an invite that cannot be joined never leaves, whatever the joined event`() {
        listOf(SwitchFacts.Deleted, SwitchFacts.Undecided, everyoneShared).forEach { current ->
            assertEquals(SwitchVerdict.Stay, SwitchVerdict.of(current, HeldPosition.Holds(3), InviteFact.NotJoinable))
        }
    }

    @Test
    fun `an invite the read could not tell about asks`() {
        assertEquals(
            SwitchVerdict.Ask,
            SwitchVerdict.of(SwitchFacts.Deleted, HeldPosition.Holds(3), InviteFact.Unknown),
        )
    }

    @Test
    fun `a joinable invite leaves quietly only when leaving loses nothing`() {
        assertEquals(SwitchVerdict.Quiet, SwitchVerdict.of(SwitchFacts.Deleted, null, InviteFact.Joinable))
        assertEquals(
            SwitchVerdict.Quiet,
            SwitchVerdict.of(everyoneShared, HeldPosition.Holds(3), InviteFact.Joinable),
        )
        assertEquals(
            SwitchVerdict.Ask,
            SwitchVerdict.of(everyoneShared, HeldPosition.Lacks, InviteFact.Joinable),
        )
        assertEquals(SwitchVerdict.Ask, SwitchVerdict.of(everyoneShared, null, InviteFact.Joinable))
        assertEquals(
            SwitchVerdict.Ask,
            SwitchVerdict.of(SwitchFacts.Undecided, HeldPosition.Holds(3), InviteFact.Joinable),
        )
    }

    @Test
    fun `only an ended event everyone shared asks what this device holds of it`() {
        assertEquals(joined, assertIs<ReceivedCheck.Of>(everyoneShared.receivedCheck).joined)
        assertEquals(ReceivedCheck.NotNeeded, SwitchFacts.Deleted.receivedCheck)
        assertEquals(ReceivedCheck.NotNeeded, SwitchFacts.Undecided.receivedCheck)
    }

    @Test
    fun `the server's read decides deleted, everyone shared, or nothing`() {
        assertEquals(SwitchFacts.Deleted, read(MemberCounts(3, 3, 0), EventPhotos.DELETED))
        assertEquals(everyoneShared, read(MemberCounts(3, 3, 0)))
        assertEquals(SwitchFacts.Undecided, read(MemberCounts(3, 2, 1)))
        assertEquals(SwitchFacts.Undecided, read(MemberCounts(3, 3)))
        assertEquals(SwitchFacts.Undecided, read(null), "no counts")
    }

    @Test
    fun `a read that found no event it can name decides nothing`() {
        for (read in listOf(
            EventLookupRead.Withheld(Encryption.Plain, EventPhotos.DELETED),
            EventLookupRead.NotFound,
            EventLookupRead.Unanswered(ServiceFault.TROUBLE),
        )) {
            assertEquals(SwitchFacts.Undecided, SwitchFacts.of(joined, read), "$read")
        }
    }

    private fun read(members: MemberCounts?, photos: EventPhotos = EventPhotos.KEPT): SwitchFacts =
        SwitchFacts.of(joined, EventLookupRead.Found(joined.event.copy(members = members), photos))
}
