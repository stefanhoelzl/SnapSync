package app.snapsync.data.gallery

import app.snapsync.domain.sharing.PhotoAccess
import app.snapsync.mock.PhotoLibraryMock
import app.snapsync.ports.LibraryGrant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The library's selection and grant as the starts read them: the observer opened, its snapshots handed on, the grant read. */
class LibrarySelectionTest {

    @Test
    fun `opening the observer hands on its snapshot, and the grant reads as the platform's`() = runTest {
        val library = PhotoLibraryMock(access = LibraryGrant.LIMITED)
        val read = LibrarySelection(library.port())
        read.open()
        library.operator.changeSelection(emptyList())

        assertEquals(emptyList(), read.changes.first().facts())
        assertTrue(library.operator.library().observing, "the observer is open")
        assertEquals(PhotoAccess.LIMITED, read.access())
    }
}
