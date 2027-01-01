package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Given
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.BackendCall
import app.snapsync.levers.TransferEnd
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.Layer
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * **The operating system's time runs out while work is shared or slow to stop** (`docs/patterns.md`, "Runs, steps and
 * expiry"): the wake is answered within the grace whatever its work does, a wake whose time is up takes nothing from
 * another that still has some, and what was cut is done by the next. [OsCompletionIntegrationTest] holds the
 * plain cases.
 */
class TimeUpIntegrationTest {

    /** A joined member's photo waits to be shared, and a heartbeat wake waits on the service. */
    private suspend fun Given.wakeStuckPublishing() {
        joinedEvent()
        photoTaken("P")
        backgroundLaunch()
        step("a heartbeat wake waits on the service", act = {
            backend.hold(BackendCall.PUBLISH)
            heartbeat()
        }, until = { event<WorldEvent.BackendHeld> { it.call == BackendCall.PUBLISH } })
    }

    @Test
    @Verifies(spec = "delivery", requirement = "Photos travel without the app being opened")
    fun a_wake_whose_work_does_not_stop_in_time_is_released_at_the_grace_and_only_once() = behaviour {
        given { wakeStuckPublishing() }

        whenever {
            playedOs.expire()
            playedOs.expire() // told twice, as by its task and its background time: the first counts
            advance(GRACE)
        }
        then {
            event<WorldEvent.CompletionReleased> { !it.again }
            never<WorldEvent.ManifestPublished>()
        }

        whenever { backend.release(BackendCall.PUBLISH) }
        then {
            event<WorldEvent.ManifestPublished>()
            never<WorldEvent.CompletionReleased>()
        }
    }

    @Test
    @Verifies(spec = "delivery", requirement = "A photo is never lost on the way")
    fun an_opening_refused_background_time_does_nothing_and_the_next_one_shares_the_photo() = behaviour {
        given {
            joinedEvent()
            photoTaken("P")
        }

        whenever {
            backgroundTime.refuseNext()
            os.foreground()
        }
        then {
            never<WorldEvent.ManifestPublished>()
            settled { true }
        }

        whenever { os.foreground() }
        then { event<WorldEvent.ManifestPublished> { "P" in it.added } }
    }

    @Test
    @Verifies(spec = "delivery", requirement = "Photos travel without the app being opened")
    fun a_wake_still_granted_time_does_the_work_an_expired_one_waited_for_with_it() = behaviour {
        given {
            joinedEvent()
            photoTaken("P")
            step("an opening waits on the service", act = {
                backend.hold(BackendCall.PUBLISH)
                os.foreground()
            }, until = { event<WorldEvent.BackendHeld> { it.call == BackendCall.PUBLISH } })
            step("a heartbeat wake and an opening wait behind it", act = {
                heartbeat()
                os.foreground()
            }, until = { event<WorldEvent.HoldBegun>() })
        }

        // The app's background time is up; the heartbeat's own grant is not.
        whenever { backgroundTime.expireAll() }
        then { never<WorldEvent.CompletionReleased>() }

        whenever { backend.release(BackendCall.PUBLISH) }
        then { event<WorldEvent.CompletionReleased> { !it.again } }
    }

    @Test
    @Verifies(spec = "delivery", requirement = "A photo is never lost on the way")
    fun work_every_wake_stopped_waiting_for_is_left_to_the_next_wake() = behaviour {
        given {
            wakeStuckPublishing()
            step("an opening waits behind it", act = { os.foreground() }, until = { event<WorldEvent.HoldBegun>() })
        }

        whenever { playedOs.expire() }
        then {
            event<WorldEvent.WakeScheduled> { it.wake.wake == "heartbeat" }
            never<WorldEvent.CompletionReleased>()
        }

        whenever { backend.release(BackendCall.PUBLISH) }
        then {
            event<WorldEvent.CompletionReleased> { !it.again }
            settled { true }
        }

        // The grace of the runs that ended in time passes: nothing is answered twice.
        whenever { advance(GRACE) }
        then { never<WorldEvent.CompletionReleased>() }
    }

    @Test
    @Verifies(spec = "delivery", requirement = "A photo is never lost on the way")
    fun an_opening_during_a_join_sweeps_nothing_the_join_keeps() = behaviour {
        given {
            createdEvent()
            step("the join waits on the event's photo list", act = {
                backend.hold(BackendCall.UNION)
                confirmJoin()
            }, until = { event<WorldEvent.BackendHeld> { it.call == BackendCall.UNION } })
            step("opened again meanwhile", act = { os.foreground() }, until = { event<WorldEvent.HoldBegun>() })
        }

        whenever { backend.release(BackendCall.UNION) }
        then {
            screen<Layer.Joined>()
            settled { true }
        }

        // The event's key is the join's: were it swept, nothing could be shared.
        whenever {
            takePhoto("P")
            os.foreground()
        }
        then { event<WorldEvent.ManifestPublished> { "P" in it.added } }
    }

    @Test
    @Verifies(spec = "delivery", requirement = "A photo is never lost on the way")
    fun an_upload_android_stops_as_the_apps_time_runs_out_is_sent_again() = behaviour {
        given {
            androidProcess()
            joinedEvent()
            photos("A")
            step("A uploading, its process held awake", act = { os.foreground() }, until = {
                event<WorldEvent.SessionTransferCreated>()
                event<WorldEvent.HoldBegun> { it.name == "uploads" }
                settled { true }
            })
        }

        whenever { backgroundTime.expireAll() }
        then {
            event<WorldEvent.SessionTransferEnded> { it.outcome == TransferEnd.CANCELLED }
            event<WorldEvent.HoldEnded> { it.name == "uploads" }
            settled { true }
        }

        whenever { os.foreground() }
        then { settled { it.state.inFlight?.sessionTransfers.orEmpty().isNotEmpty() } }

        whenever { uploadSession.complete() }
        then {
            event<WorldEvent.BytesStored> { it.asset == "A" }
            settled { true }
        }
    }

    private companion object {
        /** The time a cancelled run is given to stop (`EXPIRY_GRACE`). */
        val GRACE = 2.seconds
    }
}
