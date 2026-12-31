package app.snapsync.data.upload

import app.snapsync.data.gallery.GalleryGrantRead
import app.snapsync.data.sharing.OwnPhotos
import app.snapsync.domain.upload.UploadAdmission
import app.snapsync.ports.GalleryReader

/** Whether THIS process may create upload jobs now — each uploader states its own, read once per pass. */
interface UploaderAdmission {
    fun admission(): UploadAdmission
}

/** The app's: once the grant's read plan can read. */
class AppUploaderAdmission(private val photos: OwnPhotos) : UploaderAdmission {
    override fun admission(): UploadAdmission = UploadAdmission.forApp(photos.plan())
}

/** The upload extension's: only under a full grant, read from its own gallery at the pass. */
class ExtensionUploaderAdmission(gallery: GalleryReader) : UploaderAdmission {
    private val grant = GalleryGrantRead(gallery)

    override fun admission(): UploadAdmission = UploadAdmission.forExtension(grant.access())
}
