package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.KeychainItem
import app.snapsync.levers.StoreFault
import app.snapsync.levers.WorldEvent
import app.snapsync.levers.WriteKind
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.SyncHealth
import kotlin.test.Test

/**
 * **A Keychain or a database that stops answering while photos are on their way**: no photo is opened, sent or recorded
 * on a guess, and each goes its way once the phone answers again.
 */
class LostKeyAmidTransfersIntegrationTest {

    @Test
    @Verifies(spec = "sync-status", requirement = "Without the event's key nothing moves until the invite is opened")
    fun a_download_that_lands_in_a_process_without_the_key_is_not_saved() = behaviour {
        given {
            joinedEvent()
            downloadStarted()
            step("the event's key lost", act = { keychain.forget(KeychainItem.EVENT_KEY) }, until = {})
            backgroundLaunch()
        }

        whenever {
            os.backgroundTransfers(DOWNLOAD_SESSION)
            downloadSession.finish()
        }
        then {
            event<WorldEvent.DownloadEnded>()
            never<WorldEvent.LibraryAssetCreated>()
            settled { true }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "A locked phone delays uploads and never ends the membership",
    )
    fun a_download_that_lands_while_the_key_cannot_be_read_is_downloaded_again() = behaviour {
        given {
            joinedEvent()
            downloadStarted()
            step("the Keychain refuses the event's key", act = {
                keychain.fail(KeychainItem.EVENT_KEY, StoreFault.READ, MANY)
            }, until = {})
            backgroundLaunch()
        }

        whenever {
            os.backgroundTransfers(DOWNLOAD_SESSION)
            downloadSession.finish()
        }
        then {
            event<WorldEvent.DownloadEnded>()
            never<WorldEvent.LibraryAssetCreated>()
            settled { true }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "A photo is never lost on the way",
        scenario = "A failed upload is retried",
    )
    fun ios_uploader_drops_a_refused_proof_it_may_not_even_clear_and_shares_later() = behaviour {
        given {
            extensionUploadsOnly()
            joinedEvent()
            photos("A")
        }

        whenever {
            backend.refuseNextCredential()
            keychain.fail(KeychainItem.ATTEST_TOKEN, StoreFault.WRITE)
            cycle()
        }
        then { settled { true } }

        whenever {
            os.foreground()
            cycle()
            uploadQueue.completeJob()
        }
        then { event<WorldEvent.BytesStored> { it.asset == "A" } }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "A photo is never lost on the way",
        scenario = "A failed upload is retried",
    )
    fun a_proof_ios_uploader_cannot_read_stops_nothing_for_good() = behaviour {
        given {
            extensionUploadsOnly()
            joinedEvent()
            photos("A")
        }

        for (item in listOf(KeychainItem.ATTEST_TOKEN, KeychainItem.DEVICE_ID, KeychainItem.EVENT_KEY)) {
            whenever {
                keychain.fail(item, StoreFault.READ, MANY)
                cycle()
            }
            then {
                never<WorldEvent.BytesStored>()
                settled { true }
            }
        }
    }

    @Test
    @Verifies(
        spec = "receiving-photos",
        requirement = "Received photos are never shared back",
        scenario = "A received photo stays out of the member's contribution",
    )
    fun names_the_phone_cannot_record_are_read_again_and_the_photo_is_shared() = behaviour {
        given {
            joinedEvent()
            receivedFrom(DEV_F, "FQ")
            step("no name can be recorded", act = {
                databases.fail("ledger.db", "assetMark", WriteKind.INSERT, MANY)
            }, until = {})
        }

        whenever {
            takePhoto("A")
            os.foreground()
        }
        then { event<WorldEvent.SessionTransferCreated> { it.key == primaryKey("A") } }
    }

    @Test
    @Verifies(
        spec = "manage-membership",
        requirement = "A confirmed leave is complete at once, even offline",
    )
    fun a_taken_leave_the_phone_cannot_strike_off_is_told_once_more() = behaviour {
        given {
            joinedEvent()
            step("no leave can be struck off", act = {
                databases.fail("ledger.db", "pendingLeave", WriteKind.DELETE)
            }, until = {})
            left()
        }

        whenever { os.foreground() }
        then { event<WorldEvent.BackendReceived> { it.operation == "leaveEvent" } }
        whenever { os.foreground() }
        then {
            never<WorldEvent.BackendReceived> { it.operation == "leaveEvent" }
            settled { true }
        }
    }

    @Test
    @Verifies(spec = "sync-status", requirement = "A device that lost the event's key asks for its invite")
    fun a_phone_without_the_key_reads_what_it_holds_again_after_an_answer_it_cannot_use() = behaviour {
        given {
            joinedEvent()
            receivedFrom(DEV_F, "FQ")
            step("the event's key lost", act = {
                keychain.forget(KeychainItem.EVENT_KEY)
                host.relaunch()
                os.foreground()
            }, until = {
                screen<Layer.Joined> { it.health == SyncHealth.KeyLost }
                settled { true }
            })
        }

        val answers = listOf(
            Triple(500, "boom", emptyMap()),
            Triple(400, "invalid cursor", emptyMap()),
            Triple(200, "<html>", emptyMap()),
            Triple(200, "[]", mapOf("SnapSync-Cursor" to "soon")),
        )
        for ((status, body, headers) in answers) {
            whenever {
                publicBackend.foreignDevice(DEV_F, listOf("F$status${body.length}"))
                backend.answer("eventFiles", status, body, headers)
                os.foreground()
            }
            then {
                never<WorldEvent.LibraryAssetCreated>()
                neverScreen<Layer.Joined> { it.health != SyncHealth.KeyLost }
                settled { true }
            }
        }
    }

    private companion object {
        const val MANY = 1_000
    }
}
