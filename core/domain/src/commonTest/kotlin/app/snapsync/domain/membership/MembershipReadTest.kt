package app.snapsync.domain.membership

import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.event.anEvent
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.CaptureRange
import app.snapsync.domain.sharing.CaptureRangeVerdict
import app.snapsync.domain.sharing.Direction
import app.snapsync.testids.testEventId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

/** The one read of this device's membership: held, not held on the store's word, or not readable now. */
@OptIn(MintsConfirmedNotJoined::class)
class MembershipReadTest {
    private val event = anEvent()
    private val membership = Membership.Active(
        event,
        Share(
            assertIs<CaptureRangeVerdict.Ok>(
                CaptureRange.of(
                    CaptureCutoff(event.range.start.at),
                    CaptureCeiling(event.range.end.at),
                    event.range.start,
                    event.range.end,
                ),
            ).range,
            Direction.Both,
            album = AlbumChoice.LibraryOnly,
        ),
    )

    @Test
    fun `a read carries what it found`() {
        assertSame(membership, MembershipRead.Joined(membership).membership)
        val evidence = ConfirmedNotJoined()
        assertSame(evidence, MembershipRead.NotJoined(evidence).evidence)
    }

    @Test
    fun `an unreadable membership says why`() {
        val unreadable = listOf(MembershipRead.Unavailable("locked"), MembershipRead.Refused("inverted"))
        assertEquals(listOf("locked", "inverted"), unreadable.map(MembershipRead.Unreadable::detail))
    }

    @Test
    fun `an event about to be joined finds none, its own, another's, or a store it cannot read`() {
        val held = MembershipRead.Joined(membership)
        assertEquals(HeldMembership.SAME, HeldMembership.of(held, event.id))
        assertEquals(HeldMembership.OTHER, HeldMembership.of(held, testEventId("other")))
        assertEquals(HeldMembership.NONE, HeldMembership.of(MembershipRead.NotJoined(ConfirmedNotJoined()), event.id))
        assertEquals(
            HeldMembership.NONE,
            HeldMembership.of(MembershipRead.Refused("inverted"), event.id),
            "the join replaces a row this build refuses",
        )
        assertEquals(HeldMembership.UNREADABLE, HeldMembership.of(MembershipRead.Unavailable("locked"), event.id))
    }

    @Test
    fun `a membership is active until its event's photos are deleted`() {
        assertIs<Membership.Active>(Membership.of(event, membership.share, deleted = false))
        assertIs<Membership.Deleted>(Membership.of(event, membership.share, deleted = true))
    }
}
