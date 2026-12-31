package app.snapsync.integration

import app.snapsync.control.behaviour.Acts
import app.snapsync.control.behaviour.Given
import app.snapsync.levers.PhotoGrant
import app.snapsync.levers.TransferEnd
import app.snapsync.levers.WorldEvent

// The shared steps that move a member's own photos to the event through the OS-driven extension (`Steps.kt` holds the
// rest).

/** Everything the cycle picks up uploaded: a cycle, every job the OS holds landing, and a cycle to settle and publish. */
suspend fun Acts.uploadAll() {
    cycle()
    uploadQueue.completeJob()
    cycle()
}

/** The own photos [ids] uploaded through the extension ([uploadAll]), their bytes stored, and whatever followed done. */
suspend fun Given.uploaded(vararg ids: String) = step("${ids.joinToString()} uploaded", act = { uploadAll() }, until = {
    ids.forEach { id -> event<WorldEvent.BytesStored> { it.asset == id } }
    settled { true }
})

/**
 * The phone runs iOS 26.1 or later, which carries iOS's own background uploader: a fact the app reads at launch, so the
 * process is started again over it, in front, as a member opening the app finds it.
 */
suspend fun Given.iosUploaderCarried() = step(
    "iOS's own uploader carried",
    act = {
        extensionRegistry.carried(true)
        host.relaunch(scene = true)
    },
    until = { settled { true } },
)

/**
 * Own photos [ids], already in the library, found and declared while neither uploader takes them: no job is made and the
 * app's session is full. Once the app uploads ([theAppUploads]), its top-up — the first step of its pass — looks each one
 * up again before its transfer.
 */
suspend fun Given.declaredWithNoJob(vararg ids: String) {
    step("the app's session full, the queue taking no job", act = {
        uploadSession.transferLimit(0)
        uploadQueue.jobLimit(0)
    }, until = {})
    step("${ids.joinToString()} found and declared, no job made", act = { cycle() }, until = {
        ids.forEach { id -> event<WorldEvent.ManifestPublished> { id in it.added } }
        settled { true }
    })
}

/** The app's session takes transfers again, and the member opens the app: its pass runs at once. */
suspend fun Acts.theAppUploads() {
    uploadSession.transferLimit()
    os.foreground()
}

/** The app opened, and [photo]'s upload handed to its session. */
suspend fun Given.uploading(photo: String) = step("$photo uploading", act = { os.foreground() }, until = {
    event<WorldEvent.SessionTransferCreated> { it.key == primaryKey(photo) }
    settled { true }
})

/**
 * On a phone whose session lives in the app's process (Android's), photo access revoked in Settings: the process ends,
 * and the upload it carried is cut off — its staged file and digest left for the next attempt to go on from.
 */
suspend fun Given.cutOffByARevoke() = step("access revoked in Settings, the upload cut off with the process", act = {
    library.permission(PhotoGrant.DENIED)
    os.foreground()
}, until = {
    event<WorldEvent.SessionTransferEnded> { it.outcome.how == TransferEnd.How.FAILED }
    settled { true }
})
