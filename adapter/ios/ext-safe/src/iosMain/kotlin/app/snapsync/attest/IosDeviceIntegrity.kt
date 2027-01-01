@file:OptIn(kotlinx.cinterop.BetaInteropApi::class)

package app.snapsync.attest

import app.snapsync.inbound.Log
import app.snapsync.objc.objcBoundary
import app.snapsync.objc.objcCallback
import app.snapsync.ports.AttestResult
import app.snapsync.ports.DeviceIntegrity
import app.snapsync.ports.Proof
import app.snapsync.ports.ProofRefused
import app.snapsync.ports.RenewResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.allocArrayOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.create
import platform.posix.memcpy
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The real [DeviceIntegrity], over Apple's `DCAppAttestService`: a fresh proof is `generateKey` then `attestKey`
 * (the throttled path, once per key); a renewal by an existing handle is `generateAssertion` (local, no network).
 *
 * `platform.DeviceCheck` is a Kotlin/Native platform klib, so this needs no cinterop `.def` and no Swift
 * shim — the whole ceremony is reachable straight from `iosMain`.
 *
 * Only the app process composes one. App Attest is unavailable in the upload extension — measured on device: the app
 * process completed the full ceremony (a 5712-byte attestation, a 141-byte assertion) while the extension, in the very
 * same build, reported `isSupported=false` — and on every simulator.
 *
 * **Every refusal is a value** ([ProofRefused]): App Attest answers each call with a value or an `NSError`, and the refusal
 * carries the step, the error's domain and its code — all that tells an unsupported service, an unknown key and a server
 * fault apart in a log.
 *
 * **A call App Attest never answers is refused too.** Offline, a fresh proof gets no completion at all — no error,
 * however long it waits (measured on the SE2, iOS 26.6.2, airplane mode: nothing within five minutes) — so each call
 * is bounded by [answerWithin], in real time, and one left unanswered is a [ProofRefused].
 */
@OptIn(ExperimentalForeignApi::class)
class IosDeviceIntegrity internal constructor(
    /** Where the App Attest calls go: the real service, or — in a contract run — a recording. */
    private val service: AppAttestApi,
    /** How long one App Attest call may stay unanswered; a contract replay shortens it, never a composition. */
    private val answerWithin: Duration = ANSWER_BOUND,
) : DeviceIntegrity {

    constructor() : this(SystemAppAttestApi)

    private val log = Log("deviceIntegrity")

    override suspend fun attest(challenge: String): AttestResult = when (val key = generateKey()) {
        is Step.Refused -> key.refused
        is Step.Got -> when (val attested = attestKey(key.value, challenge)) {
            is Step.Refused -> attested.refused
            is Step.Got -> AttestResult.Ok(Proof.AppAttest(key.value, attested.value))
        }
    }

    override suspend fun renew(challenge: String, handle: String): RenewResult =
        when (val asserted = generateAssertion(handle, challenge)) {
            is Step.Refused -> asserted.refused
            is Step.Got -> RenewResult.Ok(Proof.Renewal(handle, asserted.value))
        }

    /** What one App Attest call answered: its value, or the refusal it amounts to. */
    private sealed interface Step<out T> {
        class Got<T>(val value: T) : Step<T>

        class Refused(val refused: ProofRefused) : Step<Nothing>
    }

    // Each completion is what Objective-C calls (through SystemAppAttestApi): contained, like every such block, and it
    // answers its caller with a value either way.
    private suspend fun generateKey(): Step<String> = bounded {
        objcCallback(log, "generateKey.completion") { done ->
            service.generateKey { keyId, error ->
                objcBoundary(done) { keyId?.let { Step.Got(it) } ?: Step.Refused(refused("generateKey", error)) }
            }
        }
    } ?: unanswered("generateKey")

    private suspend fun attestKey(
        keyId: String,
        challenge: String,
    ): Step<ByteArray> = bounded {
        objcCallback(log, "attestKey.completion") { done ->
            service.attestKey(keyId, sha256(challenge)) { data, error ->
                objcBoundary(
                    done,
                ) { data?.let { Step.Got(it.toByteArray()) } ?: Step.Refused(refused("attestKey", error)) }
            }
        }
    } ?: unanswered("attestKey")

    private suspend fun generateAssertion(keyId: String, challenge: String): Step<ByteArray> = bounded {
        objcCallback(log, "generateAssertion.completion") { done ->
            service.generateAssertion(keyId, sha256(challenge)) { data, error ->
                objcBoundary(done) {
                    data?.let { Step.Got(it.toByteArray()) } ?: Step.Refused(refused("generateAssertion", error))
                }
            }
        }
    } ?: unanswered("generateAssertion")

    /**
     * [call], or `null` once [answerWithin] passed without an answer. Waited on [Dispatchers.Default], so the
     * bound is real time wherever the caller runs — a test's virtual clock would expire it before App Attest answers.
     */
    private suspend fun <T : Any> bounded(call: suspend () -> T): T? =
        withContext(Dispatchers.Default) { withTimeoutOrNull(answerWithin) { call() } }

    /** The refusal [step] amounts to when App Attest never answers it. */
    private fun unanswered(step: String) =
        Step.Refused(ProofRefused("App Attest $step: no answer within $answerWithin"))

    /** What App Attest's [error] for [step] amounts to; a call that answered neither value nor error is refused too. */
    private fun refused(step: String, error: NSError?) =
        ProofRefused("App Attest $step: domain=${error?.domain} code=${error?.code} ${error?.localizedDescription}")

    /** Apple wants the SHA-256 of the client data; the challenge IS our client data. */
    private fun sha256(value: String): NSData = memScoped {
        val input = value.encodeToByteArray()
        val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
        digest.usePinned { out ->
            CC_SHA256(allocArrayOf(input), input.size.toUInt(), out.addressOf(0))
        }
        digest.toByteArray().toNSData()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toNSData(): NSData = usePinned {
    NSData.create(bytes = it.addressOf(0), length = size.toULong())
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isEmpty()) return out
    out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

/** How long a composed adapter waits for one App Attest answer: online, the slowest call (`attestKey`) takes seconds. */
internal val ANSWER_BOUND: Duration = 60.seconds
