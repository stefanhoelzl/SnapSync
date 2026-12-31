package app.snapsync.domain.request

import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.event.CreationAnswer
import app.snapsync.domain.event.EventKey
import app.snapsync.domain.event.MakesEventKey
import app.snapsync.domain.event.anEvent
import app.snapsync.domain.invite.InviteLink
import app.snapsync.domain.invite.InviteText
import app.snapsync.domain.invite.MintsInviteText
import app.snapsync.domain.invite.RendersInvite
import app.snapsync.domain.membership.InviteFact
import app.snapsync.domain.membership.JoinChoice
import app.snapsync.domain.membership.ShareChoice
import app.snapsync.domain.mobiledata.MobileDataChoice
import app.snapsync.domain.report.ReportAnswer
import app.snapsync.domain.report.ReportContext
import app.snapsync.domain.report.ReportOrigin
import app.snapsync.domain.service.ServiceFault
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.Direction
import app.snapsync.domain.version.Store
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A request carries what the member asked for, under the id its answer is read by. */
@OptIn(MakesEventKey::class, MintsInviteText::class, RendersInvite::class)
class RequestsTest {
    private val id = RequestId(7)
    private val event = anEvent()
    private val join = JoinChoice(
        event,
        InviteLink(event.id, key = null),
        CaptureCutoff(event.range.start.at),
        CaptureCeiling(event.range.end.at),
        Direction.Both,
        album = AlbumChoice.SaveToAlbum,
    )
    private val share = ShareChoice(event.id, join.from, join.until, Direction.DownloadOnly, AlbumChoice.LibraryOnly)
    private val key = EventKey.of(ByteArray(EventKey.LENGTH) { 1 })!!

    @Test
    fun `a membership's requests carry their id and what was asked`() {
        assertEquals(id to join, JoinRequest(id, join).let { it.id to it.choice })
        assertEquals(id to share, SettingsRequest(id, share).let { it.id to it.choice })
        val rename = RenameRequest(id, event.id, event.name)
        assertEquals(Triple(id, event.id, event.name), Triple(rename.id, rename.event, rename.name))
        assertEquals(id to InviteFact.Unknown, SwitchRequest(id, InviteFact.Unknown).let { it.id to it.invite })
        assertEquals(id to key, KeyRestoreRequest(id, key).let { it.id to it.key })
        val wifi = MobileDataRequest(id, MobileDataChoice.WIFI_ONLY)
        assertEquals(id to MobileDataChoice.WIFI_ONLY, wifi.id to wifi.choice)
        assertEquals(id, MembershipReadRequest(id).id)
    }

    @Test
    fun `the platform's and the report's requests carry what was asked`() {
        val share = ShareRequest(InviteText("https://snapsync.app/join"), "Party")
        assertEquals("https://snapsync.app/join" to "Party", share.text.raw to share.title)
        val store = Store("App Store", "https://apps.apple.com/app")
        assertEquals(store, AppLinkRequest.StorePage(store).store)
        assertEquals(OwnPage.PRIVACY_POLICY, AppLinkRequest.SitePage(OwnPage.PRIVACY_POLICY).page)
        val page = AppLinkRequest.SitePage(OwnPage.WEBSITE)
        val open = OpenLinkRequest(id, page)
        assertEquals(id to page, open.id to open.link)
        assertEquals(listOf("OPENED", "NOT_OPENED"), LinkAnswer.entries.map { it.name }, "a page opened, or not")
        val report = ReportRequest(id, "stuck", ReportContext("Joined"))
        assertEquals(id to "stuck", report.id to report.note)
        assertEquals(ReportContext("Joined", emptyMap(), ReportOrigin.MENU), report.context)
        assertEquals("Joined", report.context.screen)
        assertEquals(emptyMap(), report.context.shown)
        assertEquals(ReportOrigin.MENU, report.context.origin)
        assertEquals(listOf("SENT", "SAVED", "NOT_SENT"), ReportAnswer.entries.map { it.name })
    }

    @Test
    fun `a create's answer is the minted event with its key, or what refused it`() {
        val created = CreationAnswer.Created(event.id, key)
        assertEquals(event.id to key, created.eventId to created.key)
        assertEquals(ServiceFault.UPDATING, CreationAnswer.Failed(ServiceFault.UPDATING).fault)
        assertEquals(
            setOf("InvalidName", "InvalidWindow", "Unverified"),
            setOf(
                CreationAnswer.InvalidName,
                CreationAnswer.InvalidWindow,
                CreationAnswer.Unverified,
            ).map { "$it" }.toSet(),
        )
    }

    @Test
    fun `a create request carries the event's name, range and open-until`() {
        val request = CreateRequest(id, event.name, event.range.start, event.range.end, openUntil = null, zone = "UTC")
        assertEquals(event.name, request.name)
        assertEquals(event.range.start to event.range.end, request.startsAt to request.endsAt)
        assertNull(request.openUntil)
    }
}
