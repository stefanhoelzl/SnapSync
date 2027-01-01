package app.snapsync.mock

import app.snapsync.levers.FileOp
import app.snapsync.ports.AssetFilter
import app.snapsync.ports.FileArea
import app.snapsync.ports.FileFailure
import app.snapsync.ports.FileResult
import app.snapsync.ports.GalleryRead
import app.snapsync.ports.PlatformAssetId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertIs

/** The faults an operator arms refuse what they name, when they say, and nothing else. */
class FaultLeversTest {

    @Test
    fun a_file_fault_armed_for_later_lets_the_calls_before_it_pass() {
        val files = FileSystemMock()
        val port = files.port()
        port.write(FileArea.SHARED, "staging/a", byteArrayOf(1))
        files.fail(FileArea.SHARED, "staging", FileOp.READ, after = 1)

        assertIs<FileResult.Ok<*>>(port.read(FileArea.SHARED, "staging/a"))
        assertIs<FileFailure>(port.read(FileArea.SHARED, "staging/a"))
        assertIs<FileResult.Ok<*>>(port.read(FileArea.SHARED, "staging/a"))
    }

    @Test
    fun a_library_that_answers_no_look_up_still_answers_a_walk() = runTest {
        val library = PhotoLibraryMock()
        val gallery = library.port()
        library.operator.byIdReadable(false)

        assertIs<GalleryRead.Read<*>>(gallery.assets(AssetFilter(createdFrom = null, createdUntil = null)))
        assertIs<GalleryRead.NotReadable>(gallery.assetsById(setOf(PlatformAssetId("A"))))
        assertIs<GalleryRead.NotReadable>(gallery.resources(setOf(PlatformAssetId("A"))))
        assertIs<GalleryRead.NotReadable>(gallery.albumsById(emptySet()))
    }
}
