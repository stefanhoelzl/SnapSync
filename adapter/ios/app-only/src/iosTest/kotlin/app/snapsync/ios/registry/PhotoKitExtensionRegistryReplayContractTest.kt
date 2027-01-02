package app.snapsync.ios.registry

import app.snapsync.contract.RECORDINGS
import app.snapsync.contract.ReplayingRegistrationApi
import app.snapsync.contract.registryInState
import app.snapsync.contract.registryWithoutMechanism
import app.snapsync.contract.replayedOsFact
import app.snapsync.contracts.Binding
import app.snapsync.contracts.BindingKind
import app.snapsync.contracts.CallLog
import app.snapsync.contracts.Entered
import app.snapsync.contracts.ExtensionRegistryContract
import app.snapsync.contracts.ExtensionRegistryState
import app.snapsync.contracts.Host
import app.snapsync.contracts.recordingName
import app.snapsync.contracts.replayerFor
import app.snapsync.contracts.verify
import app.snapsync.ports.ExtensionRegistry
import app.snapsync.ports.LibraryGrant
import kotlin.test.Test

/**
 * The device's extension registration, REPLAYED (`docs/contracts.md`, "Record and replay"): the CURRENT
 * [PhotoKitExtensionRegistry] runs against what iOS answered when the two recordings were taken — one under a full
 * photo grant, one under a partial grant — and the current clauses judge.
 *
 * An adapter that asks iOS something else reads `Diverged`: re-record on the device under both grants (the
 * `rig-channel` runbook). A recorded answer that violates a clause reads `Failed`, which re-recording does not fix.
 */
class PhotoKitExtensionRegistryReplayContractTest {

    private fun replay(
        grant: LibraryGrant,
        state: ExtensionRegistryState,
        clauseId: String,
        log: CallLog,
    ): Entered<ExtensionRegistry> =
        replayerFor(
            RECORDINGS,
            recordingName(ExtensionRegistryContract.name, Host.IOS_DEVICE_APP, grant),
            clauseId,
        ) { replayer ->
            registryInState(
                ReplayingRegistrationApi(replayer),
                replayedOsFact(replayer),
                state,
                log,
                afterDispose = replayer::assertExhausted,
            )
        }

    private val granted = object : Binding<ExtensionRegistryState, ExtensionRegistry> {
        override val host = Host.IOS_DEVICE_APP
        override val kind = BindingKind.Replay
        override val adapter = PhotoKitExtensionRegistry::class
        override val grant = LibraryGrant.GRANTED
        override val reaches = setOf(ExtensionRegistryState.RECORD_ABSENT, ExtensionRegistryState.RECORD_PRESENT)

        override fun create(state: ExtensionRegistryState, clauseId: String, log: CallLog): Entered<ExtensionRegistry> =
            if (state in reaches) {
                replay(
                    LibraryGrant.GRANTED,
                    state,
                    clauseId,
                    log,
                )
            } else {
                Entered.Unreachable("recorded under a partial grant")
            }
    }

    private val limited = object : Binding<ExtensionRegistryState, ExtensionRegistry> {
        override val host = Host.IOS_DEVICE_APP
        override val kind = BindingKind.Replay
        override val adapter = PhotoKitExtensionRegistry::class
        override val grant = LibraryGrant.LIMITED
        override val reaches =
            setOf(ExtensionRegistryState.UNDER_PARTIAL_GRANT, ExtensionRegistryState.RECORD_PRESENT_UNDER_PARTIAL_GRANT)

        override fun create(state: ExtensionRegistryState, clauseId: String, log: CallLog): Entered<ExtensionRegistry> =
            if (state in reaches) {
                replay(
                    LibraryGrant.LIMITED,
                    state,
                    clauseId,
                    log,
                )
            } else {
                Entered.Unreachable("recorded under a full grant")
            }
    }

    /** Recorded on the XS (iOS 18): the OS fact the registry is built on, and no call — the selector is not there. */
    private val noMechanism = object : Binding<ExtensionRegistryState, ExtensionRegistry> {
        override val host = Host.IOS_DEVICE_APP
        override val kind = BindingKind.Replay
        override val adapter = PhotoKitExtensionRegistry::class
        override val precondition = "BELOW_IOS_26_1"
        override val reaches = setOf(ExtensionRegistryState.NO_MECHANISM)

        override fun create(state: ExtensionRegistryState, clauseId: String, log: CallLog): Entered<ExtensionRegistry> {
            if (state !in reaches) return Entered.Unreachable("recorded where there is no mechanism")
            val name = recordingName(ExtensionRegistryContract.name, host, null, precondition)
            return replayerFor(RECORDINGS, name, clauseId) { replayer ->
                registryWithoutMechanism(
                    ReplayingRegistrationApi(replayer),
                    replayedOsFact(replayer),
                    log,
                    afterDispose = replayer::assertExhausted,
                )
            }
        }
    }

    @Test
    fun `the recorded device registry on an OS without the mechanism satisfies the contract`() =
        verify(ExtensionRegistryContract, noMechanism)

    @Test
    fun `the recorded device registry under a full grant satisfies the contract`() =
        verify(ExtensionRegistryContract, granted)

    @Test
    fun `the recorded device registry under a partial grant satisfies the contract`() =
        verify(ExtensionRegistryContract, limited)
}
