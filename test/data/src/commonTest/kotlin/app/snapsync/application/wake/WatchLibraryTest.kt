package app.snapsync.application.wake

import app.snapsync.application.EntryPointCall
import app.snapsync.application.membership.Device
import app.snapsync.application.membership.EnterMembership
import app.snapsync.data.gallery.GrantRead
import app.snapsync.data.membership.MembershipRepository
import app.snapsync.data.membership.enrolled
import app.snapsync.data.membership.event
import app.snapsync.data.membership.share
import app.snapsync.data.wake.WakeArming
import app.snapsync.domain.membership.DeletionVerdict
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MintsEnrolled
import app.snapsync.domain.sharing.Direction
import app.snapsync.domain.wake.LibraryWatch
import app.snapsync.inbound.CompositionOnly
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.ScheduleResult
import app.snapsync.ports.Wake
import app.snapsync.ports.WakeHandlers
import app.snapsync.ports.WakeId
import app.snapsync.ports.WakeTrigger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Who the library-change wake is asked for: a member whose new photos a wake could share. */
@OptIn(EntryPointCall::class, MintsEnrolled::class)
class WatchLibraryTest {

    private class LibraryWake : Wake {
        val requests = mutableListOf<WakeId>()

        @CompositionOnly
        override fun inbound(handlers: WakeHandlers) = Unit

        override suspend fun schedule(id: WakeId, trigger: WakeTrigger): ScheduleResult {
            requests += id
            return ScheduleResult.Scheduled
        }

        override fun cancel(id: WakeId) = Unit
    }

    private val device = Device()
    private val wake = LibraryWake()
    private val grant = MutableStateFlow(LibraryGrant.GRANTED)

    private fun watching(membership: MembershipRepository = device.membership) =
        WatchLibrary(WakeArming(wake), membership, GrantRead(grant))

    private suspend fun joined(direction: Direction = Direction.Both): Membership.Active {
        val held = event().let { Membership.Active(it, share(it, direction)) }
        EnterMembership(device.membership)(enrolled(held))
        return held
    }

    private suspend fun assertNotAsked() {
        assertEquals(LibraryWatch.NONE, watching()())
        assertEquals(emptyList(), wake.requests)
    }

    @Test
    fun `a sharing member is watched for under a full and a partial grant`() = runTest {
        joined()
        for (access in listOf(LibraryGrant.GRANTED, LibraryGrant.LIMITED)) {
            grant.value = access
            assertEquals(LibraryWatch.STANDING, watching()())
        }
        assertEquals(listOf(WakeId.LibraryChanged, WakeId.LibraryChanged), wake.requests)
    }

    @Test
    fun `a member who gives no photo access is not watched for`() = runTest {
        joined()
        grant.value = LibraryGrant.DENIED
        assertNotAsked()
    }

    @Test
    fun `a member who only receives is not watched for`() = runTest {
        joined(Direction.DownloadOnly)
        assertNotAsked()
    }

    @Test
    fun `a member whose event's photos are deleted is not watched for`() = runTest {
        device.membership.markDeleted(joined(), DeletionVerdict.answeredOver(event()).evidence)
        assertNotAsked()
    }

    @Test
    fun `a device that is not joined is not watched for`() = runTest {
        device.membership.reload()
        assertNotAsked()
    }

    @Test
    fun `a membership that cannot be read is watched for - it is not known to be over`() = runTest {
        joined()
        device.databases.lock()
        assertEquals(LibraryWatch.STANDING, watching(MembershipRepository(device.shared))())
    }
}
