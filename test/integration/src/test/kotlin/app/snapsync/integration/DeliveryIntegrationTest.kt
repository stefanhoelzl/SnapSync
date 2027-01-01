package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Given
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.NetworkState
import app.snapsync.levers.PhotoGrant
import app.snapsync.levers.TransferEnd
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.JoinPhase
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.SwitchTo
import app.snapsync.ui.state.UiIntent
import kotlin.test.Test
import kotlin.time.Duration.Companion.minutes

/**
 * **Photos travel on their own** (capability `delivery`), over the real composed stack: uploads that outlive the app in
 * front, the network or a revoked grant; downloads a silent wake or the next opening brings, and that a leave, a
 * switch or a force-quit stops. The operator plays the operating system's sessions, its wakes and its network.
 */
class DeliveryIntegrationTest {

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Photos travel without the app being opened",
        scenario = "Uploads continue after the app is suspended",
    )
    fun uploads_continue_after_the_app_is_left_and_queued_photos_follow() = behaviour {
        given {
            joinedEvent()
            sessionFull()
        }

        whenever {
            os.background()
            uploadSession.complete()
        }
        then {
            times(SESSION_CAP) { event<WorldEvent.BytesStored>() }
            event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("P$SESSION_CAP") }
            never<WorldEvent.UiChanged>()
        }

        whenever { uploadSession.complete() }
        then { event<WorldEvent.BytesStored> { it.asset == "P$SESSION_CAP" } }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Photos travel without the app being opened",
        scenario = "Uploads wait for Wi-Fi when the member chose so",
    )
    fun a_photo_kept_off_mobile_data_uploads_in_the_background_once_on_wifi() = behaviour {
        given {
            joinedEvent()
            step("mobile data off", act = { tap(UiIntent.MobileData(SwitchTo.OFF)) }, until = { settled { true } })
            step("in the pocket, on mobile data", act = {
                os.background()
                network.set(NetworkState.RESTRICTED)
            }, until = { settled { true } })
            step("P1 taken, a wake hands it over", act = {
                takePhoto("P1")
                heartbeat()
            }, until = {
                event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("P1") }
                settled { true }
            })
        }

        whenever { uploadSession.complete() }
        then {
            never<WorldEvent.BytesStored>()
            settled { it.state.inFlight?.sessionTransfers == listOf(primaryKey("P1")) }
        }

        whenever {
            network.set(NetworkState.ONLINE)
            uploadSession.complete()
        }
        then {
            event<WorldEvent.BytesStored> { it.asset == "P1" }
            never<WorldEvent.UiChanged>()
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "A photo is never lost on the way",
        scenario = "Offline photos upload when the network returns",
    )
    fun a_photo_taken_offline_uploads_once_a_connection_is_back() = behaviour {
        given {
            joinedEvent()
            step("in the pocket, offline", act = {
                os.background()
                network(NetworkState.OFFLINE)
            }, until = { settled { true } })
            step("P1 taken offline, a wake runs", act = {
                takePhoto("P1")
                heartbeat()
            }, until = { settled { true } })
        }

        whenever {
            network(NetworkState.ONLINE)
            heartbeat()
            uploadSession.complete()
        }
        then {
            event<WorldEvent.BytesStored> { it.asset == "P1" }
            never<WorldEvent.UiChanged>()
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Download problems delay photos, never corrupt or lose them",
        scenario = "Offline, but already downloaded",
    )
    fun a_finished_download_is_saved_while_the_event_cannot_be_reached() = behaviour {
        given {
            joinedEvent()
            downloadStarted()
        }

        whenever {
            backend.offline(true)
            downloadSession.finish()
        }
        then {
            event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FQ")) }
            settled { it.state.libraryPhotos.orEmpty().any { photo -> photo.startsWith(imported("FQ")) } }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Losing photo access stops new uploads but lets in-flight ones finish",
        scenario = "Revoking access mid-upload",
    )
    fun revoking_access_lets_the_uploads_under_way_finish_and_starts_no_other() = behaviour {
        given {
            joinedEvent()
            sessionFull()
        }

        whenever {
            library.permission(PhotoGrant.DENIED)
            uploadSession.complete()
        }
        then {
            times(SESSION_CAP) { event<WorldEvent.BytesStored>() }
            never<WorldEvent.SessionTransferCreated>()
            settled { it.state.inFlight?.sessionTransfers.orEmpty().isEmpty() }
        }
    }

    @Test
    @Verifies(spec = "delivery", requirement = "Photos travel without the app being opened")
    fun on_android_a_plain_events_photo_is_uploaded_straight_from_the_library() = behaviour {
        // Android's uploader reads a photo from the library itself: a plain event's photo is handed over as the library
        // item, never staged as a file first.
        given {
            creatingPlain()
            androidProcess()
            joinedEvent()
            photos("A")
        }

        whenever { os.foreground() }
        then { event<WorldEvent.SessionTransferCreated>() }

        whenever { uploadSession.complete() }
        then { event<WorldEvent.BytesStored> { it.asset == "A" } }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Losing photo access stops new uploads but lets in-flight ones finish",
        scenario = "Revoking access mid-upload on Android",
    )
    fun an_upload_a_revoke_cut_off_on_android_is_uploaded_once_access_returns() = behaviour {
        // The app's part: nothing starts while access is off, and the upload the revoke cut off is retried once it
        // returns.
        given {
            androidProcess()
            joinedEvent()
            photos("A")
            step("A uploading", act = { os.foreground() }, until = {
                event<WorldEvent.SessionTransferCreated>()
                settled { true }
            })
        }

        // Revoked in Settings: the process ends with A's upload, and the app, opened while access is off, starts none.
        whenever {
            library.permission(PhotoGrant.DENIED)
            os.foreground()
        }
        then {
            event<WorldEvent.SessionTransferEnded> { it.outcome.how == TransferEnd.How.FAILED }
            never<WorldEvent.SessionTransferCreated>()
            settled { it.state.inFlight?.sessionTransfers.orEmpty().isEmpty() }
        }

        whenever {
            library.permission(PhotoGrant.GRANTED)
            os.foreground()
        }
        then {
            event<WorldEvent.SessionTransferCreated>()
            settled { true }
        }

        whenever { uploadSession.complete() }
        then { event<WorldEvent.BytesStored> { it.asset == "A" } }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Photos travel without the app being opened",
        scenario = "A new photo wakes the app on Android",
    )
    fun a_photo_taken_days_after_the_last_opening_wakes_the_app_and_uploads_on_android() = behaviour {
        // The app's part: it asks for the library-change wake, and the wake uploads the new photo with the app closed.
        given {
            androidLibraryWake()
            joinedEvent()
            step("the app closed for days", act = {
                os.background()
                host.relaunch(scene = false)
                advanceTo(DAYS_LATER)
            }, until = { settled { true } })
        }

        whenever { library.add("NEW", date = TAKEN_DAYS_LATER) }
        then {
            event<WorldEvent.SessionTransferCreated>()
            never<WorldEvent.UiChanged>()
            settled { true }
        }

        whenever { uploadSession.complete() }
        then { event<WorldEvent.BytesStored> { it.asset == "NEW" } }
    }

    /**
     * A wake can outlast its own look at the library by far — here the import it runs beside the uploads stalls. A photo
     * taken then is not in what that wake read, so it has to wake the app itself.
     */
    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Photos travel without the app being opened",
        scenario = "A new photo wakes the app on Android",
    )
    fun a_photo_taken_while_a_wake_still_works_wakes_the_app_again_on_android() = behaviour {
        given {
            androidLibraryWake()
            joinedEvent()
            downloadStarted()
            step("a received photo staged, its first import refused", act = {
                library.failNextImport()
                downloadSession.finish()
            }, until = { settled { true } })
            step("the app closed", act = { os.background() }, until = { settled { true } })
        }

        whenever {
            library.suspendNextImport()
            library.add("FIRST", date = Defaults.PHOTO_DATE)
        }
        then {
            event<WorldEvent.LibraryImportParked>()
            event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("FIRST") }
            settled { true }
        }

        whenever { library.add("SECOND", date = Defaults.PHOTO_DATE) }
        then { event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("SECOND") } }
    }

    @Test
    @Verifies(spec = "delivery", requirement = "Photos travel without the app being opened")
    fun without_the_library_change_wake_a_new_photo_waits_for_another_wake() = behaviour {
        given {
            joinedEvent()
            step("the app closed", act = {
                os.background()
                host.relaunch(scene = false)
            }, until = { settled { true } })
        }

        whenever { library.add("NEW", date = Defaults.PHOTO_DATE) }
        then {
            never<WorldEvent.SessionTransferCreated>()
            settled { true }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Losing photo access stops new uploads but lets in-flight ones finish",
        scenario = "No background permission prompt",
    )
    fun a_background_wake_before_access_was_ever_answered_asks_nothing_and_uploads_nothing() = behaviour {
        val event = given {
            joinedEvent().also {
                photoAccess(PhotoGrant.NOT_DETERMINED)
                photos("A")
                backgroundLaunch()
            }
        }

        whenever {
            heartbeat()
            os.silentPush(event)
            cycle()
        }
        then {
            never<WorldEvent.LibraryAccessAsked>()
            never<WorldEvent.SessionTransferCreated>()
            never<WorldEvent.UploadJobCreated>()
            never<WorldEvent.UiChanged>()
            settled { true }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Leaving or switching stops every transfer for the old event",
        scenario = "Leaving stops downloads",
    )
    fun leaving_saves_no_further_photo_and_keeps_those_saved() = behaviour {
        given {
            joinedEvent()
            downloadStarted(asset = "FQ")
            step("FQ saved", act = { downloadSession.finish() }, until = {
                event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FQ")) }
                settled { true }
            })
            downloadStarted(asset = "FR")
        }

        whenever {
            tap(UiIntent.LeaveEvent)
            downloadSession.finish()
        }
        then {
            never<WorldEvent.LibraryAssetCreated>()
            settled { it.state.libraryPhotos.orEmpty().any { photo -> photo.startsWith(imported("FQ")) } }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Leaving or switching stops every transfer for the old event",
        scenario = "A switch redirects uploads",
    )
    fun a_switch_sends_nothing_more_to_the_old_event_and_uploads_to_the_new_one() = behaviour {
        val (old, new) = given {
            val new = registeredEvent(name = "Anna's Wedding")
            val old = joinedEvent()
            step("A on its way to the old event", act = {
                takePhoto("A")
                os.foreground()
            }, until = {
                event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") }
                settled { true }
            })
            switchedTo(new)
            old to new
        }

        // The old event's upload, finished by the operating system after the switch, never reaches it.
        whenever { uploadSession.complete() }
        then {
            never<WorldEvent.BytesStored> { it.event == old }
            settled { true }
        }

        whenever {
            takePhoto("B")
            os.foreground()
        }
        then { event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("B") } }

        whenever { uploadSession.complete() }
        then {
            event<WorldEvent.BytesStored> { it.event == new && it.asset == "B" }
            never<WorldEvent.BytesStored> { it.event == old }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Leaving or switching stops every transfer for the old event",
        scenario = "Rejoining receives again",
    )
    fun a_member_who_left_and_joins_again_receives_the_others_photos() = behaviour {
        val next = given {
            val next = registeredEvent(name = "Anna's Wedding")
            joinedEvent()
            left()
            step("a fellow member shares to the next event", act = {
                publicBackend.foreignDevice(DEV_F, listOf("FQ"), event = next)
            }, until = { settled { true } })
            next
        }

        whenever { openLink(inviteLink(next)) }
        then { screen<Layer.JoiningEvent> { (it.phase as? JoinPhase.Detailed)?.step == READY } }

        whenever {
            confirmJoin()
            downloadSession.finish()
        }
        then {
            event<WorldEvent.DownloadStarted>()
            times(1) { event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FQ")) } }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "A wake brings new photos in the background",
    )
    @Verifies(
        spec = "app-experience",
        requirement = "Background wakes do their work without showing anything",
        scenario = "A silent notification wakes the app",
    )
    fun a_silent_wake_brings_a_new_photo_into_the_library_without_the_app_opened() = behaviour {
        val event = given {
            joinedEvent().also {
                pushToken(TOKEN)
                backgroundLaunch()
            }
        }

        whenever { publicBackend.foreignDevice(DEV_F, listOf("FQ")) }
        then { event<WorldEvent.PushSent> { it.event == event && it.token == TOKEN } }

        whenever { os.silentPush(event) }
        then { event<WorldEvent.DownloadStarted>() }

        whenever { downloadSession.finish() }
        then {
            times(1) { event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FQ")) } }
            never<WorldEvent.UiChanged>()
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "A large event wakes some members per photo",
    )
    fun a_member_the_service_did_not_wake_receives_the_photo_at_the_next_background_check() = behaviour {
        // The app's part: a phone no wake reaches brings the photo in at its own background check, without the app
        // opened. Whom the service wakes in a large event is the api's (`fanout-bound.test.ts`).
        given {
            joinedEvent()
            pushToken(TOKEN)
            backgroundLaunch()
        }

        whenever { publicBackend.foreignDevice(DEV_F, listOf("FQ")) }
        then {
            never<WorldEvent.DownloadStarted>()
            settled { true }
        }

        // A background check looks at the photo list at most hourly (the join just did), so the next one past the hour.
        whenever {
            advance(PAST_THE_HOURLY_CHECK)
            heartbeat()
        }
        then { event<WorldEvent.DownloadStarted>() }

        whenever { downloadSession.finish() }
        then {
            times(1) { event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FQ")) } }
            never<WorldEvent.UiChanged>()
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "Opening the app catches up",
    )
    fun opening_the_app_brings_a_photo_no_wake_announced() = behaviour {
        given {
            joinedEvent()
            backgroundLaunch()
        }

        whenever { publicBackend.foreignDevice(DEV_F, listOf("FQ")) }
        then {
            never<WorldEvent.DownloadStarted>()
            settled { true }
        }

        whenever {
            os.foreground()
            downloadSession.finish()
        }
        then {
            event<WorldEvent.DownloadStarted>()
            times(1) { event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FQ")) } }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "A force-quit stops receiving until the next opening",
    )
    fun after_a_force_quit_nothing_arrives_until_the_app_is_opened_and_then_everything_does() = behaviour {
        given {
            joinedEvent()
            downloadStarted(asset = "FQ")
            step("in the background", act = { os.background() }, until = { settled { true } })
        }

        whenever {
            playedOs.forceQuit()
            publicBackend.foreignDevice(DEV_F, listOf("FQ", "FR"))
            downloadSession.finish()
        }
        then {
            event<WorldEvent.ForceQuit>()
            never<WorldEvent.LibraryAssetCreated>()
            settled { true }
        }

        whenever {
            os.foreground()
            downloadSession.finish()
        }
        then {
            event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FQ")) }
            event<WorldEvent.LibraryAssetCreated> { it.asset.startsWith(imported("FR")) }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "A left event's wakes are ignored",
    )
    fun a_wake_for_a_left_event_downloads_nothing() = behaviour {
        val event = given {
            joinedEvent().also {
                pushToken(TOKEN)
                left()
            }
        }

        whenever {
            publicBackend.foreignDevice(DEV_F, listOf("FQ"), event = event)
            os.silentPush(event)
        }
        then {
            never<WorldEvent.BackendReceived> { it.operation == EVENT_FILES }
            never<WorldEvent.DownloadStarted>()
            settled { true }
        }
    }

    // ---- helpers --------------------------------------------------------------------------------

    /** More photos than the app's upload session holds at once, the app in front: the session full, two waiting. */
    private suspend fun Given.sessionFull() = step(
        "the session full, two photos waiting",
        act = {
            repeat(SESSION_CAP + 2) { takePhoto("P$it") }
            os.foreground()
        },
        until = {
            times(SESSION_CAP) { event<WorldEvent.SessionTransferCreated>() }
            settled { true }
        },
    )

    /** The invite of [next] opened, the switch confirmed, and [next] joined. */
    private suspend fun Given.switchedTo(next: String) {
        step(
            "the other event's invite opened, and the switch asked",
            act = { openLink(inviteLink(next)) },
            until = { screen<Layer.Joined> { (it.pendingSwitch?.phase as? JoinPhase.Detailed)?.step == READY } },
        )
        step(
            "the switch confirmed",
            act = { tap(UiIntent.ConfirmSwitch) },
            until = { screen<Layer.JoiningEvent> { (it.phase as? JoinPhase.Detailed)?.step == READY } },
        )
        step("switched to the other event", act = { confirmJoin() }, until = {
            screen<Layer.Joined> { it.membership.eventId == next }
            settled { true }
        })
    }

    private companion object {
        /** The live transfers the app uploader's session holds at once. */
        const val SESSION_CAP = 4
        const val TOKEN = "0a1b2c3d4e5f60718293a4b5c6d7e8f9"
        const val EVENT_FILES = "eventFiles"

        /** Past the hour within which a background check does not read the photo list again. */
        val PAST_THE_HOURLY_CHECK = 61.minutes

        /** Three days after the behaviour's start, the event still running — and a photo taken then. */
        const val DAYS_LATER = "2026-06-04T12:00:00Z"
        const val TAKEN_DAYS_LATER = "2026-06-04T11:00:00Z"
        val READY = JoinPhase.Detailed.Step.Ready
    }
}
