@file:OptIn(CompositionOnly::class)

package app.snapsync.android.work

import android.annotation.SuppressLint
import android.app.job.JobScheduler
import android.database.ContentObserver
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import androidx.work.workDataOf
import app.snapsync.android.gallery.MediaStoreSeeder
import app.snapsync.android.storage.context
import app.snapsync.contracts.grantedOf
import app.snapsync.inbound.Completion
import app.snapsync.inbound.CompositionOnly
import app.snapsync.ports.PlatformAssetId
import app.snapsync.ports.ScheduleResult
import app.snapsync.ports.WakeHandlers
import app.snapsync.ports.WakeId
import app.snapsync.ports.WakeNetwork
import app.snapsync.ports.WakeTrigger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * The library-change wake as this app's own JobScheduler job (`AndroidWake`): the Android facts no shared contract
 * states. WorkManager's misread of a swipe as a force-stop leaves it standing, it is re-armed from inside its own run
 * without stopping that run, and it withdraws the WorkManager request an older build left.
 */
class AndroidLibraryWakeTest {

    private val jobs get() = context.getSystemService(JobScheduler::class.java)
    private val seeded = mutableSetOf<PlatformAssetId>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        AndroidWake(context).cancel(WakeId.LibraryChanged)
        MediaStoreSeeder.delete(seeded)
    }

    /** The library-change jobs the system holds for this app, by id. */
    private fun pendingJobs(): Set<Int> =
        jobs.allPendingJobs.map { it.id }.filter { it in AndroidWake.LIBRARY_JOBS }.toSet()

    private fun newPhoto() {
        seeded += MediaStoreSeeder.seed(MediaStoreSeeder.CAMERA, "2001-01-04T12:00:00Z", count = 1)
    }

    private fun watch(adapter: AndroidWake) = runBlocking { adapter.schedule(WakeId.LibraryChanged, NOW) }

    /**
     * Capability `delivery`, "Swiping the app away on Android keeps uploading". After a swipe, the new photo's trigger
     * restarts the process, and WorkManager's start misreads the swipe's exit as a force-stop and cancels and
     * reschedules its jobs before the woken job is bound. This plays that cancellation (`rescheduleEligibleWork`, the
     * very call `ForceStopRunnable` makes then) between the photo and the job's run: the job still runs.
     *
     * The run is held open until the pending jobs are read: on a slow device the job can start while the photo is still
     * being saved, and a finished job is as absent from them as a cancelled one. The system lists a running job too.
     */
    @SuppressLint("RestrictedApi") // WorkManager's own force-stop handling, called as its start calls it.
    @Test
    fun `WorkManager’s force-stop handling leaves a woken library-change job to run`() {
        val woken = CompletableDeferred<Pair<WakeId, Completion>>()
        val expired = AtomicBoolean(false)
        val adapter = AndroidWake(context)
        adapter.inbound(
            WakeHandlers(
                grantedOf(expired = { expired.set(true) }) { id, completion -> woken.complete(id to completion) },
            ),
        )
        assertEquals(ScheduleResult.Scheduled, watch(adapter))
        newPhoto()
        WorkManagerImpl.getInstance(context).rescheduleEligibleWork()
        assertEquals(setOf(AndroidWake.LIBRARY_JOBS.first()), pendingJobs(), "the misread cancelled the woken job")
        val run = runBlocking { withTimeoutOrNull(WAIT_MILLIS) { woken.await() } }
        val (id, completion) = assertNotNull(run, "the new photo woke the app within a minute")
        assertEquals(WakeId.LibraryChanged, id)
        assertEquals(false, expired.get(), "the misread stopped the woken job's run")
        completion.complete()
    }

    /**
     * The core re-arms the library-change wake from inside its run. JobScheduler stops a running job whose id is
     * scheduled again, so the re-arm takes the other id: the run finishes, the re-arm waits for the next photo, and
     * that photo wakes the app again.
     *
     * One photo may wake the app more than once. MediaStore reports it when it is inserted and again when it is
     * published, and on a slow device the later reports come after the first has fired the job, so they fire its re-arm.
     * So every run is held to the same rule, however many there are: at its end the system holds both ids, its own and
     * its re-arm's. The second photo is added once the first one's reports and runs have ended, so that the run awaited
     * after it is its own.
     */
    @Test
    fun `a library-change wake re-armed from inside its own run is not stopped by it and wakes the app again`() {
        val heldAtEnd = Channel<Set<Int>>(Channel.UNLIMITED)
        val activity = Channel<Unit>(Channel.UNLIMITED)
        val expired = AtomicBoolean(false)
        val adapter = AndroidWake(context)
        adapter.inbound(
            WakeHandlers(
                // Answered off the delivery's own thread, as the core does: a run is only told of its expiry once its
                // delivery has returned.
                grantedOf(expired = { expired.set(true) }) { _, completion ->
                    scope.launch {
                        adapter.schedule(WakeId.LibraryChanged, NOW)
                        delay(REPLACE_WINDOW_MILLIS) // long enough for a reschedule of its own id to have stopped it
                        heldAtEnd.send(pendingJobs())
                        completion.complete()
                        activity.send(Unit)
                    }
                },
            ),
        )
        fun assertRun(held: Set<Int>) {
            assertEquals(AndroidWake.LIBRARY_JOBS.toSet(), held, "the re-arm took the other id")
            assertEquals(false, expired.get(), "the running wake finished rather than being stopped by its own re-arm")
        }
        fun assertWoken(message: String) =
            assertRun(assertNotNull(runBlocking { withTimeoutOrNull(WAIT_MILLIS) { heldAtEnd.receive() } }, message))
        observingPhotos(activity) {
            watch(adapter)
            newPhoto()
            assertWoken("a new photo woke the app")
            awaitQuiet(activity)
            generateSequence { heldAtEnd.tryReceive().getOrNull() }.forEach(::assertRun)
            val waiting = runBlocking {
                withTimeoutOrNull(WAIT_MILLIS) { while (pendingJobs().size != 1) delay(POLL_MILLIS) }
            }
            assertNotNull(waiting, "the run has ended and its re-arm alone waits for the next photo")
            newPhoto()
            assertWoken("the re-arm woke it again")
        }
    }

    /**
     * The core asks for the next wake as its run begins, and the run may last: a photo added while it does fires that
     * wake, which is delivered once the run has ended.
     */
    @Test
    fun `a photo added during a run wakes the app again once that run ends`() {
        val began = Channel<Completion>(Channel.UNLIMITED)
        val activity = Channel<Unit>(Channel.UNLIMITED)
        val adapter = AndroidWake(context)
        adapter.inbound(
            WakeHandlers(
                grantedOf { _, completion ->
                    scope.launch {
                        adapter.schedule(WakeId.LibraryChanged, NOW)
                        began.send(completion)
                    }
                },
            ),
        )
        fun nextRun() = runBlocking { withTimeoutOrNull(WAIT_MILLIS) { began.receive() } }
        observingPhotos(activity) {
            watch(adapter)
            newPhoto()
            val run = assertNotNull(nextRun(), "a new photo woke the app")
            awaitQuiet(activity) // the first photo's own reports are over
            newPhoto()
            awaitQuiet(activity)
            assertNull(began.tryReceive().getOrNull(), "no second run is delivered while one goes on")
            run.complete()
            assertNotNull(nextRun(), "the photo added during the run woke the app once it ended").complete()
        }
    }

    /** Runs [block] while each of MediaStore's reports of a photo is sent to [reports]. */
    private fun observingPhotos(reports: Channel<Unit>, block: () -> Unit) {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                reports.trySend(Unit)
            }
        }
        val photos = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        context.contentResolver.registerContentObserver(photos, true, observer)
        try {
            block()
        } finally {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    /** Waits until [activity] has been silent for longer than a report takes to fire a job and that job's run to end. */
    private fun awaitQuiet(activity: Channel<Unit>) = runBlocking {
        do {
            val active = withTimeoutOrNull(QUIET_MILLIS) { activity.receive() }
        } while (active != null)
    }

    /** A request from outside a run replaces whichever id is pending, and a cancel withdraws both. */
    @Test
    fun `a library-change request replaces the pending one and a cancel withdraws it`() {
        val adapter = AndroidWake(context)
        watch(adapter)
        watch(adapter)
        assertEquals(setOf(AndroidWake.LIBRARY_JOBS.first()), pendingJobs(), "a repeated request never stacks")
        adapter.cancel(WakeId.LibraryChanged)
        assertEquals(emptySet(), pendingJobs(), "a cancel leaves no library-change job")
    }

    /** Each wake has one scheduler: a wake asked for on the other kind's trigger is refused, never misfiled. */
    @Test
    fun `a wake asked for on the other kind’s trigger is refused`() {
        val adapter = AndroidWake(context)
        runBlocking {
            assertIs<ScheduleResult.Refused>(
                adapter.schedule(WakeId.LibraryChanged, WakeTrigger.After(Duration.ZERO, network = WakeNetwork.NONE)),
            )
            assertIs<ScheduleResult.Refused>(adapter.schedule(WakeId.Heartbeat, NOW))
        }
        assertEquals(emptySet(), pendingJobs())
    }

    /**
     * `PENDING_CLEANUPS.md`, "The library-change wake an older build left on WorkManager": an older build's watch is a
     * unique WorkManager request. Arming the job withdraws it, so the two never both fire for one photo.
     */
    @Test
    fun `arming the library-change wake withdraws the WorkManager request an older build left`() {
        val work = WorkManager.getInstance(context)
        val name = AndroidWake.nameOf(WakeId.LibraryChanged)
        val older = OneTimeWorkRequestBuilder<WakeWorker>()
            .setInputData(workDataOf(AndroidWake.ID to WakeId.LibraryChanged.name))
            .setConstraints(
                Constraints.Builder()
                    .addContentUriTrigger(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true)
                    .addContentUriTrigger(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true)
                    .setTriggerContentMaxDelay(LEGACY_DELAY.toJavaDuration())
                    .build(),
            )
            .build()
        work.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, older).result.get()
        suspend fun leftover() = withContext(Dispatchers.IO) {
            work.getWorkInfosForUniqueWork(name).get().count { !it.state.isFinished }
        }
        try {
            runBlocking { assertEquals(1, leftover(), "the older build's request stands before this build arms") }
            watch(AndroidWake(context))
            val gone = runBlocking { withTimeoutOrNull(WAIT_MILLIS) { while (leftover() > 0) delay(POLL_MILLIS) } }
            assertTrue(gone != null, "arming the job withdrew the older build's request")
        } finally {
            work.cancelUniqueWork(name).result.get()
        }
    }

    private companion object {
        /** A library change due within a second. */
        val NOW = WakeTrigger.LibraryChange(maxDelay = 1.seconds)

        /** The delay an older build asked for its library-change wake. */
        val LEGACY_DELAY = 60.seconds

        /** How long a wake the operating system owes is waited for: a library change is due within its 1 s delay. */
        const val WAIT_MILLIS = 60_000L

        /** Long enough for a reschedule of a running job's id to have stopped it, and for its re-arm to be recorded. */
        const val REPLACE_WINDOW_MILLIS = 1_000L

        /** Longer than a library change's 1 s delay and the run it fires, [REPLACE_WINDOW_MILLIS] long, together. */
        const val QUIET_MILLIS = 5_000L

        const val POLL_MILLIS = 100L
    }
}
