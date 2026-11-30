package app.snapsync.presentation

import app.snapsync.presentation.range.EventRange
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration

/**
 * What the host has entered on the create form: the [name], the [range] and [keepOpenDays], where the
 * draft stands against the app's foreground life ([session]), and whether the host has chosen anything in the range.
 *
 * Kept by the container, not by the form: the form gives way to the in-flight screen while a create runs, and a failed
 * create must bring the host back to what they entered, so a retry is one tap ("A failed create says so and changes
 * nothing"). Until [rangeTouched] the range IS the preset — the start now, the last day the start's day, the end time
 * blank — and it follows the clock ([followNow]); the host's first choice freezes it. The name never counts.
 */
internal data class CreateDraft(
    val session: CreateDraftSession,
    val name: String,
    val range: EventRange,
    val rangeTouched: Boolean,
    /**
     * Create was tapped for a range already over, and the sheet asks how long guests have to join (decision record
     * `changes/back-dated-events`, D9) — until it is answered or closed.
     */
    val askingHowLong: Boolean = false,
    /**
     * How many days after the range's end (or after Create, once the end has passed) guests can still join — `null`
     * for "when it ends", the preset (decision record `changes/open-until-for-every-event`, D1). A number of days, not
     * a day, so a later change to the range moves the day it leads to; choosing it freezes nothing.
     */
    val keepOpenDays: Int? = null,
) {
    /** The host chose something in the range: it is theirs from now on. */
    fun choose(next: EventRange): CreateDraft = copy(range = next, rangeTouched = true)

    /** The preset follows the clock: an untouched range starts at [now]. A touched one is left alone. */
    fun followNow(now: LocalDateTime): CreateDraft =
        if (!rangeTouched && range.from != now) copy(range = EventRange(from = now)) else this

    /**
     * The draft after the app's [count]th return to the foreground, [awayFor] after it left: a return after a long
     * absence starts a fresh draft at [now]; any other new return moves an untouched start to [now].
     */
    fun afterReturn(count: Int, awayFor: Duration?, now: LocalDateTime): CreateDraft {
        val next = session.afterReturn(count, awayFor)
        return when {
            next == session -> this
            next.epoch != session.epoch -> fresh(next, now)
            else -> copy(session = next).followNow(now)
        }
    }

    companion object {
        /**
         * A fresh draft at [now]: an empty name, the start preset to now and the last day to today with its time BLANK.
         * There is deliberately no complete default: a range the host never looked at is exactly what got created
         * before.
         */
        fun fresh(session: CreateDraftSession, now: LocalDateTime): CreateDraft =
            CreateDraft(session, name = "", range = EventRange(from = now), rangeTouched = false)
    }
}

/**
 * How many days guests may still join past an event's end — the choices both the create form's row and the sheet for
 * an event already over offer, the longest the event window itself.
 */
internal val KEEP_OPEN_DAYS = listOf(1, 7, 14, 30)
