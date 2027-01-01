package app.snapsync.mock

import app.snapsync.ports.Gallery
import app.snapsync.ports.GalleryAssetResources
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.PlatformAssetId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// The photo library's factory: the same rule as `Factories.kt` (each returns the PORT type over an `internal` class,
// taking initial state).

/**
 * The gallery over the caller's own cells: [library] (the assets; an import that lands adds its asset here),
 * [access] (the grant), and
 * [userAlbums] (the albums other apps made, title → asset ids). [answer] is what the member will choose if
 * asked while undetermined; [answers] how the library answers each import's change (the default always succeeds).
 */
fun inMemoryGallery(
    library: MutableStateFlow<List<GalleryAssetResources>>,
    access: MutableStateFlow<LibraryGrant> = MutableStateFlow(LibraryGrant.GRANTED),
    userAlbums: StateFlow<Map<String, Set<PlatformAssetId>>> = MutableStateFlow(emptyMap()),
    answer: LibraryGrant = LibraryGrant.GRANTED,
    answers: LibraryChangeAnswers = LibraryChangeAnswers.Ordinary,
): Gallery = InMemoryGallery(LibraryState(library, access, userAlbums, answer, answers))
