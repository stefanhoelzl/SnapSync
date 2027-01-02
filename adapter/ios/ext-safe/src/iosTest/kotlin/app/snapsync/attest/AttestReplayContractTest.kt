package app.snapsync.attest

import app.snapsync.attest.contract.ReplayingAppAttestApi
import app.snapsync.attest.contract.integrityInState
import app.snapsync.contracts.Binding
import app.snapsync.contracts.BindingKind
import app.snapsync.contracts.CallLog
import app.snapsync.contracts.DeviceIntegrityContract
import app.snapsync.contracts.DeviceIntegrityState
import app.snapsync.contracts.Entered
import app.snapsync.contracts.Host
import app.snapsync.contracts.replayerFor
import app.snapsync.contracts.verify
import app.snapsync.keychain.contract.RECORDINGS
import app.snapsync.ports.DeviceIntegrity
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * App Attest on an entitled device, REPLAYED (`docs/contracts.md`, "Record and replay"): the CURRENT
 * [IosDeviceIntegrity] runs against what iOS answered when
 * `test/contracts/recordings/DeviceIntegrity@IOS_DEVICE_APP.rec` was recorded, and the current clauses judge.
 *
 * What the App Attest replay proves is the adapter's half: the calls it makes, in order, and the
 * `clientDataHash` it computes from each challenge — the value the edge's verifier recomputes. The recorded
 * attestation and assertion bytes are masked (they are a device's credential, and the repository is public),
 * so whether Apple's bytes verify is not proven here; `api/test/attest.test.ts` proves it against a real
 * Apple fixture. A change that asks App Attest something else reads `Diverged`: re-record on
 * the device (the `rig-channel` runbook).
 */
class AttestReplayContractTest {

    private val key = object : Binding<DeviceIntegrityState, DeviceIntegrity> {
        override val host = Host.IOS_DEVICE_APP
        override val kind = BindingKind.Replay
        override val adapter = IosDeviceIntegrity::class
        override val reaches = setOf(DeviceIntegrityState.AVAILABLE)

        override fun create(state: DeviceIntegrityState, clauseId: String, log: CallLog): Entered<DeviceIntegrity> {
            if (state !in reaches) return Entered.Unreachable("the app process on a device has App Attest")
            return replayerFor(RECORDINGS, KEY, clauseId) { replayer ->
                integrityInState(ReplayingAppAttestApi(replayer), state, log, afterDispose = replayer::assertExhausted)
            }
        }
    }

    /**
     * The same service on a phone taken offline, replayed from its own recording. App Attest never answered there, so
     * the replay waits out a bound shortened from the composition's minute: the refusal is the bound's, whatever its length.
     */
    private val offline = object : Binding<DeviceIntegrityState, DeviceIntegrity> {
        override val host = Host.IOS_DEVICE_APP
        override val kind = BindingKind.Replay
        override val adapter = IosDeviceIntegrity::class
        override val precondition = "OFFLINE"
        override val reaches = setOf(DeviceIntegrityState.VENDOR_UNREACHABLE)

        override fun create(state: DeviceIntegrityState, clauseId: String, log: CallLog): Entered<DeviceIntegrity> {
            if (state !in reaches) return Entered.Unreachable("this recording holds a phone offline")
            return replayerFor(RECORDINGS, "$KEY.OFFLINE", clauseId) { replayer ->
                integrityInState(
                    ReplayingAppAttestApi(replayer),
                    state,
                    log,
                    answerWithin = 1.seconds,
                    afterDispose = replayer::assertExhausted,
                )
            }
        }
    }

    @Test
    fun `the recorded offline device satisfies the DeviceIntegrity contract`() = verify(
        DeviceIntegrityContract,
        offline,
    )

    @Test
    fun `the recorded device App Attest satisfies the DeviceIntegrity contract`() = verify(DeviceIntegrityContract, key)

    private companion object {
        const val KEY = "DeviceIntegrity@IOS_DEVICE_APP"
    }
}
