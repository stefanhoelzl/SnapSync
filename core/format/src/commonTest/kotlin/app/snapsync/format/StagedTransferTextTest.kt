package app.snapsync.format

import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.event.EventId
import app.snapsync.domain.receiving.AssetRef
import app.snapsync.domain.receiving.StagingFolder
import app.snapsync.domain.receiving.TransferTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * Where a received photo's bytes stage, and the tag the platform keeps with its download — the one thing that names
 * them after a relaunch (capability `receiving-photos`). Both are runtime identity: phones hold them, byte for byte. A
 * tag a ≤0.4 build started has three fields and names no event (`PENDING_CLEANUPS.md`, "3-field download task tags").
 */
class StagedTransferTextTest {
    private val event = EventId.parse("8d4f0b6e-1a2b-4c3d-9e8f-0a1b2c3d4e5f")!!
    private val sender = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
    private val a = AssetRef(DeviceId.parse(sender)!!, AssetId.parse("A")!!)

    @Test
    fun `a resource stages under its event's folder, or where an eventless transfer always did`() {
        assertEquals(
            "download-staging/${event.value}/$sender/A-primary_x.heic",
            StagedPathText.of(StagingFolder.Event(event), a, "A-primary/x.heic").value,
            "a `/` in a key is no segment",
        )
        assertEquals(
            "download-staging/E_1/$sender/A-primary.heic",
            StagedPathText.of(StagingFolder.Unrecognised("E/1"), a, "A-primary.heic").value,
            "a text that is no event id keeps the folder it always named",
        )
        assertEquals(
            "download-staging/$sender/A-primary.heic",
            StagedPathText.of(StagingFolder.Legacy, a, "A-primary.heic").value,
        )
    }

    @Test
    fun `a folder reads back from the text it is stored as`() {
        assertEquals(event, assertIs<StagingFolder.Event>(StagedPathText.folderOf(event.value)).id)
        assertEquals("E/1", assertIs<StagingFolder.Unrecognised>(StagedPathText.folderOf("E/1")).text)
        assertSame(StagingFolder.Legacy, StagedPathText.folderOf(""))
        for (text in listOf(event.value, "E/1", "")) {
            assertEquals(text, StagedPathText.textOf(StagedPathText.folderOf(text)))
        }
    }

    @Test
    fun `a tag names the photo, its resource and its event, and reads back as written`() {
        val text = TransferTagText.of(TransferTag(a, "a-live.mov", StagingFolder.Event(event)))
        assertEquals("$sender\nA\na-live.mov\n${event.value}", text)

        val read = TransferTagText.parse(text)!!
        assertEquals(a, read.ref)
        assertEquals("a-live.mov", read.resourceKey)
        assertEquals(event, assertIs<StagingFolder.Event>(read.folder).id)
        assertSame(ResourceRole.LIVE, ResourceRoleText.ofKey(read.resourceKey))
        assertEquals("download-staging/${event.value}/$sender/a-live.mov", StagedPathText.of(read).value)
    }

    @Test
    fun `a tag a 0_4 build started names no event and stages in the root`() {
        val legacy = TransferTagText.parse("$sender\nA\na-primary.heic")!!

        assertSame(StagingFolder.Legacy, legacy.folder)
        assertEquals("download-staging/$sender/a-primary.heic", StagedPathText.of(legacy).value)
        assertEquals("$sender\nA\na-primary.heic\n", TransferTagText.of(legacy), "written back with an empty event")
        assertSame(StagingFolder.Legacy, TransferTagText.parse(TransferTagText.of(legacy))!!.folder)
    }

    @Test
    fun `a text no build wrote is no tag`() {
        assertNull(TransferTagText.parse("just one field"))
        assertNull(TransferTagText.parse("a\nb\nc\nd\ne"))
        assertNull(TransferTagText.parse("not-a-device\nA\nk\n${event.value}"))
        assertNull(TransferTagText.parse("$sender\nno..id\nk\n${event.value}"))
    }
}
