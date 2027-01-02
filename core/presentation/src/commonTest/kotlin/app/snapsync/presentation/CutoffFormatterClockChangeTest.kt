package app.snapsync.presentation

import app.snapsync.ui.state.CoarseDuration
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZoneContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * What a picked wall-clock time means on a day the clocks change: a capture-date cutoff or an event date in the hour
 * that is skipped or shown twice still names one instant, always the same one.
 */
class CutoffFormatterClockChangeTest {

    private val berlin = inZone("Europe/Berlin")

    private fun inZone(id: String) =
        CutoffFormatter(instants({ Instant.parse("2026-03-01T12:00:00Z") }), TimeZoneContext.System.get(id))

    @Test
    fun `a time the clocks skip is read as if they had not moved yet`() {
        // Berlin jumps from 02:00 to 03:00 on 29 Mar 2026, so 02:30 is never shown.
        val skipped = berlin.toCutoff(LocalDateTime(2026, 3, 29, 2, 30))
        assertEquals(timestamp("2026-03-29T01:30:00Z"), skipped)
        assertEquals(LocalDateTime(2026, 3, 29, 3, 30), berlin.toLocal(skipped))
    }

    @Test
    fun `the times around the skipped hour are their own`() {
        assertEquals(timestamp("2026-03-29T00:59:00Z"), berlin.toCutoff(LocalDateTime(2026, 3, 29, 1, 59)))
        assertEquals(timestamp("2026-03-29T01:00:00Z"), berlin.toCutoff(LocalDateTime(2026, 3, 29, 2, 0)))
        assertEquals(timestamp("2026-03-29T01:00:00Z"), berlin.toCutoff(LocalDateTime(2026, 3, 29, 3, 0)))
    }

    @Test
    fun `a time the clocks show twice is its first showing`() {
        // Berlin falls back from 03:00 to 02:00 on 25 Oct 2026: 02:30 is 00:30Z and again 01:30Z.
        assertEquals(timestamp("2026-10-25T00:30:00Z"), berlin.toCutoff(LocalDateTime(2026, 10, 25, 2, 30)))
        assertEquals(timestamp("2026-10-25T02:00:00Z"), berlin.toCutoff(LocalDateTime(2026, 10, 25, 3, 0)))
    }

    @Test
    fun `where the clocks skip midnight the day begins when they land`() {
        // Cairo jumps from 00:00 to 01:00 on 24 Apr 2026.
        val cairo = inZone("Africa/Cairo")
        assertEquals(timestamp("2026-04-23T22:00:00Z"), cairo.nextMidnight(timestamp("2026-04-23T12:00:00Z")))
        assertEquals(LocalDateTime(2026, 4, 24, 1, 0), cairo.toLocal(timestamp("2026-04-23T22:00:00Z")))
    }

    @Test
    fun `where the clocks show midnight twice the day begins at the first`() {
        // Havana falls back from 01:00 to 00:00 on 1 Nov 2026.
        val havana = inZone("America/Havana")
        assertEquals(timestamp("2026-11-01T04:00:00Z"), havana.nextMidnight(timestamp("2026-10-31T12:00:00Z")))
    }

    @Test
    fun `a duration over a clock change counts calendar days and the hours left`() {
        assertEquals(
            CoarseDuration.Days(1),
            berlin.coarseDuration(LocalDateTime(2026, 3, 28, 12, 0), LocalDateTime(2026, 3, 29, 12, 0)),
        )
        assertEquals(
            CoarseDuration.Hours(2),
            berlin.coarseDuration(LocalDateTime(2026, 3, 29, 1, 0), LocalDateTime(2026, 3, 29, 4, 0)),
        )
        assertEquals(
            CoarseDuration.Days(1),
            berlin.coarseDuration(LocalDateTime(2026, 3, 28, 2, 30), LocalDateTime(2026, 3, 29, 3, 30)),
        )
    }
}
