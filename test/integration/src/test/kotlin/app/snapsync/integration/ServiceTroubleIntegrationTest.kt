package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Acts
import app.snapsync.control.behaviour.Given
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.BackendFault
import app.snapsync.levers.LibraryPhotoKind
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.UiIntent
import kotlin.test.Test
import kotlin.time.Duration.Companion.days

/**
 * **Each way the service can fail one call** (`backend.answer`) — an error of its own, an update running, a build it
 * serves no more, a page that is no answer — met by every call whose failure the app acts on: none of them is taken for
 * a verdict, and the call is made again.
 */
class ServiceTroubleIntegrationTest {

    @Test
    @Verifies(
        spec = "photo-sharing",
        requirement = "A repeated upload is allowed in two cases and never shows twice",
        scenario = "An offline join may upload again, never duplicate",
    )
    fun a_rejoin_joins_whatever_trouble_its_own_listing_meets() = behaviour {
        given { extensionUploadsOnly() }

        for ((i, trouble) in TROUBLES.withIndex()) {
            val event = given {
                joinedEvent(name = "Party $i").also {
                    left()
                    gateOpenOn(it)
                }
            }
            whenever {
                trouble.meets("deviceFiles", this)
                confirmJoin()
            }
            then {
                event<WorldEvent.BackendReceived> { it.operation == "deviceFiles" }
                screen<Layer.Joined> { it.membership.eventId == event }
                settled { true }
            }
            given {
                step("the service's next answer good", act = { os.foreground() }, until = { settled { true } })
                left()
            }
        }
    }

    @Test
    @Verifies(
        spec = "photo-sharing",
        requirement = "A photo already in an event is not uploaded again for it",
        scenario = "Rejoining shares without re-uploading",
    )
    fun a_live_photo_listed_by_the_service_is_not_uploaded_again_and_one_with_an_unopenable_name_is() = behaviour {
        val event = given {
            val event = joinedEvent()
            step("a Live Photo and a photo taken", act = {
                library.add("LIVE", kind = LibraryPhotoKind.LIVE_PHOTO, date = Defaults.PHOTO_DATE)
                takePhoto("A")
                os.foreground()
            }, until = {
                times(3) { event<WorldEvent.SessionTransferCreated>() }
                settled { true }
            })
            step("both uploaded", act = { uploadSession.complete() }, until = {
                times(3) { event<WorldEvent.BytesStored>() }
                settled { true }
            })
            left()
            gateOpenOn(event)
            event
        }

        whenever { confirmJoin() }
        then {
            screen<Layer.Joined> { it.membership.eventId == event }
            never<WorldEvent.SessionTransferCreated>()
            settled { true }
        }

        given {
            left()
            gateOpenOn(event)
        }
        // The same listing, its names as no key of this event's seals them.
        whenever {
            backend.answer(
                "deviceFiles",
                200,
                """[{"assetId":"A","role":"primary","filename":"IMG.JPG"},""" +
                    """{"assetId":"LIVE","role":"live","filename":"${"A".repeat(60)}"}]""",
            )
            confirmJoin()
        }
        then { event<WorldEvent.SessionTransferCreated>() }
    }

    @Test
    @Verifies(
        spec = "manage-membership",
        requirement = "A failed rename keeps the dialog and never ends the membership",
        scenario = "A rename the service fails says which way",
    )
    fun a_rename_fails_by_whichever_call_of_it_meets_trouble() = behaviour {
        given { joinedEvent() }

        for (operation in listOf("getEvent", "changeEvent")) {
            for (trouble in TROUBLES) {
                whenever {
                    trouble.meets(operation, this)
                    rename("Ski Trip")
                }
                then {
                    event<WorldEvent.BackendReceived> { it.operation == operation }
                    never<WorldEvent.EventRenamed>()
                    settled { true }
                }
                given {
                    step("closed again", act = {
                        tap(UiIntent.RenameDismiss)
                        os.foreground()
                    }, until = {
                        settled { true }
                    })
                }
            }
        }

        whenever { rename("Ski Trip") }
        then { event<WorldEvent.EventRenamed> { it.name == "Ski Trip" } }
    }

    @Test
    @Verifies(
        spec = "privacy-security",
        requirement = "A refusal is told only while it stands",
        scenario = "No answer is not a refusal",
    )
    fun a_proof_renewal_that_meets_trouble_is_made_again() = behaviour {
        given { inFront() }

        for (operation in listOf("challenge", "renewToken")) {
            for (trouble in TROUBLES + Trouble(400, "invalid body")) {
                whenever {
                    trouble.meets(operation, this)
                    advance(PROOF_EXPIRED)
                    os.foreground()
                    heartbeat()
                }
                then {
                    event<WorldEvent.BackendReceived> { it.operation == operation }
                    settled { true }
                }
            }
        }

        whenever { createTheEvent() }
        then { event<WorldEvent.EventCreated>() }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "The service could not set up wakes",
    )
    fun a_push_registration_that_meets_trouble_is_made_at_the_next_opening() = behaviour {
        given { joinedEvent() }

        for (trouble in TROUBLES + Trouble(400, "invalid config")) {
            whenever {
                trouble.meets("putDevice", this)
                os.pushToken("DEADBEEF")
            }
            then {
                event<WorldEvent.BackendReceived> { it.operation == "putDevice" }
                never<WorldEvent.DeviceRegistered>()
                settled { true }
            }
        }

        whenever { os.pushToken("DEADBEEF") }
        then { event<WorldEvent.DeviceRegistered> { it.token == "DEADBEEF" } }
    }

    @Test
    @Verifies(
        spec = "manage-membership",
        requirement = "A confirmed leave is complete at once, even offline",
    )
    fun a_leave_that_meets_trouble_is_told_again_until_the_service_takes_it() = behaviour {
        given { joinedEvent() }

        whenever {
            TROUBLES.first().meets("leaveEvent", this)
            tap(UiIntent.LeaveEvent)
        }
        then {
            screen<Layer.CreateEvent>()
            settled { true }
        }
        for (trouble in TROUBLES.drop(1) + Trouble(400, "invalid id")) {
            whenever {
                trouble.meets("leaveEvent", this)
                os.foreground()
            }
            then {
                event<WorldEvent.BackendReceived> { it.operation == "leaveEvent" }
                settled { true }
            }
        }

        whenever { os.foreground() }
        then { event<WorldEvent.BackendReceived> { it.operation == "leaveEvent" } }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "A photo is never lost on the way",
        scenario = "A failed upload is retried",
    )
    fun a_cut_upload_goes_up_whatever_trouble_asking_for_its_standing_meets() = behaviour {
        given { uploadingLarge() }

        for (trouble in TROUBLES) {
            whenever {
                trouble.meets("uploadState", this)
                uploadSession.cutOff(primaryKey("A"), arrived = 40_000)
                os.foreground()
            }
            then {
                event<WorldEvent.BackendReceived> { it.operation == "uploadState" }
                settled { true }
            }
        }

        whenever { os.foreground() }
        then { settled { true } }
        whenever { uploadSession.complete() }
        then { event<WorldEvent.BytesStored> { it.asset == "A" } }
    }

    /** An event joined, and a camera's photo A handed to the app's session. */
    private suspend fun Given.uploadingLarge() {
        joinedEvent()
        step("A taken", act = {
            library.add("A", date = Defaults.PHOTO_DATE, size = 100_000)
            os.foreground()
        }, until = {
            event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") }
            settled { true }
        })
    }

    @Test
    @Verifies(
        spec = "photo-sharing",
        requirement = "A repeated upload is allowed in two cases and never shows twice",
        scenario = "An offline join may upload again, never duplicate",
    )
    fun a_rejoin_whose_own_listing_never_arrives_joins_all_the_same() = behaviour {
        val event = given {
            joinedEvent().also {
                left()
                gateOpenOn(it)
            }
        }

        whenever {
            backend.fail("deviceFiles", BackendFault.UNREACHABLE)
            confirmJoin()
        }
        then {
            screen<Layer.Joined> { it.membership.eventId == event }
            settled { true }
        }
    }

    /** One answer that is none: [status] with [body] and [headers]. */
    private class Trouble(val status: Int, val body: String, val headers: Map<String, String>? = null) {
        /** The next request to [operation] is answered so. */
        suspend fun meets(operation: String, acts: Acts) = acts.backend.answer(operation, status, body, headers)
    }

    private companion object {
        /** Past the 30 days a proof lasts. */
        val PROOF_EXPIRED = 31.days

        val TROUBLES = listOf(
            Trouble(500, "boom"),
            Trouble(503, "updating", mapOf("Retry-After" to "30")),
            Trouble(426, """{"error":"app too old"}"""),
            Trouble(200, "<html>a captive portal</html>"),
        )
    }
}
