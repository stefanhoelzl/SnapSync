package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.BackendFault
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.JoinPhase
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.RenameState
import app.snapsync.ui.state.ScreenMessage
import app.snapsync.ui.state.UiIntent
import kotlin.test.Test

/**
 * **An answer that decodes and still says nothing the app can use** (`backend.answer`): an id that is no id, a date that
 * is no instant, a name sealed beyond opening. Each is no answer — told like an unreachable service, acted on as nothing
 * — and the next good one is taken.
 */
class UnusableAnswersIntegrationTest {

    @Test
    @Verifies(
        spec = "join-event",
        requirement = "The join screen verifies the event before offering to join",
        scenario = "An unexpected failure never strands the user",
    )
    fun an_event_served_without_what_every_event_carries_is_a_load_that_failed() = behaviour {
        val (event, invite) = given {
            inFront()
            creatingPlain()
            registeredEvent().let { it to inviteFor(it) }
        }

        val unusable = listOf(
            details(event, name = null),
            details(event, name = "  "),
            details(event, startsAt = "yesterday"),
            details(event, endsAt = "tomorrow"),
            details(event, startsAt = SERVED_END, endsAt = SERVED_START),
            details(event, deletesAt = "never"),
        )
        for (answer in unusable) {
            whenever {
                backend.answer(GET_EVENT, OK, answer)
                openLink(invite)
            }
            then {
                screen<Layer.JoiningEvent> { it.phase == JoinPhase.LoadFailed }
                neverScreen<Layer.JoiningEvent> { it.phase is JoinPhase.Detailed }
            }
            whenever { tap(UiIntent.CancelJoin) }
            then { screen<Layer.CreateEvent>() }
        }

        // How long guests may join is no fact a membership rests on: unreadable, it costs that line alone.
        whenever {
            backend.answer(GET_EVENT, OK, details(event, openUntil = "a while"))
            openLink(invite)
        }
        then { screen<Layer.JoiningEvent> { it.eventId == event && it.phase is JoinPhase.Detailed } }
    }

    @Test
    @Verifies(
        spec = "join-event",
        requirement = "The join screen verifies the event before offering to join",
        scenario = "An unexpected failure never strands the user",
    )
    fun an_encrypted_event_whose_sealed_name_is_no_record_is_a_load_that_failed() = behaviour {
        val (event, invite) = given {
            inFront()
            registeredEvent().let { it to inviteFor(it) }
        }
        val key = keyOfInvite(invite)

        val records = listOf(
            // No envelope of this format: too long, no base64url, too short, of a version this build does not know.
            "A".repeat(2_000),
            "AQ/not+base64url",
            "AQ",
            "Ag" + "A".repeat(40),
            // Opened by the event's own key, and naming nothing: no JSON, no object, no name, a name that is no text.
            sealedRecord(key, "Summer Party"),
            sealedRecord(key, "[]"),
            sealedRecord(key, "{}"),
            sealedRecord(key, """{"name":{"en":"Summer Party"}}"""),
            sealedRecord(key, """{"name":7}"""),
        )
        for (record in records) {
            whenever {
                backend.answer(GET_EVENT, OK, details(event, name = null, sealedMeta = record, keyId = keyIdOf(key)))
                openLink(invite)
            }
            then {
                screen<Layer.JoiningEvent> { it.phase == JoinPhase.LoadFailed }
                neverScreen<Layer.JoiningEvent> { it.phase is JoinPhase.Detailed }
            }
            whenever { tap(UiIntent.CancelJoin) }
            then { screen<Layer.CreateEvent>() }
        }
    }

    @Test
    @Verifies(
        spec = "create-event",
        requirement = "A failed create says what went wrong",
        scenario = "A rejected name is reported as such",
    )
    fun what_the_service_says_of_a_create_is_what_the_host_is_told() = behaviour {
        given { inFront() }

        val answers = listOf(
            Triple(BAD_REQUEST, "invalid name", ScreenMessage.CREATE_NAME_REFUSED),
            Triple(BAD_REQUEST, "invalid body", ScreenMessage.CREATE_NAME_REFUSED),
            Triple(BAD_REQUEST, "invalid endsAt", ScreenMessage.CREATE_DATES_REFUSED),
            // Created, but under an id no event has.
            Triple(CREATED, served("no-event-id"), ScreenMessage.SERVICE_UNREACHABLE),
        )
        for ((status, body, told) in answers) {
            whenever {
                backend.answer("createEvent", status, body)
                createTheEvent()
            }
            then {
                screen<Layer.CreateEvent> { it.error == told }
                neverScreen<Layer.JoiningEvent>()
            }
        }
    }

    @Test
    @Verifies(
        spec = "manage-membership",
        requirement = "A failed rename keeps the dialog and never ends the membership",
        scenario = "A rename the service fails says which way",
    )
    fun a_rename_answered_unusably_keeps_the_name() = behaviour {
        val event = given {
            creatingPlain()
            joinedEvent()
        }

        val answers = listOf(
            Triple(BAD_REQUEST, "invalid name", ScreenMessage.RENAME_NAME_REFUSED),
            Triple(OK, served(event, name = ""), ScreenMessage.SERVICE_UNREACHABLE),
            Triple(NOT_FOUND, "event not found", ScreenMessage.RENAME_FAILED),
        )
        for ((status, body, told) in answers) {
            whenever {
                backend.answer("changeEvent", status, body)
                rename("Ski Trip")
            }
            then {
                screen<Layer.Joined> {
                    it.renameState == RenameState.Failed(told) && it.membership.name == Defaults.EVENT_NAME
                }
                neverScreen<Layer.CreateEvent>()
            }
        }
    }

    @Test
    @Verifies(
        spec = "manage-membership",
        requirement = "A failed rename keeps the dialog and never ends the membership",
        scenario = "A rename the service fails says which way",
    )
    fun an_encrypted_event_whose_record_cannot_be_read_now_is_not_renamed_and_later_is() = behaviour {
        val event = given { joinedEvent() }

        // The echo names the event under a key this phone does not hold: an answer it cannot understand.
        whenever {
            backend.answer(
                "changeEvent",
                OK,
                served(event, name = null, sealedMeta = "AQ" + "A".repeat(40), keyId = "00".repeat(8)),
            )
            rename("Ski Trip")
        }
        then { screen<Layer.Joined> { it.renameState == RenameState.Failed(ScreenMessage.SERVICE_UNREACHABLE) } }

        given {
            // The record a rename replaces the name in: gone, unanswered, and one the event's key does not open.
            for ((status, body) in listOf(
                NOT_FOUND to "event not found",
                BAD_GATEWAY to "upstream error",
                BAD_REQUEST to "invalid id",
                OK to details(event, name = null, sealedMeta = "AQ" + "A".repeat(40)),
            )) {
                step("a rename whose record reads $status", act = {
                    backend.answer(GET_EVENT, status, body)
                    rename("Ski Trip")
                }, until = {
                    screen<Layer.Joined> { it.renameState is RenameState.Failed }
                    never<WorldEvent.EventRenamed>()
                })
            }
        }

        // An event created encrypted before names were sealed is still named readably: its first record is made.
        whenever {
            backend.answer(GET_EVENT, OK, details(event, name = Defaults.EVENT_NAME))
            rename("Ski Trip")
        }
        then { event<WorldEvent.EventRenamed> { it.event == event && it.name == "Ski Trip" } }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Download problems delay photos, never corrupt or lose them",
    )
    fun a_photo_list_the_app_cannot_go_on_from_brings_nothing_and_the_next_one_does() = behaviour {
        val event = given {
            creatingPlain()
            joinedEvent().also { fellowMember(DEV_F, "FQ") }
        }

        val pages = listOf(
            "soon" to "[]",
            "1" to photoList(device = "no-device"),
            "1" to photoList(device = DEV_F, filename = ""),
        )
        for ((cursor, page) in pages) {
            whenever {
                backend.answer("eventFiles", OK, page, mapOf("SnapSync-Cursor" to cursor))
                os.silentPush(event)
            }
            then {
                event<WorldEvent.BackendReceived> { it.operation == "eventFiles" }
                never<WorldEvent.DownloadStarted>()
                settled { true }
            }
        }

        whenever { os.foreground() }
        then { event<WorldEvent.DownloadStarted>() }
    }

    @Test
    @Verifies(
        spec = "photo-sharing",
        requirement = "A repeated upload is allowed in two cases and never shows twice",
        scenario = "An offline join may upload again, never duplicate",
    )
    fun a_rejoin_whose_own_listing_says_nothing_usable_still_joins_and_shares() = behaviour {
        given {
            creatingPlain()
            extensionUploadsOnly()
        }

        val listings = listOf(
            OK to """[{"assetId":"a/b","role":"primary","filename":"IMG.JPG"}]""",
            OK to """[{"assetId":"OLD","role":"primary","filename":""}]""",
            FORBIDDEN to "not this device",
            BAD_REQUEST to "invalid id",
            OK to "<html>",
        )
        listings.forEachIndexed { i, (status, listing) ->
            val photo = "A$i"
            val event = given {
                joinedEvent(name = "Party $i").also {
                    photos(photo)
                    uploaded(photo)
                    left()
                    gateOpenOn(it)
                }
            }
            whenever {
                backend.answer("deviceFiles", status, listing)
                confirmJoin()
            }
            then {
                event<WorldEvent.BackendReceived> { it.operation == "deviceFiles" }
                screen<Layer.Joined> { it.membership.eventId == event }
                settled { true }
            }
            given { left() }
        }
    }

    @Test
    @Verifies(
        spec = "privacy-security",
        requirement = "A refused phone's proof decides the cause named",
    )
    fun a_proof_refused_for_no_named_reason_is_told_as_one_the_service_does_not_recognise() = behaviour {
        given {
            step("no proof minted yet", act = {
                backend.fail(MINT, BackendFault.UNREACHABLE, times = 10_000)
            }, until = {})
            inFront()
        }

        for ((status, body) in listOf(BAD_REQUEST to "invalid body", UNAUTHORIZED to "attestation rejected: odd")) {
            whenever {
                backend.recover(MINT)
                backend.answer(MINT, status, body)
                createTheEvent()
            }
            then {
                screen<Layer.CreateEvent> { it.error == ScreenMessage.DEVICE_UNVERIFIABLE }
                never<WorldEvent.EventCreated>()
            }
        }
    }

    @Test
    @Verifies(
        spec = "manage-membership",
        requirement = "A confirmed leave is complete at once, even offline",
    )
    fun a_leave_owed_to_an_event_deleted_meanwhile_is_not_sent_again() = behaviour {
        val event = given {
            val event = joinedEvent()
            step("left while the service is unreachable", act = {
                backend.fail(LEAVE, BackendFault.UNREACHABLE)
                tap(UiIntent.LeaveEvent)
            }, until = {
                screen<Layer.CreateEvent>()
                settled { true }
            })
            step("the event deleted", act = { backend.sweep(event) }, until = {})
            event
        }

        whenever { os.foreground() }
        then {
            event<WorldEvent.BackendReceived> { it.operation == LEAVE && event in it.url.orEmpty() }
            settled { true }
        }
        whenever { os.foreground() }
        then {
            never<WorldEvent.BackendReceived> { it.operation == LEAVE }
            settled { true }
        }
    }

    @Test
    @Verifies(
        spec = "join-event",
        requirement = "A failed join is told and leaves nothing half-joined",
        scenario = "A failed join is retryable and leaves nothing behind",
    )
    fun a_join_the_service_no_longer_knows_the_event_for_joins_nothing() = behaviour {
        given { createdEvent() }

        for ((status, body) in listOf(NOT_FOUND to "event not found", BAD_REQUEST to "invalid id")) {
            whenever {
                backend.answer("joinEvent", status, body)
                confirmJoin()
            }
            then {
                screen<Layer.JoiningEvent> { (it.phase as? JoinPhase.Detailed)?.step == JoinPhase.Detailed.Step.CommitFailed }
                neverScreen<Layer.Joined>()
            }
        }
    }

    private companion object {
        const val GET_EVENT = "getEvent"
        const val MINT = "mintToken"
        const val LEAVE = "leaveEvent"
        const val OK = 200
        const val CREATED = 201
        const val BAD_REQUEST = 400
        const val UNAUTHORIZED = 401
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val BAD_GATEWAY = 502

        /** A page of one photo of [device]'s, its file named [filename]. */
        fun photoList(device: String, filename: String = "IMG.HEIC") =
            """[{"deviceId":"$device","assetId":"FQ","creationDate":"${Defaults.PHOTO_DATE}","resources":[""" +
                """{"role":"primary","contentType":"image/heic","key":"FQ-primary.heic","filename":"$filename"}]}]"""
    }
}
