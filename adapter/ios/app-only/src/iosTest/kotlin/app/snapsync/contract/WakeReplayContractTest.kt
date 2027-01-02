package app.snapsync.contract

import app.snapsync.background.IosWake
import app.snapsync.contracts.Binding
import app.snapsync.contracts.BindingKind
import app.snapsync.contracts.CallLog
import app.snapsync.contracts.Entered
import app.snapsync.contracts.Host
import app.snapsync.contracts.ScheduledWakes
import app.snapsync.contracts.WakeContract
import app.snapsync.contracts.WakeOs
import app.snapsync.contracts.WakeState
import app.snapsync.contracts.replayerFor
import app.snapsync.contracts.verify
import kotlin.test.Test

/**
 * The entitled device's `BGTaskScheduler`, REPLAYED (`docs/contracts.md`, "Record and replay"): the CURRENT
 * [app.snapsync.background.IosWake] runs against what iOS answered when
 * `test/contracts/recordings/BackgroundScheduler@IOS_DEVICE_APP.rec` was recorded, and the current clauses judge.
 *
 * A change that asks iOS something else — another request attribute, another order, a call more or fewer — reads
 * `Diverged`: re-record on the device (the `rig-channel` runbook). A recorded answer that violates a clause reads
 * `Failed`, which re-recording does not fix.
 */
class WakeReplayContractTest {

    private val binding = object : Binding<WakeState, ScheduledWakes> {
        override val host = Host.IOS_DEVICE_APP
        override val kind = BindingKind.Replay
        override val adapter = IosWake::class
        override val reaches = setOf(WakeState.EMPTY, WakeState.DELIVERING)

        override fun create(state: WakeState, clauseId: String, log: CallLog): Entered<ScheduledWakes> {
            // A state this host does not present: another platform's fact, or one no binding here enters.
            if (state !in reaches) return Entered.Unreachable("$state is not a state this host presents")
            return replayerFor(RECORDINGS, RECORDING, clauseId) { replayer ->
                val tasks = ReplayingBackgroundTaskApi(replayer)
                val os = WakeOs(changeLibrary = { error(NO_LIBRARY_WAKE) }, endRunningWake = tasks::endRunningWake)
                schedulerInState(
                    tasks,
                    log,
                    os.takeIf { state == WakeState.DELIVERING },
                    afterDispose = replayer::assertExhausted,
                )
            }
        }
    }

    @Test
    fun `the recorded device scheduler satisfies the Wake contract`() =
        verify(WakeContract, binding)

    private companion object {
        const val RECORDING = "BackgroundScheduler@IOS_DEVICE_APP"
    }
}
