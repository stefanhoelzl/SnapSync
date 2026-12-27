package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.WorldEvent
import kotlin.test.Test

/**
 * **An upload that fails the moment it starts** — an Android phone woken without a network, whose transfer ends before
 * the app has recorded that it began (SNAPSYNC-82: the photo was never sent, and every other member waited for it).
 */
class InstantUploadFailureIntegrationTest {

    @Test
    @Verifies(spec = "delivery", requirement = "A photo is never lost on the way")
    fun a_photo_whose_upload_failed_at_once_is_shared_at_the_next_opening() = behaviour {
        given {
            appUploadsOnly()
            androidProcess()
            joinedEvent()
            photos("A")
        }

        whenever {
            uploadSession.failAtOnce(true)
            os.foreground()
        }
        then {
            event<WorldEvent.SessionTransferEnded> { it.key == primaryKey("A") }
            settled { true }
        }

        whenever {
            uploadSession.failAtOnce(false)
            os.foreground()
        }
        then { event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") } }
        whenever { uploadSession.complete() }
        then { event<WorldEvent.BytesStored> { it.asset == "A" } }
    }
}
