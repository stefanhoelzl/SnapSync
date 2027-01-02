package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.PhotoGrant
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.DirectionCount
import app.snapsync.ui.state.Layer
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * **A photo library that answers a walk and not the look-ups after it** (`library.byIdReadable`), or stops answering
 * amid a walk as access is taken away: what it does not say is not guessed — nothing is shared, nothing is filed, and
 * nothing is saved twice — until it answers again.
 */
class UnseenLibraryIntegrationTest {

    @Test
    @Verifies(
        spec = "receiving-photos",
        requirement = "Received photos are never shared back",
        scenario = "A received photo stays out of the member's contribution",
    )
    fun a_photo_whose_name_the_library_does_not_tell_is_not_shared_until_it_does() = behaviour {
        given {
            joinedSavingToAlbum()
            receivedFrom(DEV_F, "FQ")
            step("the library answers no look-up", act = { library.byIdReadable(false) }, until = {})
        }

        whenever {
            takePhoto("A")
            os.foreground()
        }
        then {
            never<WorldEvent.SessionTransferCreated>()
            settled { true }
        }

        whenever {
            library.byIdReadable(true)
            os.foreground()
        }
        then { event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") } }
    }

    @Test
    @Verifies(
        spec = "receiving-photos",
        requirement = "Nothing arrives twice",
        scenario = "Killed while saving",
    )
    fun a_photo_saved_as_the_app_died_is_not_saved_again_while_the_library_cannot_say_it_is_there() = behaviour {
        given {
            joinedEvent()
            downloadStarted()
            step("killed once the library had created the photo", act = {
                library.suspendNextImport(afterCommit = true)
                downloadSession.finish()
            }, until = {
                event<WorldEvent.LibraryImportParked>()
                settled { true }
            })
        }

        whenever {
            library.byIdReadable(false)
            host.relaunch()
            os.foreground()
        }
        then {
            never<WorldEvent.LibraryAssetCreated>()
            settled { true }
        }

        whenever {
            library.byIdReadable(true)
            host.relaunch()
            os.foreground()
            advance(SCREEN_REREAD)
        }
        then {
            screen<Layer.Joined> { it.counts?.received == DirectionCount.Progress(1, 1) }
            never<WorldEvent.LibraryAssetCreated>()
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Losing photo access stops new uploads but lets in-flight ones finish",
        scenario = "Access returns",
    )
    fun access_taken_away_amid_a_walk_shares_nothing_and_its_return_shares_what_waited() = behaviour {
        given {
            joinedSavingToAlbum()
            step("A taken while the library's walks wait", act = {
                library.holdEnumeration(true)
                takePhoto("A")
                os.foreground()
            }, until = { event<WorldEvent.LibraryEnumerationHeld>() })
        }

        whenever {
            library.permission(PhotoGrant.DENIED)
            library.holdEnumeration(false)
        }
        then {
            never<WorldEvent.SessionTransferCreated>()
            settled { true }
        }

        whenever {
            library.permission(PhotoGrant.GRANTED)
            os.foreground()
        }
        then { event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") } }
    }

    @Test
    @Verifies(
        spec = "receiving-photos",
        requirement = "A reinstall recognises the received photos still in the library",
        scenario = "A reinstall recognises received photos",
    )
    fun a_reinstalled_phone_whose_library_does_not_answer_recognises_its_photos_once_it_does() = behaviour {
        val event = given {
            val event = joinedEvent()
            receivedFrom(DEV_F, "FQ")
            event
        }
        given {
            step("reinstalled", act = { host.reinstall() }, until = { settled { true } })
            inFront()
            gateOpenOn(event)
        }

        whenever {
            library.byIdReadable(false)
            confirmJoin()
        }
        then {
            screen<Layer.Joined> { it.membership.eventId == event }
            never<WorldEvent.LibraryAssetCreated>()
            settled { true }
        }

        whenever {
            library.byIdReadable(true)
            os.foreground()
        }
        then {
            never<WorldEvent.LibraryAssetCreated>()
            never<WorldEvent.DownloadStarted>()
            settled { true }
        }
    }

    private companion object {
        /** Long enough for the screen to re-read what changed, on mocked time. */
        val SCREEN_REREAD = 5.seconds
    }
}
