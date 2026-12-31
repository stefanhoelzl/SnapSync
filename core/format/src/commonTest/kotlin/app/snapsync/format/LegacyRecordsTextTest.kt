package app.snapsync.format

import app.snapsync.domain.album.AlbumFill
import app.snapsync.domain.album.EventAlbumId
import app.snapsync.domain.event.EventId
import kotlin.test.Test
import kotlin.test.assertEquals

/** The files 0.4 kept, read as it wrote them — and any other text read as nothing, never thrown. */
class LegacyRecordsTextTest {
    private val first = EventId.parse("8d4f0b6e-1a2b-4c3d-9e8f-0a1b2c3d4e5f")!!
    private val second = EventId.parse("11111111-2222-4333-8444-555555555555")!!

    @Test
    fun `a manifest record names its event, its version and how many photos it declares`() {
        val manifest = """{"version":7,"assets":[{"id":"A"},{"id":"B"}]}"""
        assertEquals(
            LegacyManifestDecode.Valid(first, version = 7, manifest, assets = 2),
            LegacyManifestText.decode("${first.value} $manifest"),
        )
    }

    @Test
    fun `a manifest record that is no manifest does not parse, and one naming no event has none`() {
        for (other in listOf(
            "",
            first.value,
            "${first.value} {",
            "${first.value} []",
            """${first.value} {"assets":[]}""",
            """${first.value} {"version":"x","assets":[]}""",
            """${first.value} {"version":7}""",
        )) {
            assertEquals(LegacyManifestDecode.Unparsed, LegacyManifestText.decode(other), "'$other'")
        }
        assertEquals(LegacyManifestDecode.NoEvent, LegacyManifestText.decode("""no/event {"version":7,"assets":[]}"""))
    }

    @Test
    fun `pending leaves are one event a line, whatever they had received`() {
        assertEquals(
            listOf(first, second),
            LegacyLeavesText.decode("${first.value}\n\n ${second.value} received \nno/event\n"),
        )
        assertEquals(emptyList(), LegacyLeavesText.decode(""))
    }

    @Test
    fun `each event keeps its album and whether it was filled`() {
        val map = """{"${first.value}":"ALBUM-1","${second.value}":"ALBUM-2","no/event":"ALBUM-3"}"""
        assertEquals(
            listOf(
                LegacyAlbum(first, EventAlbumId("ALBUM-1"), AlbumFill.NotYetFilled),
                LegacyAlbum(second, EventAlbumId("ALBUM-2"), AlbumFill.Filled),
            ),
            LegacyAlbumText.decode(map, filled = """["${second.value}"]"""),
        )
    }

    @Test
    fun `an album text that does not read holds nothing, and a filled one that does not marks none`() {
        for (other in listOf(null, "", "{", "[]", """{"${first.value}":1}""", """{"${first.value}":{}}""")) {
            assertEquals(emptyList(), LegacyAlbumText.decode(other, filled = null), "'$other'")
        }
        val map = """{"${first.value}":"ALBUM-1"}"""
        for (other in listOf(null, "", "{}", "[1]", "[{}]")) {
            assertEquals(
                listOf(LegacyAlbum(first, EventAlbumId("ALBUM-1"), AlbumFill.NotYetFilled)),
                LegacyAlbumText.decode(map, other),
                "'$other'",
            )
        }
    }
}
