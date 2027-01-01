package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Given
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.KeychainItem
import app.snapsync.levers.QueueChange
import app.snapsync.levers.WorldEvent
import kotlin.test.Test

/**
 * **A change the operating system's upload queue refuses, and a job it presents that no build made** (`uploadQueue.refuse`,
 * `uploadQueue.misaddressed`): a retry it would not take and an acknowledgement it would not hear are asked again at the
 * next cycle, and a job addressed nowhere this app sends to is let go and told to the operator.
 */
@Verifies(
    spec = "delivery",
    requirement = "A photo is never lost on the way",
    scenario = "A failed upload is retried",
)
class QueueRefusalIntegrationTest {

    @Test
    fun a_retry_the_queue_refuses_is_offered_again_and_the_photo_goes_up() = behaviour {
        given {
            requested("A")
            step("its first attempt failed, and its retry refused", act = {
                uploadQueue.failJob(primaryJob("A"), "network")
                uploadQueue.refuse(QueueChange.RETRY)
                cycle()
            }, until = {
                never<WorldEvent.UploadJobCreated>()
                settled { primaryJob("A") in it.state.inFlight?.jobs.orEmpty() }
            })
        }

        whenever {
            cycle()
            uploadQueue.completeJob()
        }
        then { event<WorldEvent.BytesStored> { it.asset == "A" } }
    }

    @Test
    fun an_acknowledgement_the_queue_refuses_is_made_again_at_the_next_cycle() = behaviour {
        given { requested("A") }

        whenever {
            uploadQueue.completeJob()
            uploadQueue.refuse(QueueChange.ACKNOWLEDGE)
            cycle()
        }
        then {
            never<WorldEvent.UploadJobEnded>()
            never<WorldEvent.UploadJobCreated>()
            settled { true }
        }

        whenever { cycle() }
        then {
            event<WorldEvent.UploadJobEnded> { it.job == primaryJob("A") }
            never<WorldEvent.UploadJobCreated>()
        }
    }

    @Test
    fun a_job_addressed_nowhere_the_app_sends_to_is_let_go_and_told_to_the_operator() = behaviour {
        given { requested("A", "B", "C") }

        // One the queue offers a retry of, one that ended: neither names a photo of this member's.
        whenever {
            uploadQueue.misaddressed(primaryJob("A"), ELSEWHERE)
            uploadQueue.failJob(jobElsewhere, "network")
            uploadQueue.misaddressed(primaryJob("C"))
            uploadQueue.completeJob(primaryJob("C"))
            cycle()
        }
        then {
            event<WorldEvent.UploadJobEnded> { it.job == jobElsewhere }
            event<WorldEvent.UploadJobEnded> { it.job == primaryJob("C") }
            event<WorldEvent.EventReceived>()
        }

        // A job whose photo is the member's goes on beside it.
        whenever {
            uploadQueue.completeJob(primaryJob("B"))
            cycle()
        }
        then { event<WorldEvent.UploadJobEnded> { it.job == primaryJob("B") } }
    }

    @Test
    fun a_retry_the_phone_cannot_prove_itself_for_waits_until_it_can() = behaviour {
        given {
            requested("A")
            step("its first attempt failed, and the phone's proof gone", act = {
                uploadQueue.failJob(primaryJob("A"), "network")
                keychain.forget(KeychainItem.ATTEST_TOKEN)
                cycle()
            }, until = {
                never<WorldEvent.UploadJobCreated>()
                settled { true }
            })
        }

        whenever {
            os.foreground()
            cycle()
            uploadQueue.completeJob()
        }
        then { event<WorldEvent.BytesStored> { it.asset == "A" } }
    }

    /** An event joined whose photos go through the extension alone, and [photos]' jobs made. */
    private suspend fun Given.requested(vararg photos: String) {
        extensionUploadsOnly()
        joinedEvent()
        photos(*photos)
        step("their jobs made", act = { cycle() }, until = {
            times(photos.size) { event<WorldEvent.UploadJobCreated>() }
            settled { true }
        })
    }

    private companion object {
        const val ELSEWHERE = "https://elsewhere.example/inbox/7"

        /** The name the queue gives a job sent to [ELSEWHERE]. */
        const val jobElsewhere = "inbox/7"
    }
}
