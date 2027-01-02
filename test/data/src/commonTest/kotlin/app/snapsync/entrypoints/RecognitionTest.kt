@file:OptIn(CompositionOnly::class, ExperimentalCoroutinesApi::class)

package app.snapsync.entrypoints

import app.snapsync.application.membership.RefreshMembership
import app.snapsync.application.receiving.Listed
import app.snapsync.application.receiving.Receiver
import app.snapsync.application.receiving.RecognitionNeeded
import app.snapsync.application.receiving.RecognizeReceivedPhotos
import app.snapsync.data.event.EventDirectory
import app.snapsync.data.gallery.GrantRead
import app.snapsync.data.receiving.RecognitionRead
import app.snapsync.domain.receiving.RecognitionAsk
import app.snapsync.domain.receiving.UnionTrigger
import app.snapsync.inbound.Completion
import app.snapsync.inbound.CompositionOnly
import app.snapsync.mock.EntryEventsMock
import app.snapsync.mock.ThreadLabelMock
import app.snapsync.query.membership.MembershipQuery
import app.snapsync.scheduling.BackgroundEntryPoint
import app.snapsync.scheduling.DeliveryRun
import app.snapsync.scheduling.Runtime
import app.snapsync.scheduling.RuntimePorts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A recognition reads the event's union and the library, which a drain, a grant and a selection all ask for: asked for
 * by several of them at once, it runs once, and all go on from what that pass recorded.
 */
class RecognitionTest {

    private val receiver = Receiver()
    private val device = receiver.device

    private val recognition = Recognition(
        MembershipBranch(
            MembershipQuery(device.membership),
            RefreshMembership(
                device.membership,
                EventDirectory(device.gateway, device.cipher),
                device.keys,
                device.wallClock,
            ),
        ),
        RecognitionNeeded(receiver.passes, receiver.received, GrantRead(receiver.grant)),
        RecognizeReceivedPhotos(
            receiver.records,
            receiver.union,
            receiver.received,
            receiver.marked,
            device.identity,
            receiver.passes,
        ),
    )

    private inner class Asks(runtime: Runtime, private val request: RecognitionRequest) :
        BackgroundEntryPoint<Unit>(runtime) {
        override suspend fun run(arg: Unit, on: DeliveryRun) {
            on.steps { run(recognition, request) }
        }
    }

    private fun TestScope.runtime() = Runtime(
        backgroundScope.coroutineContext[Job],
        StandardTestDispatcher(testScheduler),
        RuntimePorts(backgroundTime = null, ThreadLabelMock(), EntryEventsMock().port()),
    )

    @Test
    fun `a selection, a drain and a grant asking at once read the event once`() = runTest {
        val membership = receiver.joined()
        receiver.listed += Listed("A")
        val answers = CompletableDeferred<Unit>()
        device.transport.held = { answers.await() }
        val runtime = runtime()

        for ((trigger, ask) in listOf(
            UnionTrigger.GRANT to RecognitionAsk.AFTER_SELECTION,
            UnionTrigger.WAKE to RecognitionAsk.BEFORE_IMPORTING,
            UnionTrigger.GRANT to RecognitionAsk.BEFORE_IMPORTING,
        )) {
            Asks(runtime, RecognitionRequest(trigger, ask)).handle(Unit, Completion.None)
            runCurrent()
        }
        assertEquals(1, device.transport.requests.size, "one reads while the others wait for it")

        answers.complete(Unit)
        runCurrent()

        assertIs<RecognitionRead.Recognised>(receiver.received.recognition(membership.event.id))
        assertEquals(1, device.transport.requests.size, "those that waited need no read of their own")
    }
}
