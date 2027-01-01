package app.snapsync.query.sharing

import app.snapsync.data.gallery.PhotoGrants
import app.snapsync.domain.sharing.PhotoGrant
import app.snapsync.domain.upload.UploaderChange
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * The photo-library grant, as the core follows it. The grant is the platform's and arrives through the gallery port,
 * which re-reads it at every return to the foreground, since a change made in Settings reaches the app no other way.
 */
class PhotoGrantQuery(grants: PhotoGrants) {
    /** The grant, level-triggered: its current value is always available synchronously. */
    val state: StateFlow<PhotoGrant> = grants.state

    /**
     * What the grant does after the launch, as real changes only: the value it holds now — what the launch reconciles
     * against — is captured here, at the call, and dropped, so a change that lands while the launch reconciles is still
     * delivered, after it.
     */
    fun changesSinceLaunch(): Flow<PhotoGrant> {
        val atLaunch = state.value
        return state.dropWhile { it == atLaunch }
    }

    /**
     * What the uploaders follow: the launch, once, and then every real change of the grant since ([changesSinceLaunch])
     * — never the grant's replayed value. The value the launch reconciles against is not a change, and taking it for
     * one would force the extension's re-registration — wiping its in-flight jobs — on every launch.
     */
    fun uploaderChanges(): Flow<UploaderChange> =
        changesSinceLaunch().map { UploaderChange.GRANT_CHANGED }.onStart { emit(UploaderChange.LAUNCH) }
}
