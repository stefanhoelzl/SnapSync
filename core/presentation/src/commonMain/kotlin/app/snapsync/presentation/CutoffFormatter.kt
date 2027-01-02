package app.snapsync.presentation

import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.EventWindow
import app.snapsync.domain.event.OpenUntil
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.time.Timestamp
import app.snapsync.presentation.range.RangeLimits
import app.snapsync.query.time.CurrentInstant
import app.snapsync.ui.state.CoarseDuration
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.periodUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Bridges the join screen's **local** date-time picker and the capture dates.
 * Injected into the container, so `:ui:screens` needs no clock or timezone knowledge: it holds only a
 * `LocalDateTime`. **Pure given its inputs**: [now] and [zone] arrive injected — production reads the device's wall
 * clock through the query layer's [CurrentInstant] and its zone once, at the root; tests pass a fixed instant and
 * zone for determinism.
 */
class CutoffFormatter(
    private val now: CurrentInstant,
    private val zone: TimeZone,
) : RangeLimits {
    /** The current instant as a local wall-clock value — seeds the "Now" preset and the create screen. */
    fun nowLocal(): LocalDateTime = now.now().toLocalDateTime(zone)

    /** The zone the member picks dates in, as its id. */
    fun zoneId(): String = zone.id

    /**
     * Now, cut to the minute: a form states a start to the minute, so seconds the host cannot see would make the
     * created start differ from the shown one.
     */
    fun nowToTheMinute(): LocalDateTime = nowLocal().let { LocalDateTime(it.date, LocalTime(it.hour, it.minute)) }

    /** How long until the clock's next minute begins — never zero, so a clock that does not move waits a minute. */
    fun millisToNextMinute(): Long = MILLIS_PER_MINUTE - now.now().toEpochMilliseconds().mod(MILLIS_PER_MINUTE)

    /** A picked local wall-clock value as the capture date it names. */
    fun toCutoff(local: LocalDateTime): Timestamp = Timestamp.of(local.instant())

    /** A capture date as a local value for the picker. */
    fun toLocal(date: Timestamp): LocalDateTime = date.at.toLocalDateTime(zone)

    /** A membership's or event's date as a local value. */
    fun toLocal(start: EventStart): LocalDateTime = toLocal(start.at)

    /** See the [EventStart] overload. */
    fun toLocal(end: EventEnd): LocalDateTime = toLocal(end.at)

    /** See the [EventStart] overload. */
    fun toLocal(floor: CaptureCutoff): LocalDateTime = toLocal(floor.at)

    /** See the [EventStart] overload. */
    fun toLocal(ceiling: CaptureCeiling): LocalDateTime = toLocal(ceiling.at)

    /** An open-until date in this device's zone. */
    fun toLocal(until: OpenUntil): LocalDateTime = toLocal(until.at)

    /**
     * "Now" as a capture date — the form the event-start comparison needs (`startsAt > nowCutoff()`): comparing
     * instants rather than local values needs no zone.
     */
    fun nowCutoff(): Timestamp = toCutoff(nowLocal())

    /**
     * The first local midnight after [after], in this device's zone: where the joined screen's "today" next changes.
     */
    fun nextMidnight(after: Timestamp): Timestamp =
        Timestamp.of(after.at.toLocalDateTime(zone).date.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone))

    /**
     * The latest end an event starting at [from] may have: [from] plus the
     * backend's event window ([EventWindow.MAX.inWholeSeconds], generated from the same deployment value
     * `POST /events` validates against).
     *
     * Measured in INSTANTS, not wall-clock days, because the backend measures `endsAt - startsAt` in seconds
     * between the two UTC values this formatter's [toCutoff] produces: across a daylight-saving change, "30
     * local days later" is an hour more or less than the limit, and the hour more is a refusal.
     */
    override fun latestEnd(from: LocalDateTime): LocalDateTime =
        (from.instant() + EventWindow.MAX).toLocalDateTime(zone)

    /**
     * The earliest start a range ending at [until] may have — the mirror of [latestEnd], measured in instants for the
     * same reason: a member's range is no longer than an event may be (`CaptureRange`), which the join measures in
     * seconds.
     */
    override fun earliestStart(until: LocalDateTime): LocalDateTime =
        (until.instant() - EventWindow.MAX).toLocalDateTime(zone)

    /**
     * The open-until date of an event ending at [end], created now, that guests may join for [days] more days: counted
     * from its end, or from now once that has passed, so no choice leads to a day already gone (decision record
     * `changes/open-until-for-every-event`, D2). Added in INSTANTS, like [latestEnd]: the backend bounds it in seconds
     * from the later of the end and its own now, and "30 local days" across a daylight-saving change is an hour more
     * than the 30 days it admits.
     */
    fun openFor(days: Int, end: LocalDateTime): OpenUntil =
        OpenUntil(Timestamp.of(maxOf(end.instant(), now.now()) + days.days))

    /** Whether `[from, until]` is no longer than the backend's event window — see [latestEnd]. */
    fun fitsEventWindow(from: LocalDateTime, until: LocalDateTime): Boolean =
        until.instant() - from.instant() <= EventWindow.MAX

    /**
     * The duration between [from] and [until] by its coarsest single unit, for the create screen's live hint
     * (`1 day`, `5 days`, `2 weeks`, `3 hours` — `ui/` words it). The calendar math is done by `kotlinx.datetime`'s
     * [periodUntil] (so month/day lengths are handled by the library, not re-derived here); this only chooses the
     * unit to name.
     */
    fun coarseDuration(from: LocalDateTime, until: LocalDateTime): CoarseDuration {
        val period = from.instant().periodUntil(until.instant(), zone)
        val totalDays = period.years * DAYS_PER_YEAR + period.months * DAYS_PER_MONTH + period.days
        return when {
            totalDays >= 2 * DAYS_PER_WEEK -> CoarseDuration.Weeks(totalDays / DAYS_PER_WEEK)
            totalDays >= 1 -> CoarseDuration.Days(totalDays)
            period.hours >= 1 -> CoarseDuration.Hours(period.hours)
            period.minutes >= 1 -> CoarseDuration.Minutes(period.minutes)
            else -> CoarseDuration.UnderAMinute
        }
    }

    /**
     * The instant a wall-clock value names in [zone] — the one conversion every date here goes through, so a picked
     * start, its limits and its duration agree on a day the clocks change. A time the clocks skip reads as if they had
     * not moved yet (02:30 is 03:30 after the jump); a time they show twice is its first showing.
     */
    private fun LocalDateTime.instant(): Instant = toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)

    private companion object {
        const val DAYS_PER_WEEK = 7
        const val DAYS_PER_MONTH = 30
        const val DAYS_PER_YEAR = 365
        const val MILLIS_PER_MINUTE = 60_000L
    }
}
