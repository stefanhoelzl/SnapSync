package app.snapsync.data.membership

import app.snapsync.data.backend.BackendGateway
import app.snapsync.data.backend.ReplyFailures
import app.snapsync.data.membership.MembershipRows.membership
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.event.EventId
import app.snapsync.domain.service.FailureCause
import app.snapsync.wire.api.ClientError
import app.snapsync.wire.api.Closed
import app.snapsync.wire.api.EventNotFound
import app.snapsync.wire.api.JoinEventReply
import app.snapsync.wire.api.NoAnswer
import app.snapsync.wire.api.Routes
import app.snapsync.wire.api.ServerIssue
import app.snapsync.wire.api.Unauthorized

/**
 * Enrols a device in an event (`joinEvent`): creates or reactivates its membership on the server, and nothing else —
 * no manifest, so a rejoining device's contribution survives untouched. The request a member's join cannot send
 * token-less, so it obtains a credential first.
 */
class EventJoin(private val gateway: BackendGateway) {

    /** Enrol [device] in [event]. */
    suspend fun enroll(event: EventId, device: DeviceId): EnrollReply =
        when (val reply = gateway.sendObtainingFirst(Routes.JoinEvent.request(event.value, device.value))) {
            JoinEventReply.Joined -> EnrollReply.Admitted
            // An event whose photos are deleted admits nobody.
            is Closed -> EnrollReply.EventOver
            // Still refused after the recovery: no credential the server accepts.
            Unauthorized -> EnrollReply.Unverified
            // The event is gone: an answer from a working service.
            EventNotFound -> EnrollReply.Failed(FailureCause.Answered)
            is ClientError, is ServerIssue, is NoAnswer -> EnrollReply.Failed(
                FailureCause.Service(ReplyFailures.fault(reply)),
            )
        }
}

/** What the server answered an enrolment. */
sealed interface EnrollReply {
    data object Admitted : EnrollReply

    /** The event admits nobody any more. */
    data object EventOver : EnrollReply

    /** The server accepted no credential of this device's. */
    data object Unverified : EnrollReply

    /** Not admitted, for [cause]: the event is gone, or no answer could be had. */
    data class Failed(val cause: FailureCause) : EnrollReply
}
