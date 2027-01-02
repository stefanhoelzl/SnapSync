package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Given
import app.snapsync.control.behaviour.Seen
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.FileOp
import app.snapsync.levers.FilePlace
import app.snapsync.levers.KeychainItem
import app.snapsync.levers.WorldEvent
import kotlin.io.encoding.Base64
import kotlin.test.Test

/**
 * **An encrypted event's photo whose stored file does not open** (`downloadSession.finish` with the bytes the storage
 * holds): cut short, of a format this build does not know, sealed under another key, altered in any segment. None of its
 * bytes reaches the library; the photo is fetched again, and arrives once the file is whole.
 */
class DamagedDownloadIntegrationTest {

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Download problems delay photos, never corrupt or lose them",
        scenario = "A broken download is retried",
    )
    fun a_stored_file_that_does_not_open_never_arrives_and_the_whole_one_does() = behaviour {
        val (description, key) = given { encryptedDownload() }
        val whole = sealedFile(key, bindingOfDownload(description), LARGE)

        val damaged = mapOf(
            "cut inside its head" to whole.copyOf(20),
            "of an unknown version" to whole.altered(0),
            "under another key" to whole.altered(1),
            "with a head of another length" to whole.altered(9),
            "altered in its first segment" to whole.altered(100),
            "altered in its last segment" to whole.altered(whole.size - 1),
        )
        for ((_, stored) in damaged) {
            whenever { downloadSession.finish(base64Stored = Base64.encode(stored)) }
            then {
                never<WorldEvent.LibraryAssetCreated>()
                settled { true }
            }
            whenever { os.foreground() }
            then {
                event<WorldEvent.DownloadStarted>()
                settled { true }
            }
        }

        whenever { downloadSession.finish(base64Stored = Base64.encode(whole)) }
        then { event<WorldEvent.LibraryAssetCreated> { it.asset == imported() } }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Download problems delay photos, never corrupt or lose them",
        scenario = "A broken download is retried",
    )
    fun a_disk_that_fails_midway_through_opening_a_photo_only_delays_it() = behaviour {
        given { encryptedDownload() }

        for ((op, after) in listOf(
            FileOp.READ to 1,
            FileOp.READ to 2,
            FileOp.WRITE to 1,
            FileOp.WRITE to 2,
            FileOp.MOVE to 1,
        )) {
            whenever {
                files.fail(FilePlace.DOWNLOAD_STAGING, op, after = after)
                downloadSession.finish(base64Bytes = Base64.encode(LARGE))
            }
            then {
                event<WorldEvent.FilesFaulted> { it.place == FilePlace.DOWNLOAD_STAGING && it.op == op }
                never<WorldEvent.LibraryAssetCreated>()
                settled { true }
            }
            whenever { os.foreground() }
            then {
                event<WorldEvent.DownloadStarted>()
                settled { true }
            }
        }

        whenever { downloadSession.finish(base64Bytes = Base64.encode(LARGE)) }
        then { event<WorldEvent.LibraryAssetCreated> { it.asset == imported() } }
    }

    @Test
    @Verifies(
        spec = "sync-status",
        requirement = "Without the event's key nothing moves until the invite is opened",
    )
    fun a_download_that_lands_after_the_key_was_lost_is_not_opened() = behaviour {
        given {
            encryptedDownload()
            step("the event's key lost, and the app started again", act = {
                keychain.forget(KeychainItem.EVENT_KEY)
                host.relaunch()
            }, until = { settled { true } })
        }

        whenever { downloadSession.finish() }
        then {
            never<WorldEvent.LibraryAssetCreated>()
            settled { true }
        }
    }

    /** An encrypted event joined, and FQ's download on its way: its description, and the event's key. */
    private suspend fun Given.encryptedDownload(): Pair<String, ByteArray> {
        val key = keyOfInvite(inviteFor(joinedEvent()))
        lateinit var started: Seen<WorldEvent.DownloadStarted>
        step("FQ on its way", act = {
            publicBackend.foreignDevice(DEV_F, listOf("FQ"))
            os.foreground()
        }, until = {
            started = event<WorldEvent.DownloadStarted>()
            settled { true }
        })
        return started.value.description to key
    }

    private companion object {
        /** A photo of several segments. */
        val LARGE = ByteArray(200_000) { it.toByte() }

        fun ByteArray.altered(at: Int) = copyOf().also { it[at] = (it[at] + 1).toByte() }

        /** The file a download's description names: its device, asset, resource and event, a line each. */
        fun bindingOfDownload(description: String): Binding {
            val lines = description.lines()
            return Binding(event = lines[3], device = lines[0], asset = lines[1], role = "primary")
        }
    }
}
