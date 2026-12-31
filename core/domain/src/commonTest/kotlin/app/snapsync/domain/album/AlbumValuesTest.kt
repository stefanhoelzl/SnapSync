package app.snapsync.domain.album

import app.snapsync.testids.testAssetId
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the album's stored and platform answers name. */
class AlbumValuesTest {
    @Test
    fun `a flag names the choice and the fill it holds`() {
        assertEquals(listOf(AlbumChoice.SaveToAlbum, AlbumChoice.LibraryOnly), listOf(true, false).map(AlbumChoice::of))
        assertEquals(listOf(AlbumFill.Filled, AlbumFill.NotYetFilled), listOf(true, false).map(AlbumFill::of))
    }

    @Test
    fun `a library that finds no album for the id says it is missing`() {
        assertEquals(AlbumPresence.Missing, AlbumPresence.of(found = 0))
        assertEquals(AlbumPresence.Resolves, AlbumPresence.of(found = 1))
    }

    @Test
    fun `photos are placed in changes of at most the measured size, in their order`() {
        val photos = List(AlbumBatches.SIZE + 1) { testAssetId("A$it") }
        assertEquals(listOf(AlbumBatches.SIZE, 1), AlbumBatches.of(photos).batches.map { it.size })
        assertEquals(photos, AlbumBatches.of(photos).batches.flatten())
        assertEquals(emptyList(), AlbumBatches.of(emptyList()).batches)
    }
}
