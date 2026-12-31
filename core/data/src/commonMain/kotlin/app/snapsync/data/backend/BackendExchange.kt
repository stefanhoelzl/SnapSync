package app.snapsync.data.backend

import app.snapsync.domain.service.FailureCause
import app.snapsync.domain.service.ServiceFault
import app.snapsync.domain.trust.BackendAnswer
import app.snapsync.domain.trust.BearerToken
import app.snapsync.ports.HttpRequest
import app.snapsync.ports.HttpResult
import app.snapsync.ports.HttpTransport
import app.snapsync.wire.api.AppTooOld
import app.snapsync.wire.api.ClientError
import app.snapsync.wire.api.Limits
import app.snapsync.wire.api.Maintenance
import app.snapsync.wire.api.NoAnswer
import app.snapsync.wire.api.OpenRequest
import app.snapsync.wire.api.Reply
import app.snapsync.wire.api.ServerIssue
import app.snapsync.wire.api.Success
import app.snapsync.wire.api.Unauthorized
import app.snapsync.wire.runtime.WireRequest
import app.snapsync.wire.runtime.WireResponse

/**
 * The backend's protocol (`docs/architecture.md`, "The backend boundary"), over the plain [HttpTransport]: every
 * request carries the declared version and the delivery context — the OS transfers too, through [transferHeaders] —
 * and goes to the [target]'s backend; every answer becomes its route's generated reply, and what it says about this
 * build reaches [versions].
 *
 * It sends [OpenRequest]s — the `/attest/…` issuers, which mint the very token a gated request needs — and carries no
 * credential of its own. [BackendGateway] is it with one: the app's attesting credential reaches the issuers through
 * this, and is the gateway's credential, so the two are separate objects rather than one built in a cycle.
 */
class BackendExchange(
    private val transport: HttpTransport,
    private val target: BackendTarget,
    private val versions: VersionObserver,
    /** The delivery context every request carries for the service's request log ([DeliveryContext]). */
    private val context: DeliveryContext,
) {
    /** One open request, answered in its own reply type. Never throws (cancellation aside). */
    suspend fun <R : Reply> send(request: OpenRequest<R>): R =
        told(
            when (val exchanged = exchange(request.wire, token = null)) {
                is Exchanged.Answered -> request.decide(exchanged.response)
                is Exchanged.Unreachable -> request.unreachable(exchanged.detail)
            },
        )

    /**
     * What every request declares besides its own headers — the OS-performed transfers too: the version, which none
     * declares for a build without one (a test's) and the backend then answers as too old, and the delivery context.
     */
    suspend fun transferHeaders(): Map<String, String> =
        mapOf(Limits.VERSION_HEADER to target.declaredVersion).filterValues { it.isNotBlank() } +
            context.headers()

    /** The absolute address of [path] — a route's path — on the target's backend. */
    fun url(path: String): String = target.base.trimEnd('/') + path

    /** [wire] sent once, carrying [token] when there is one. */
    internal suspend fun exchange(wire: WireRequest, token: BearerToken?): Exchanged {
        val headers = wire.headers + transferHeaders() +
            listOfNotNull(token?.let { AUTHORIZATION to "Bearer ${it.secret}" })
        return when (val result = transport.send(HttpRequest(wire.method, url(wire.path), headers, wire.body))) {
            is HttpResult.Response -> Exchanged.Answered(WireResponse(result.status, result.headers, result.body))
            is HttpResult.Unreachable -> Exchanged.Unreachable(result.reason)
        }
    }

    /** [reply], with what it says about this build shown to [versions]. */
    internal suspend fun <R : Reply> told(reply: R): R = reply.also { versions.observe(BackendAnswers.of(it)) }

    private companion object {
        const val AUTHORIZATION = "Authorization"
    }
}

/** What sending one request came to, before its route reads it. */
internal sealed interface Exchanged {
    class Answered(val response: WireResponse) : Exchanged

    /** No answer came. [detail] is diagnostics only. */
    class Unreachable(val detail: String) : Exchanged
}

/** What a [Reply] that did not do what was asked is told as: the one reading, in the words of the domain. */
object ReplyFailures {
    /** Why it failed, where a working service's "no" is told apart from a service that failed. */
    fun cause(reply: Reply): FailureCause = FailureCause.of(BackendAnswers.of(reply))

    /** The condition it is told as, where no answer that could be used is all there is to say. */
    fun fault(reply: Reply): ServiceFault = ServiceFault.toldAs(BackendAnswers.of(reply))
}

/** The one reading of a route's reply as the credential and the version gate need it: its category. */
internal object BackendAnswers {
    fun of(reply: Reply): BackendAnswer = when (reply) {
        Unauthorized -> BackendAnswer.Rejected
        is AppTooOld -> BackendAnswer.TooOld(reply.appTooOldError.minAppVersion)
        is ClientError -> BackendAnswer.Refused
        is Success -> BackendAnswer.Served
        is Maintenance -> BackendAnswer.Updating
        is ServerIssue -> BackendAnswer.ServerIssue
        is NoAnswer -> BackendAnswer.NoAnswer
    }
}

/** What every backend answer is shown to: the app's version gate, or nobody (a process with no screen to tell). */
interface VersionObserver {
    suspend fun observe(answer: BackendAnswer)
}

/** Every answer shown to each of [observers], in the order given. */
class Observers(private vararg val observers: VersionObserver) : VersionObserver {
    override suspend fun observe(answer: BackendAnswer) = observers.forEach { it.observe(answer) }
}

/** No version gate: the upload extension has no screen to show a refusal on. */
object VersionIgnored : VersionObserver {
    override suspend fun observe(answer: BackendAnswer) = Unit
}
