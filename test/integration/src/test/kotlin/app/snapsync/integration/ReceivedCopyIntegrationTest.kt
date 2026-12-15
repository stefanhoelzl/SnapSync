package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Expectations
import app.snapsync.control.behaviour.Given
import app.snapsync.control.behaviour.Seen
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.DirectionCount
import app.snapsync.ui.state.Layer
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * **A received photo the library holds again under a new identity is not shared back.** A gallery app's copy, a
 * restore from its recycle bin, a Photos duplicate: the library holds the same file, its name and SnapSync mark
 * included, as a photo the import never recorded — the incident of 2026-12-13, where an Android member's copy of a
 * received photo went back into the event (decision record `changes/keep-received-copies-out`). The member's own photo
 * goes out in every test, so none passes because nothing was shared.
 */
class ReceivedCopyIntegrationTest {

    /** [ASSET] received from [DEV_F] and imported; answers the import, whose names the copy keeps. */
    private suspend fun Given.received(): Seen<WorldEvent.LibraryAssetCreated> {
        lateinit var created: Seen<WorldEvent.LibraryAssetCreated>
        step("$DEV_F's $ASSET on its way", act = {
            publicBackend.foreignDevice(DEV_F, listOf(ASSET))
            os.foreground()
        }, until = {
            event<WorldEvent.DownloadStarted>()
            settled { true }
        })
        step("$ASSET arrived", act = { downloadSession.finish() }, until = {
            created = event<WorldEvent.LibraryAssetCreated> { it.asset == imported(ASSET) }
            settled { true }
        })
        return created
    }

    /** The library holds [ASSET] again as [COPY], under the name the import gave it. */
    private suspend fun Given.copied(created: Seen<WorldEvent.LibraryAssetCreated>) = step(
        "the gallery app copies $ASSET as $COPY",
        act = { library.add(COPY, date = Defaults.PHOTO_DATE, filename = created.value.names.first()) },
        until = { settled { true } },
    )

    private fun Expectations.onlyTheOwnPhotoIsShared() {
        event<WorldEvent.BytesStored> { it.asset == OWN }
        never<WorldEvent.BytesStored> { it.asset != OWN }
        never<WorldEvent.UploadJobCreated> { !it.job.startsWith("$OWN/") }
        never<WorldEvent.SessionTransferCreated> { !it.key.startsWith("$OWN/") }
        // Nothing announces the copy to the others as this member's, so no one receives it a second time.
        never<WorldEvent.ManifestPublished> { it.device != DEV_F && it.added.any { asset -> asset != OWN } }
        screen<Layer.Joined> { it.sharedTotal() == 1 }
        neverScreen<Layer.Joined> { (it.sharedTotal() ?: 0) > 1 }
    }

    @Test
    @Verifies(
        spec = "receiving-photos",
        requirement = "Received photos are never shared back",
        scenario = "A duplicated received photo is not shared back on iPhone",
    )
    fun a_copy_of_a_received_photo_in_an_iphone_library_is_not_shared() = behaviour {
        given {
            extensionUploadsOnly()
            joinedEvent()
            photos(OWN)
            copied(received())
        }
        whenever {
            uploadAll()
            advance(SCREEN_REREAD)
        }
        then { onlyTheOwnPhotoIsShared() }
    }

    @Test
    @Verifies(
        spec = "receiving-photos",
        requirement = "Received photos are never shared back",
        scenario = "A received photo the library stores again is not shared back",
    )
    fun a_copy_of_a_received_photo_in_an_android_library_is_not_shared() = behaviour {
        given {
            androidLibrary()
            appUploadsOnly()
            joinedEvent()
            copied(received())
        }
        // An Android phone has no extension: the app's own uploader walks, on a wake.
        whenever {
            takePhoto(OWN)
            heartbeat()
        }
        then {
            event<WorldEvent.SessionTransferCreated> { it.key == primaryKey(OWN) }
            event<WorldEvent.ManifestPublished> { OWN in it.added }
            never<WorldEvent.SessionTransferCreated> { COPY in it.key }
            never<WorldEvent.ManifestPublished> { published -> published.added.any { COPY in it } }
            settled { true }
        }
    }

    /** What the joined screen counts as the member's to share. */
    private fun Layer.Joined.sharedTotal(): Int? = (counts?.shared as? DirectionCount.Progress)?.total

    private companion object {
        const val ASSET = "FQ"
        const val COPY = "CP"
        const val OWN = "P1"

        /** Long enough for the joined screen to re-read what a change of the stores tells it. */
        val SCREEN_REREAD = 5.seconds
    }
}
