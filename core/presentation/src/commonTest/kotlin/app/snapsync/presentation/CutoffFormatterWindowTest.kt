package app.snapsync.presentation

import app.snapsync.domain.event.EventWindow
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * The create screen's range limit (capability `create-event`: no range longer than 30 days). The bound
 * is the deployment's own `eventWindowMaxSeconds`, and it is measured the way the backend measures it —
 * in seconds between the two UTC instants the create sends — not in wall-clock days.
 */
class CutoffFormatterWindowTest {

    private val now = { Instant.parse("2026-07-14T18:00:00Z") }

    private val berlin = TimeZoneContext.System.get("Europe/Berlin")

    @Test
    fun `the generated limit is the 30 days the specs promise`() {
        assertEquals(30.days.inWholeSeconds, EventWindow.MAX.inWholeSeconds)
    }

    @Test
    fun `a local pick converts to the corresponding UTC cutoff`() {
        // 16:32:11 local in CEST (UTC+2, July) is 14:32:11 UTC.
        val local = LocalDateTime(2026, 7, 6, 16, 32, 11)
        val f = CutoffFormatter(instants(now), berlin)
        assertEquals(timestamp("2026-07-06T14:32:11Z"), f.toCutoff(local))
    }

    @Test
    fun `the latest end is exactly the window after the start`() {
        val f = CutoffFormatter(instants(now), TimeZone.UTC)
        val from = LocalDateTime(2026, 7, 14, 18, 0)
        assertEquals(LocalDateTime(2026, 8, 13, 18, 0), f.latestEnd(from))
        assertTrue(f.fitsEventWindow(from, LocalDateTime(2026, 8, 13, 18, 0)))
        assertFalse(f.fitsEventWindow(from, LocalDateTime(2026, 8, 13, 18, 1)))
    }

    @Test
    fun `across a daylight-saving change the limit is in instants and not wall-clock days`() {
        // Berlin falls back on 25 Oct 2026, so 30 wall-clock days from 10 Oct 12:00 are 30 days and an HOUR
        // of real time — which the backend refuses. The latest end is therefore 11:00 on the wall clock.
        val f = CutoffFormatter(instants(now), berlin)
        val from = LocalDateTime(2026, 10, 10, 12, 0)
        assertEquals(LocalDateTime(2026, 11, 9, 11, 0), f.latestEnd(from))
        assertTrue(f.fitsEventWindow(from, LocalDateTime(2026, 11, 9, 11, 0)))
        assertFalse(f.fitsEventWindow(from, LocalDateTime(2026, 11, 9, 12, 0)))
    }

    @Test
    fun `an open-until date past the end is whole days after now in instants and within the window the backend admits`() {
        // Berlin falls back on 25 Oct 2026: seven days from 22 Oct 12:00 are 11:00 on the wall clock on 29 Oct, and
        // exactly 7 x 24 hours of real time — so the 30-day choice never exceeds the 30 days the backend allows.
        val f = CutoffFormatter(instants({ Instant.parse("2026-10-22T10:00:00Z") }), berlin)
        val ended = LocalDateTime(2026, 10, 4, 20, 0)
        assertEquals("2026-10-29T10:00:00Z", f.openFor(7, ended).at.text())
        assertEquals(LocalDateTime(2026, 10, 29, 11, 0), f.toLocal(f.openFor(7, ended)))
        val thirty = Instant.parse(f.openFor(30, ended).at.text()) - Instant.parse("2026-10-22T10:00:00Z")
        assertEquals(EventWindow.MAX.inWholeSeconds, thirty.inWholeSeconds)
    }

    @Test
    fun `an open-until date of an event still ahead counts whole days from its end in instants`() {
        // The end, 24 Oct 20:00 CEST, lies before the fall-back: thirty days later is 23 Nov 19:00 CET on the wall
        // clock — exactly the 30 days after the end the backend admits.
        val f = CutoffFormatter(instants({ Instant.parse("2026-10-01T10:00:00Z") }), berlin)
        val end = LocalDateTime(2026, 10, 24, 20, 0)
        assertEquals("2026-10-25T18:00:00Z", f.openFor(1, end).at.text())
        assertEquals(LocalDateTime(2026, 11, 23, 19, 0), f.toLocal(f.openFor(30, end)))
        val thirty = Instant.parse(f.openFor(30, end).at.text()) - Instant.parse(f.toCutoff(end).text())
        assertEquals(EventWindow.MAX.inWholeSeconds, thirty.inWholeSeconds)
    }
}
