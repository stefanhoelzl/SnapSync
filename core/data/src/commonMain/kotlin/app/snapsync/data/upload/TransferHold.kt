@file:OptIn(ExperimentalAtomicApi::class)

package app.snapsync.data.upload

import app.snapsync.domain.upload.CarriedTransfers
import app.snapsync.domain.upload.HoldEnd
import app.snapsync.domain.upload.HoldStart
import app.snapsync.domain.upload.TransferLifetime
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.inbound.Running
import app.snapsync.ports.BackgroundTime
import app.snapsync.ports.BackgroundTimeHold
import app.snapsync.ports.TransferSession
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * **The process's background time, held while its own transfers run.** Where the session's transfers end with the app's
 * process ([TransferSession.endsWithTheProcess]), leaving the app would freeze them: one hold is taken as the first
 * starts and ended once the last one's end is recorded. Where the operating system runs them (iOS), nothing is held.
 *
 * Its time being up is told on [timeUp], and its run stops every transfer ([stopAll]); each then reports its own end,
 * and a later run sends it again. The hold stays until the last of those ends: that is its cancellation unwinding.
 *
 * Told from the session's thread while a create runs on another, so every step is atomic.
 */
class TransferHold(private val session: TransferSession, private val time: BackgroundTime) {
    private val log = Log("TransferHold")
    private val running = MutableStateFlow(Carried(CarriedTransfers(), Grip()))

    /** Kept until it is followed, so a hold refused at once is not missed. */
    private val expired = Channel<Unit>(Channel.CONFLATED)

    /** The operating system's time for the transfers is up. */
    val timeUp: Flow<Unit> = expired.receiveAsFlow()

    /** The transfer tagged [tag] is about to be made — told before it is, so an end told at once finds it. */
    fun starting(tag: String): Unit = when (TransferLifetime.of(session.endsWithTheProcess)) {
        TransferLifetime.THE_PROCESS -> running.getAndUpdate { it.with(tag) }.started()
        TransferLifetime.THE_SYSTEM -> Unit
    }

    /** The transfer tagged [tag] ended and its end is recorded, or it was never made. */
    fun ended(tag: String) = running.getAndUpdate { it.without(tag) }.ended(tag)

    /** Stops every live transfer; each reports its end as any other. Its staged file stays, for the next send. */
    suspend fun stopAll() {
        val live = session.live()
        log.i("background time is up — transfers stopped, to be sent again on a later run", "live" of live.size)
        live.forEach { session.cancel(it) }
    }

    /** The [transfers] running now, and the [grip] held for them — a new one once the last has ended. */
    private inner class Carried(val transfers: CarriedTransfers, val grip: Grip) {
        fun with(tag: String) = Carried(transfers.with(tag), grip)

        fun without(tag: String) = Carried(transfers.without(tag), after(transfers.onEnd(tag)))

        /** A transfer joined these. */
        fun started(): Unit = when (transfers.onStart()) {
            HoldStart.BEGIN -> grip.take(time)
            HoldStart.HELD -> Unit
        }

        /** [tag]'s transfer left these. */
        fun ended(tag: String): Unit = when (transfers.onEnd(tag)) {
            HoldEnd.END -> grip.release()
            HoldEnd.NEEDED -> Unit
        }

        private fun after(end: HoldEnd): Grip = when (end) {
            HoldEnd.END -> Grip()
            HoldEnd.NEEDED -> grip
        }
    }

    /** One hold, from the first transfer's start to the last one's end — which may come while it is being begun. */
    private inner class Grip : Running {
        private val hold = AtomicReference<BackgroundTimeHold?>(null)
        private val needed = AtomicReference(HoldEnd.NEEDED)

        fun take(time: BackgroundTime) {
            hold.store(time.begin("uploads", this))
            begun()
        }

        fun release() {
            needed.store(HoldEnd.END)
            end()
        }

        private fun begun(): Unit = when (needed.load()) {
            HoldEnd.END -> end()
            HoldEnd.NEEDED -> Unit
        }

        private fun end() {
            hold.exchange(null)?.end()
        }

        override fun expire() {
            expired.trySend(Unit)
        }
    }
}
