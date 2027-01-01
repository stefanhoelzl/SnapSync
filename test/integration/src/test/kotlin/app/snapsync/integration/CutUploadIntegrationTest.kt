package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Given
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.WorldEvent
import kotlin.test.Test

/**
 * **An upload whose connection drops on the way** (`uploadSession.cutOff`): the next attempt asks the service how far
 * the file came and sends the rest — or its last byte alone, when only the answer was lost.
 */
@Verifies(
    spec = "delivery",
    requirement = "A photo is never lost on the way",
    scenario = "A failed upload is retried",
)
class CutUploadIntegrationTest {

    @Test
    fun an_upload_cut_midway_goes_on_where_its_bytes_stopped() = behaviour {
        given { uploadingLarge() }

        whenever {
            uploadSession.cutOff(primaryKey("A"), arrived = ARRIVED)
            os.foreground()
        }
        then {
            event<WorldEvent.BackendReceived> { it.operation == "uploadState" }
            event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") }
            settled { true }
        }

        whenever { uploadSession.complete() }
        then {
            event<WorldEvent.BackendReceived> { it.header(RANGE).orEmpty().startsWith("bytes $ARRIVED-") }
            event<WorldEvent.BytesStored> { it.asset == "A" }
        }
    }

    @Test
    fun an_upload_that_arrived_whole_and_lost_its_answer_is_confirmed_by_its_last_byte() = behaviour {
        given { uploadingLarge() }

        whenever {
            uploadSession.cutOff(primaryKey("A"))
            os.foreground()
        }
        then {
            event<WorldEvent.BytesStored> { it.asset == "A" }
            event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") }
            settled { true }
        }

        whenever { uploadSession.complete() }
        then {
            event<WorldEvent.BackendReceived> { LAST_BYTE.matches(it.header(RANGE).orEmpty()) }
            settled { it.state.inFlight?.jobs.orEmpty().isEmpty() }
        }
    }

    @Test
    fun a_cut_upload_whose_standing_is_no_number_or_refused_goes_whole() = behaviour {
        given { uploadingLarge() }

        for ((status, offset) in listOf(200 to "most of it", 403 to "0", 400 to "0", 401 to "0", 426 to "0")) {
            whenever {
                backend.answer("uploadState", status, "", mapOf("Upload-Offset" to offset))
                uploadSession.cutOff(primaryKey("A"), arrived = ARRIVED)
                os.foreground()
            }
            then {
                event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") }
                settled { true }
            }
        }

        whenever { uploadSession.complete() }
        then {
            event<WorldEvent.BackendReceived> { it.operation == "uploadResource" && it.header(RANGE) == null }
            event<WorldEvent.BytesStored> { it.asset == "A" }
        }
    }

    /** An event joined, and a camera's photo A handed to the app's session. */
    private suspend fun Given.uploadingLarge() {
        joinedEvent()
        step("A taken", act = {
            library.add("A", date = Defaults.PHOTO_DATE, size = SIZE)
            os.foreground()
        }, until = {
            event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") }
            settled { true }
        })
    }

    private companion object {
        const val SIZE = 100_000
        const val ARRIVED = 40_000L
        const val RANGE = "Content-Range"
        val LAST_BYTE = Regex("""bytes (\d+)-\1/\d+""")
    }
}
