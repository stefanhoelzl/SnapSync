package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.PhotoKind
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.SyncHealth
import kotlin.test.Test

/** What another member shares that is no plain photo: a Live Photo, a video, and a file the library has no place for. */
class ReceivedMediaIntegrationTest {

    @Test
    @Verifies(
        spec = "receiving-photos",
        requirement = "Received photos arrive in full fidelity",
        scenario = "A Live Photo stays live",
    )
    fun a_live_photo_arrives_with_its_movie_and_a_video_arrives() = behaviour {
        given {
            joinedEvent()
            step("a Live Photo and a video on their way", act = {
                publicBackend.foreignDevice(DEV_F, listOf("LIVE"), kind = PhotoKind.LIVE_PHOTO)
                publicBackend.foreignDevice(DEV_G, listOf("VIDEO"), kind = PhotoKind.VIDEO)
                os.foreground()
            }, until = {
                times(3) { event<WorldEvent.DownloadStarted>() }
                settled { true }
            })
        }

        whenever { downloadSession.finish() }
        then {
            event<WorldEvent.LibraryAssetCreated> { it.asset == imported("LIVE") && it.names.size == 2 }
            event<WorldEvent.LibraryAssetCreated> { it.asset == imported("VIDEO", DEV_G) && it.names.size == 1 }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Download problems delay photos, never corrupt or lose them",
        scenario = "A photo the library rejects",
    )
    fun a_file_that_is_neither_a_photo_nor_a_video_is_not_saved_and_holds_up_nothing() = behaviour {
        given {
            joinedEvent()
            step("it is on its way", act = {
                publicBackend.foreignDevice(DEV_F, listOf("FILE"), kind = PhotoKind.UNKNOWN_TYPE)
                os.foreground()
            }, until = {
                event<WorldEvent.DownloadStarted>()
                settled { true }
            })
        }

        whenever { downloadSession.finish() }
        then {
            never<WorldEvent.LibraryAssetCreated>()
            screen<Layer.Joined> { it.health == SyncHealth.InSync }
            settled { true }
        }
    }

    private companion object {
        /** A second fellow member. */
        const val DEV_G = "9e570000-0000-4000-8000-0000000000a7"
    }
}
