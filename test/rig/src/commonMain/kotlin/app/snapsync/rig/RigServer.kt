@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.snapsync.rig

import app.snapsync.contracts.FixtureAnswer
import app.snapsync.contracts.TransferFixture
import app.snapsync.contracts.currentHost
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.levers.DeviceAdvertisement
import app.snapsync.levers.LeverService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.request.uri
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.newFixedThreadPoolContext
import kotlinx.rpc.krpc.ktor.server.Krpc
import kotlinx.rpc.krpc.ktor.server.KrpcRoute
import kotlinx.rpc.krpc.ktor.server.rpc
import kotlinx.rpc.krpc.serialization.json.json
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource

/**
 * The **loopback address, and the only bind address this module may name** (capability
 * `docs/architecture.md`, "Platform, runtime identity and containment").
 *
 * The channel forces OS callbacks and exposes event state, and it runs on a phone attached to whatever
 * network it happens to be on. Widening this is a one-token edit that reads as fixing a connectivity
 * problem and looks nothing like a security decision — which is why a guard asserts this module names no
 * other address, rather than leaving it to review.
 */
internal const val LOOPBACK = "127.0.0.1"

/**
 * The default device port. **Device-only**: one instance of the app runs per device, and the host side
 * picks its own local port freely via `usbmux forward`, so a fixed value needs no discovery step. All
 * simulators on a host SHARE the host's loopback, so a simulator host MUST override it per instance
 * (`SNAPSYNC_RIG_PORT`, read in the hook — where it costs production nothing, because the file reading it
 * does not exist in a non-rig build).
 */
const val DEFAULT_RIG_PORT: Int = 18099

/** The path of the rig build's loopback upload base, under which the upload receiver answers. */
const val UPLOAD_BASE_PATH: String = "/api/v2"

private val json = Json {
    encodeDefaults = true
    prettyPrint = true
}

/**
 * The dev/test **control channel**: an HTTP server running inside the app so an agent can force
 * OS-callback entry points and read live state, over `pymobiledevice3 usbmux forward` + `curl`.
 *
 * Linked into `:app:ios` ONLY under `-Psnapsync.rig=true`; a production build contains none of this. The
 * same server is the JVM host's (`JvmRigHost`), over a world — one protocol, two hosts (capability
 * `docs/testing.md`, "The control channel (`:test:rig`, `:test:control`)"). Every surface is a mechanical
 * projection of a contract that already exists elsewhere, so there is no second way-to-drive that can rot or lie.
 *
 * ## The core arrives as a THUNK, never a value
 * The host's own services read the app through thunks (`HostServices.kt`), never a value, on purpose.
 * `SnapSyncRoot.app` and `.host` are `by lazy` deliberately —
 * *"nothing resolves the device identity or opens a protected store earlier than before (the
 * locked-background-launch property)"* — and touching `host` calls `installPermissionSubscriptions()`,
 * which must never happen on a cold background wake. So binding the socket must
 * force **nothing**: a rig build's launch behaves exactly like production, and the graph is forced by the
 * first request, which forces precisely what a real entry point would.
 *
 * ## Its own lane
 * The server runs on a dedicated single thread — never the composition lane, never main. A blocked
 * request must not be able to eat the lane the core serializes its work on. Entry points are then invoked
 * on the lane the platform calls them on (`PlayedEntries`), main for the app root, as Swift calls them.
 *
 * ## No request timeout
 * Nothing here bounds a request: a handler is held until the wake's own work is done or the operating
 * system's expiry releases it, and a transport timeout would become indistinguishable from an expiry — the
 * same absence-collapse this design guards against everywhere else, reintroduced where nobody would look.
 */
class RigServer(
    private val hooks: RigHooks,
    private val port: Int = DEFAULT_RIG_PORT,
    private val log: Log = Log("rig"),
) {

    // Delicate because a thread pool must be closed by hand: `stop()` does, for the one host that outlives
    // its server; the app host holds it for the life of the process (see "Its own lane").
    @OptIn(DelicateCoroutinesApi::class)
    private val lane = newFixedThreadPoolContext(nThreads = 1, name = "snapsync-rig")
    private val scope = CoroutineScope(SupervisorJob() + lane)

    /** The port actually bound, once it is — what `/health` reports, never the one that was asked for. */
    private var boundPort: Int? = null
    private var server: EmbeddedServer<*, *>? = null

    /**
     * Bind and serve. Returns immediately; the server runs on [lane] for the life of the process.
     *
     * A bind failure is logged at `Error` and **swallowed**: the rig must never be able to break the app
     * under test. But it must not be silent either — a refused connection on the host side is ambiguous
     * between "app not running", "port forward not set up" and "rig failed to bind", and this line, which
     * is pullable without the rig, is the only thing that separates them. A [stop] is not a failure: it logs one
     * `Info` line.
     */
    fun start() {
        scope.launch {
            try {
                // `reuseAddress`: an instance that just exited leaves its connections in TIME_WAIT, and without it the next
                // launch's bind is refused (EADDRINUSE) for up to half a minute — measured on the screenshot capture's
                // exit-and-relaunch. It still refuses a second LIVE listener, so a colliding instance fails as before.
                val server = embeddedServer(
                    CIO,
                    configure = {
                        connector {
                            this.port = this@RigServer.port
                            this.host = LOOPBACK
                        }
                        reuseAddress = true
                    },
                ) { routes() }
                this@RigServer.server = server
                // `wait = false` and then `resolvedConnectors()`, rather than a blocking `wait = true`:
                // the suspend point is what makes "did it actually bind" answerable. A blocking start
                // never returns to say so, and publishing the port before the bind would defeat the file
                // entirely — its ABSENCE is the signal a colliding instance leaves behind.
                server.start(wait = false)
                val bound = server.engine.resolvedConnectors().first().port
                boundPort = bound
                log.unlabelled.i("listening on <LOOPBACK>:<bound>", "LOOPBACK" of LOOPBACK, "bound" of bound)
                hooks.publishBoundPort(bound)
                // Suspends rather than blocks, so this lane stays free for the engine's own coroutines.
                awaitCancellation()
            } catch (t: Throwable) {
                // [stop] cancels this coroutine, mid-bind or while serving: a normal shutdown, not a failure. Asked of
                // the coroutine rather than of the exception's type, so a bind failure that surfaces as a
                // cancellation of the engine's own job is still reported below.
                if (!currentCoroutineContext().isActive) {
                    boundPort?.let { log.unlabelled.i("stopped listening", "host" of LOOPBACK, "port" of it) }
                        ?: log.unlabelled.i("stopped before binding", "host" of LOOPBACK, "port" of port)
                    return@launch
                }
                log.unlabelled.e(
                    "bind <host>:<port> FAILED — the rig is NOT listening, and NO port file was " +
                        "published. On a SIMULATOR the usual cause is a second instance left on the " +
                        "default port: all simulators share the host's loopback, so another instance " +
                        "holds it and would answer a curl aimed here. On a device a previous instance " +
                        "of the app is probably still alive holding the port; SIGKILL it " +
                        "(`dvt process-id-for-bundle-id app.snapsync`, then `dvt signal <pid> 9`). " +
                        "The app itself is unaffected.",
                    "host" of LOOPBACK,
                    "port" of port,
                    cause = t,
                )
                // Only once the line is written: a host that fails its start on this (the JVM host) must find the
                // reason already in the log, not racing it from this thread.
                hooks.reportBindFailure(t)
            }
        }
    }

    /**
     * Stop serving and release the lane. Only a host that outlives its server calls this — the JVM host, whose
     * tests start one per test; the app host's server lives as long as the process.
     */
    fun stop() {
        server?.stop(gracePeriodMillis = 0, timeoutMillis = 0)
        scope.cancel()
        lane.close()
    }

    private fun Application.routes() {
        // The typed services (`docs/testing.md`, "Typed services"), over kRPC: one WebSocket per client, every declared
        // service registered on it — a refused one answers each call with its reason.
        install(Krpc)
        routing {
            rpc(RPC_PATH) {
                rpcConfig { serialization { json() } }
                val served = hooks.services + servedRig { hooks.advertise(currentHost.name) } + hooks.world.service
                served.forEach { register(it) }
            }
            get("/health") { call.traced { call.respondText(hooks.health(boundPort)) } }
            // What this host honours and refuses of the shared vocabulary (`docs/testing.md`,
            // "The control channel (`:test:rig`, `:test:control`)").
            get("/device") { call.traced { call.respondAdvertisement() } }

            // The upload receiver the upload-job contract's jobs are pointed at (`docs/architecture.md`): the OS's
            // upload daemon PUTs each job's bytes here, over the rig build's loopback upload base, in the fixture route
            // grammar `scripts/transfer-fixture.py` serves the simulator app (`TransferFixture`). The answer is a
            // STIMULUS — it puts the OS's job queue into the clause's state — and no clause asserts it.
            route("$UPLOAD_BASE_PATH/{route...}") { handle { call.respondUpload() } }
        }
    }

    /**
     * Every request writes a `[rig]` enter/exit pair through the log, exactly as every `@PlatformEntry`
     * member does.
     *
     * Two payoffs. Attribution: a rig-driven trigger is otherwise indistinguishable in `debug.log` from an
     * OS-driven one — which is the point of driving the real entry point, and also the ambiguity the
     * entry-point guard exists to remove on the OS side. And a **log cursor**: "what happened since the
     * trigger" is everything after the marker, so no caller needs rig-side offset state to read `/logs`.
     */
    private suspend fun ApplicationCall.traced(block: suspend () -> Unit) {
        log.unlabelled.i("→ <request.uri>", "request.uri" of request.uri)
        val mark = TimeSource.Monotonic.markNow()
        try {
            // A request that moves the device is an act; one that reads it is not (`docs/testing.md`, "How a test waits").
            if (request.httpMethod == HttpMethod.Post) {
                hooks.world.acts.act(request.uri) { block() }
            } else {
                hooks.world.acts.read { block() }
            }
        } catch (t: Throwable) {
            log.unlabelled.w("request failed: <request.uri>", "request.uri" of request.uri, cause = t)
            respondText("rig error: ${t.message ?: t}\n", status = HttpStatusCode.InternalServerError)
        } finally {
            log.unlabelled.i(
                "← <request.uri> (<value>ms)",
                "request.uri" of request.uri,
                "value" of (mark.elapsedNow().inWholeMilliseconds),
            )
        }
    }

    /**
     * `GET /device` — this host's classification of [RigVocabulary]. A gap — an entry neither wired nor refused, or
     * a wired verb the vocabulary does not name — answers `500` naming it, loudly, without stopping the host.
     */
    private suspend fun ApplicationCall.respondAdvertisement() {
        val ad = hooks.advertise(currentHost.name)
        val status = if (ad.unclassified.isEmpty() && ad.outsideVocabulary.isEmpty()) {
            HttpStatusCode.OK
        } else {
            HttpStatusCode.InternalServerError
        }
        respondText(json.encodeToString(DeviceAdvertisement.serializer(), ad), status = status)
    }

    private suspend fun ApplicationCall.respondUpload() {
        val route = request.path().removePrefix(UPLOAD_BASE_PATH)
        val answer = TransferFixture.answerOf(route)
        val bytes = runCatching { receive<ByteArray>().size }.getOrElse { -1 }
        log.unlabelled.i(
            "[upload-receiver] <request.httpMethod.value> <route> bytes=<bytes> -> <answer>",
            "request.httpMethod.value" of request.httpMethod.value,
            "route" of route,
            "bytes" of bytes,
            "answer" of answer,
        )
        when (answer) {
            // Never answered: the transfer stays open until the OS gives up or the job is cancelled.
            FixtureAnswer.Hold -> awaitCancellation()
            is FixtureAnswer.Respond -> {
                val contentType = request.headers["Content-Type"]
                if (request.httpMethod.value == "PUT" && answer.status in 200..299) {
                    hooks.recordLanded(
                        route,
                        contentType,
                    )
                }
                respondText("", status = HttpStatusCode.fromValue(answer.status))
            }
            // No upload clause redirects; answered as the grammar says, so the receiver never misreads a route.
            is FixtureAnswer.Redirect -> {
                response.headers.append(
                    HttpHeaders.Location,
                    UPLOAD_BASE_PATH + TransferFixture.redirectTarget(route, answer),
                )
                respondText("", status = HttpStatusCode.fromValue(answer.status))
            }
            null -> respondText("not a fixture route: $route\n", status = HttpStatusCode.NotFound)
        }
    }

    /** One served service on a client's kRPC session. */
    private fun KrpcRoute.register(served: ServedService) {
        @Suppress("UNCHECKED_CAST")
        val service = served.service as LeverService<Any>
        registerService(service.type) { served.wrapper }
    }

    private companion object {
        /** The kRPC route the typed services are served on (`ws://<host>:<port>/rpc`). */
        const val RPC_PATH = "/rpc"
    }
}
