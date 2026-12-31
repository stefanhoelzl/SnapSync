package app.snapsync.data.gallery

import app.snapsync.data.sharing.SelectionState
import app.snapsync.domain.sharing.PhotoAccess
import app.snapsync.ports.Gallery
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map

/**
 * **The photo library's selection and grant, as the starts read them**: the selection observer the composition opens on
 * every start, each snapshot it delivers, and the grant read afresh from the platform.
 */
class LibrarySelection(private val gallery: Gallery) {
    /**
     * Each snapshot the observer delivers, UNPUBLISHED: no reader sees it before
     * [SelectionSnapshots.publish][app.snapsync.data.sharing.SelectionSnapshots.publish].
     */
    val changes: Flow<SelectionState.Read>
        get() = gallery.selection.filterNotNull().map { SelectionState.Read(it.assets) }

    /** Opens the selection observer: under a partial grant, its first snapshot is the start's baseline read. */
    fun open() = gallery.observeChanges(true)

    /** The grant now, read from the platform, as a read of the member's photos takes it. */
    fun access(): PhotoAccess = PhotoGrants.of(gallery.access()).access
}
