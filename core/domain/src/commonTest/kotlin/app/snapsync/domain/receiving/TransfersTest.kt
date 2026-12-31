package app.snapsync.domain.receiving

import app.snapsync.domain.event.anEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class TransfersTest {

    @Test
    fun a_body_is_rejected_only_on_positive_evidence() {
        assertEquals(TransferVerdict.Stage, TransferVerdict.of(TransferFacts(200, 10, 10)))
        assertEquals(TransferVerdict.Stage, TransferVerdict.of(TransferFacts(null, -1, 3)), "unknown status and length")
        assertEquals(TransferVerdict.Stage, TransferVerdict.of(TransferFacts(299, 10, 12)), "an over-length body")
        assertEquals(TransferVerdict.Reject, TransferVerdict.of(TransferFacts(502, -1, 3)), "an error body")
        assertEquals(TransferVerdict.Reject, TransferVerdict.of(TransferFacts(199, -1, 3)))
        assertEquals(TransferVerdict.Reject, TransferVerdict.of(TransferFacts(200, 10, 9)), "short of what it promised")
    }

    @Test
    fun only_an_http_address_with_a_host_is_fetchable() {
        assertEquals(FetchVerdict.Fetchable, FetchVerdict.of("https://edge.example/x?y#z"))
        assertEquals(FetchVerdict.Fetchable, FetchVerdict.of("HTTP://user@edge.example:8080/x"))
        assertEquals(FetchVerdict.Unfetchable, FetchVerdict.of("ftp://edge.example/x"))
        assertEquals(FetchVerdict.Unfetchable, FetchVerdict.of("edge.example/x"))
        assertEquals(FetchVerdict.Unfetchable, FetchVerdict.of("https:///x"))
        assertEquals(FetchVerdict.Unfetchable, FetchVerdict.of("https://user@:8080/x"))
    }

    @Test
    fun the_window_stays_well_under_the_platforms_limit() {
        assertEquals(24, TransferSlots.MAX)
    }

    @Test
    fun a_transfers_tag_names_its_photo_its_resource_and_the_folder_its_bytes_stage_under() {
        val folders = listOf(StagingFolder.Event(anEvent().id), StagingFolder.Unrecognised("odd"), StagingFolder.Legacy)
        val tags = folders.map { TransferTag(ref("A"), "A-primary.heic", it) }
        assertEquals(folders, tags.map { it.folder })
        assertEquals(listOf(ref("A") to "A-primary.heic"), tags.map { it.ref to it.resourceKey }.distinct())
        assertEquals(anEvent().id, assertIs<StagingFolder.Event>(tags[0].folder).id)
        assertEquals("odd", assertIs<StagingFolder.Unrecognised>(tags[1].folder).text)
    }
}
