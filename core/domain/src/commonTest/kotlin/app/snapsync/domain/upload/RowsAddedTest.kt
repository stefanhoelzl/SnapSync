package app.snapsync.domain.upload

import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.CaptureDate
import app.snapsync.domain.asset.ResourceRole
import kotlin.test.Test
import kotlin.test.assertEquals

class RowsAddedTest {

    private val found = FoundResource(
        UploadKey.of(AssetId.parse("A")!!, ResourceRole.PRIMARY, "a.jpg"),
        RowDetail(CaptureDate.Undated, "image/jpeg", "a.jpg"),
    )

    @Test
    fun `a walk added rows when it found a resource no row knew`() {
        assertEquals(RowsAdded.SOME, RowsAdded.of(listOf(found)))
        assertEquals(RowsAdded.NONE, RowsAdded.of(emptyList()))
    }

    @Test
    fun `a second top-up is due only for rows this wake's own walk added`() {
        assertEquals(SecondTopUp.DUE, SecondTopUp.of(RowsAdded.SOME))
        assertEquals(SecondTopUp.NOT_DUE, SecondTopUp.of(RowsAdded.NONE))
        assertEquals(SecondTopUp.NOT_DUE, SecondTopUp.of(null), "the wake walked nothing")
    }
}
