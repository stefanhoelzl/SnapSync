@file:OptIn(MintsShownInvite::class)

package app.snapsync.presentation

import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.presentation.JoinedLayer.shown
import app.snapsync.testids.testEventId
import app.snapsync.ui.state.AlbumHolds
import app.snapsync.ui.state.JoinPhase
import app.snapsync.ui.state.JoinStage
import app.snapsync.ui.state.JoinedSurface
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.MintsShownInvite
import app.snapsync.ui.state.PendingSwitch
import app.snapsync.ui.state.RangeChoice
import app.snapsync.ui.state.RangeView
import app.snapsync.ui.state.ShareCount
import app.snapsync.ui.state.ShownInvite
import app.snapsync.ui.state.SyncHealth
import app.snapsync.ui.state.UiState
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** What a bug report calls the screen it was sent from (capability `privacy-security`). */
class ReportedScreenTest {

    private val clock =
        CutoffFormatter(now = instants({ Instant.parse("2026-07-09T10:00:00Z") }), zone = TimeZone.UTC)
    private val loadFailed = PendingSwitch(EVENT, JoinPhase.LoadFailed)

    @Test
    fun `a join is named with its phase`() = assertEquals(
        "JoiningEvent:Loading",
        reported(Layer.JoiningEvent(EVENT, JoinStage.Unloaded(JoinPhase.Loading))),
    )

    @Test
    fun `the joined screen is named for what covers it`() {
        assertEquals("Joined", reported(joined()))
        assertEquals("Switch:LoadFailed", reported(joined(switch = loadFailed)))
        assertEquals("Reconfigure", reported(joined(surface = JoinedSurface.Reconfigure(range))))
    }

    @Test
    fun `the settings cover a pending switch too`() = assertEquals(
        "Reconfigure",
        reported(joined(switch = loadFailed, surface = JoinedSurface.Reconfigure(range))),
    )

    @Test
    fun `every other screen is named by its layer`() {
        assertEquals("CreateEvent", reported(createLayerAt(clock)))
        assertEquals("CreatingEvent", reported(Layer.CreatingEvent))
        assertEquals("UpdateRequired", reported(Layer.UpdateRequired()))
        assertEquals("MembershipUnreadable", reported(Layer.MembershipUnreadable(retrying = false)))
    }

    private fun reported(layer: Layer) = ReportedScreen.of(UiState(layer))

    private fun joined(switch: PendingSwitch? = null, surface: JoinedSurface = JoinedSurface.Status) = Layer.Joined(
        membership = TestMembership(
            eventId = testEventId(EVENT),
            name = "Anna's Birthday",
            minPhotoDate = CaptureCutoff(timestamp("2026-07-06T14:32:11Z")),
            maxPhotoDate = CaptureCeiling(timestamp("2026-07-13T14:32:11Z")),
            endsAt = EventEnd(timestamp("2099-12-31T00:00:00Z")),
            deletesAt = DeletesAt(timestamp("2099-12-31T00:00:00Z")),
        ).shown(),
        inviteUrl = ShownInvite("https://snapsync.stho.net/e/x"),
        health = SyncHealth.InSync,
        today = LocalDate(2026, 7, 9),
        pendingSwitch = switch,
        surface = surface,
    )

    private val range = RangeView(
        shareOn = true,
        receiveOn = true,
        saveToAlbum = true,
        albumHolds = AlbumHolds.SHARED_AND_RECEIVED,
        preset = RangeChoice.EVENT_START,
        from = LocalDateTime(2026, 7, 6, 14, 0),
        until = LocalDateTime(2026, 7, 13, 14, 0),
        windowStart = LocalDateTime(2026, 7, 6, 14, 0),
        windowEnd = LocalDateTime(2026, 7, 13, 14, 0),
        nowAvailable = true,
        today = LocalDate(2026, 7, 9),
        commitEnabled = true,
        shareCount = ShareCount.Unavailable,
        sharesSelection = false,
    )

    private companion object {
        const val EVENT = "5b6f0c62-3f4a-4a1e-9a2d-8f0a1b2c3d4e"
    }
}
