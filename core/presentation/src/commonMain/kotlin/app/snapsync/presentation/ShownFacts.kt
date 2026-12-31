package app.snapsync.presentation

import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.network.NetworkAccess
import app.snapsync.domain.request.OwnPage
import app.snapsync.domain.service.FailureCause
import app.snapsync.domain.service.ServiceFault
import app.snapsync.domain.time.Timestamp
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.domain.trust.LatestRefresh
import app.snapsync.domain.trust.NoToken
import app.snapsync.presentation.ShownFacts.timeLeftOf
import app.snapsync.ui.state.AppLink
import app.snapsync.ui.state.EventTiming
import app.snapsync.ui.state.NetworkNotice
import app.snapsync.ui.state.ScreenMessage
import app.snapsync.ui.state.ServiceNotice
import app.snapsync.ui.state.TimeLeft
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

// The domain's facts in the words the screen states them: each a pure mapping from a
// domain value into the screen's vocabulary, so the screen never sees the domain.

/** What the member is told about [this] network access, or `null` when there is nothing to tell. */
internal val NetworkAccess.notice: NetworkNotice?
    get() = when (this) {
        is NetworkAccess.Online -> null
        NetworkAccess.Offline -> NetworkNotice.OFFLINE
        NetworkAccess.Blocked -> NetworkNotice.BLOCKED
    }

/** The condition of SnapSync's service the member is told [this] as — `null` when the service was not the cause. */
internal val FailureCause.told: ServiceFault?
    get() = when (this) {
        is FailureCause.Service -> fault
        FailureCause.Answered, FailureCause.OnDevice -> null
    }

/** How the member is told [this] failure of SnapSync's service. */
val ServiceFault.notice: ServiceNotice
    get() = when (this) {
        ServiceFault.UNREACHABLE -> ServiceNotice.UNREACHABLE
        ServiceFault.TROUBLE -> ServiceNotice.TROUBLE
        ServiceFault.UPDATING -> ServiceNotice.UPDATING
    }

/** The message a surface shows for [this] failure of SnapSync's service. */
val ServiceFault.message: ScreenMessage
    get() = when (this) {
        ServiceFault.UNREACHABLE -> ScreenMessage.SERVICE_UNREACHABLE
        ServiceFault.TROUBLE -> ScreenMessage.SERVICE_TROUBLE
        ServiceFault.UPDATING -> ScreenMessage.SERVICE_UPDATING
    }

/** What the screen says for [this] refusal. */
val DeviceRefusal.message: ScreenMessage
    get() = when (this) {
        DeviceRefusal.DEVICE_MODIFIED -> ScreenMessage.DEVICE_MODIFIED
        DeviceRefusal.DEVICE_UNVERIFIABLE -> ScreenMessage.DEVICE_UNVERIFIABLE
        DeviceRefusal.APP_NOT_GENUINE -> ScreenMessage.APP_NOT_GENUINE
    }

/** The page of the app's own site [this] link opens. */
internal val AppLink.page: OwnPage
    get() = when (this) {
        AppLink.WEBSITE -> OwnPage.WEBSITE
        AppLink.PRIVACY_POLICY -> OwnPage.PRIVACY_POLICY
    }

object ShownFacts {
    /** [span] floored to its largest whole unit. */
    internal fun timeLeftOf(span: Duration): TimeLeft = when {
        span >= 1.days -> TimeLeft.Days(span.inWholeDays.toInt())
        span >= 1.hours -> TimeLeft.Hours(span.inWholeHours.toInt())
        span >= 1.minutes -> TimeLeft.Minutes(span.inWholeMinutes.toInt())
        else -> TimeLeft.UnderAMinute
    }

    /**
     * The timing of an event bounded by [startsAt] and [endsAt] at [now]. The start is inclusive (the event has
     * begun AT its start) and so is the end: an event is [EventTiming.Ended] only once `now` is past [endsAt],
     * the same comparison the ended marker always made.
     */
    fun eventTiming(startsAt: EventStart, endsAt: EventEnd, now: Timestamp): EventTiming {
        return when {
            startsAt.at > now -> EventTiming.Upcoming(timeLeftOf(startsAt.at - now))
            endsAt.at < now -> EventTiming.Ended
            else -> EventTiming.Running(timeLeftOf(endsAt.at - now))
        }
    }
}

/** What the screen says of [this] latest attempt to verify the phone — `null` when it says nothing against it. */
internal val LatestRefresh.message: ScreenMessage?
    get() = when (this) {
        is LatestRefresh.Missed -> why.message
        LatestRefresh.Held, LatestRefresh.Unsettled -> null
    }

private val NoToken.message: ScreenMessage?
    get() = when (this) {
        is NoToken.Refused -> refusal.message
        is NoToken.ServiceFailed -> fault.message
        NoToken.NoVerdict -> null
    }
