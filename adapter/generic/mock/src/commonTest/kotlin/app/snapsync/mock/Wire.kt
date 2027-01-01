package app.snapsync.mock

import app.snapsync.contracts.attest.DeviceTokens
import app.snapsync.contracts.attest.InMemoryKeyAttestation
import app.snapsync.platform.PlatformCalls
import app.snapsync.ports.HttpRequest
import app.snapsync.ports.HttpResult
import app.snapsync.ports.HttpTransport
import app.snapsync.wire.api.GatedRequest
import app.snapsync.wire.api.Limits
import app.snapsync.wire.api.OpenRequest
import app.snapsync.wire.api.Reply
import app.snapsync.wire.runtime.WireRequest
import app.snapsync.wire.runtime.WireResponse

/**
 * The device API over [transport] as a test drives it — the generated requests and replies at the mock's base, declaring
 * [version]. Each gated request carries the token of the device its path names (an event is created by a device of
 * the test's own), minted as a device mints one; a device the mock refuses to attest sends none.
 */
internal class Wire(private val transport: HttpTransport, private val version: String = "99.0") {
    private val tokens = DeviceTokens(transport, BASE, { InMemoryKeyAttestation() }, { version })

    suspend fun <R : Reply> send(request: GatedRequest<R>): R {
        val device = DEVICE_IN_PATH.find(request.wire.path)?.groupValues?.get(1) ?: CREATOR
        val token = PlatformCalls.attemptSuspending { tokens.tokenFor(device) }.getOrNull()
        val credential = token?.let { mapOf("Authorization" to "Bearer $it") }.orEmpty()
        return when (val result = exchanged(request.wire, credential)) {
            is HttpResult.Response -> request.decide(WireResponse(result.status, result.headers, result.body))
            is HttpResult.Unreachable -> request.unreachable(result.reason)
        }
    }

    suspend fun <R : Reply> send(request: OpenRequest<R>): R = when (val result = exchanged(request.wire, emptyMap())) {
        is HttpResult.Response -> request.decide(WireResponse(result.status, result.headers, result.body))
        is HttpResult.Unreachable -> request.unreachable(result.reason)
    }

    private suspend fun exchanged(wire: WireRequest, credential: Map<String, String>): HttpResult =
        transport.send(
            HttpRequest(
                wire.method,
                BASE + wire.path,
                wire.headers + (Limits.VERSION_HEADER to version) + credential,
                wire.body,
            ),
        )

    companion object {
        const val BASE = "https://in-memory.backend/api/v2"
        private const val CREATOR = "c0ffee00-0000-4000-8000-000000000001"
        private val DEVICE_IN_PATH = Regex("/devices/([^/?]+)")
    }
}
