package app.snapsync.composition.process

import app.snapsync.application.album.PlaceOwnPhotos
import app.snapsync.application.sharing.CheckSettleNeed
import app.snapsync.application.sharing.PublishManifest
import app.snapsync.application.upload.DeriveContribution
import app.snapsync.application.upload.LocateUpload
import app.snapsync.application.upload.PlanTopUp
import app.snapsync.application.upload.RecordWalk
import app.snapsync.application.upload.WalkOwnPhotos
import app.snapsync.data.backend.BackendExchange
import app.snapsync.data.backend.BackendGateway
import app.snapsync.data.backend.Credential
import app.snapsync.data.crypto.UploadSealing
import app.snapsync.data.identity.DeviceIdentity
import app.snapsync.data.receiving.ReceivedPhotosRead
import app.snapsync.data.sharing.AdmittedPhotos
import app.snapsync.data.sharing.ManifestPublication
import app.snapsync.data.sharing.OwnPhotos
import app.snapsync.data.upload.JobRecord
import app.snapsync.data.upload.OwnPhotoResources
import app.snapsync.data.upload.OwnUploadRows
import app.snapsync.data.upload.PassEntryRead
import app.snapsync.data.upload.RecentWalk
import app.snapsync.data.upload.RowTransitions
import app.snapsync.data.upload.UploadGateRead
import app.snapsync.data.upload.UploadRequests
import app.snapsync.data.upload.UploaderAdmission
import app.snapsync.data.upload.WalkRecord
import app.snapsync.domain.upload.UploadHost
import app.snapsync.entrypoints.AlbumPlacement
import app.snapsync.entrypoints.WalkAndRecord

/**
 * **The upload's layers over one process** — the app's and the upload extension's alike: its rows, the request
 * builder, the sealing, the gate, the use cases and the steps the sequences share. Wiring only.
 *
 * [SharedStores] is what both build alike. What each process builds differently arrives as a parameter typed by the
 * general interface — the identity, the credential, the received photos it reads, its admission, its own photos, the
 * album placement — so the restriction is the caller's graph's: the extension's declares the restricted types it
 * passes. The transfer tier is the process's own too: each graph builds its `JobCreation` over its tier from the pieces
 * here.
 *
 * Nothing here opens a store or reads a port when built: every store opens on first use (`OwnedDatabase`), which a
 * background relaunch depends on (`BackgroundCompositionIntegrationTest`).
 */
class UploadGraph(
    stores: SharedStores,
    identity: DeviceIdentity,
    host: UploadHost,
    photos: OwnPhotos,
    admission: UploaderAdmission,
    /** What this process reads of the photos it received — echo suppression and recognition. */
    received: ReceivedPhotosRead,
    placeOwn: PlaceOwnPhotos,
    /** This process's credential — the app's attests a missing token, the extension's cannot. */
    credential: Credential,
    exchange: BackendExchange,
    gateway: BackendGateway,
) {
    val rows: OwnUploadRows = OwnUploadRows(stores.records)
    val walkRecord: WalkRecord = WalkRecord(stores.records, stores.clock)
    val transitions: RowTransitions = RowTransitions(stores.records)
    val record: JobRecord = JobRecord(transitions)
    val recent: RecentWalk = RecentWalk()

    /** The member's admitted photos as this process last counted or walked them — the joined screen's total `N`. */
    val admitted: AdmittedPhotos = AdmittedPhotos()
    val resources: OwnPhotoResources = OwnPhotoResources(photos)
    val requests: UploadRequests =
        UploadRequests(exchange, stores.credentials, credential, stores.fileNameCipher, stores.clock)
    val sealing: UploadSealing = UploadSealing(stores.membership, stores.eventKeyStore, stores.fileCipher)
    val gate: UploadGateRead = UploadGateRead(
        stores.records,
        PassEntryRead(rows, stores.membership, identity, stores.eventKeyStore),
        host,
        admission,
        received,
    )
    val contribute: DeriveContribution = DeriveContribution(photos)
    val album: AlbumPlacement = AlbumPlacement(placeOwn)
    val walk: WalkAndRecord =
        WalkAndRecord(WalkOwnPhotos(photos, rows, resources), album, RecordWalk(walkRecord, recent, admitted))
    val plan: PlanTopUp = PlanTopUp(rows, recent)
    val locate: LocateUpload = LocateUpload(rows, resources, walkRecord)

    /** The device manifest's publish: the step every look at the member's photos ends with. */
    val publish: PublishManifest = PublishManifest(
        rows,
        stores.manifestRecord,
        ManifestPublication(gateway),
        stores.membership,
        stores.clock,
    )

    /** Whether the end of a wake owes the share a settling look. */
    val settleNeed: CheckSettleNeed = CheckSettleNeed(stores.manifestRecord, stores.clock)
}
