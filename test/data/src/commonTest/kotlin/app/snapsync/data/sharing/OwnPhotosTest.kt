package app.snapsync.data.sharing

import app.snapsync.data.membership.event
import app.snapsync.data.membership.share
import app.snapsync.data.receiving.ReceivedRead
import app.snapsync.data.store.LEDGER_DB_NAME
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.receiving.ReceivedMark
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.sharing.Direction
import app.snapsync.domain.sharing.DiscoverySource
import app.snapsync.domain.sharing.Received
import app.snapsync.domain.sharing.WalkBounds
import app.snapsync.levers.WriteKind
import app.snapsync.mock.LibraryAssets
import app.snapsync.ports.DbResult
import app.snapsync.ports.GalleryRead
import app.snapsync.ports.LibraryGrant
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.time.Instant

/**
 * The member's own photos, the one place their contribution is decided: the grant picks the read before anything is
 * read — a full grant walks the library, a partial one reads the selection in hand and never walks, and anything else
 * reads nothing — the album denylist is read only for a walk of a membership that shares, and the policy admits what
 * the read returned. Observed at the gallery port, because what must NOT be asked is as much the point as the answer.
 */
class OwnPhotosTest {

    private val photo = LibraryAssets.photo("A", DURING)
    private val other = LibraryAssets.photo("B", DURING)
    private val screenshot = LibraryAssets.screenshot("S", DURING)
    private val received = LibraryAssets.lowResPhoto("L", DURING)
    private val messaged = LibraryAssets.photo("W", DURING)

    private fun library(grant: LibraryGrant = LibraryGrant.GRANTED) =
        Library(photo, other, screenshot, received, messaged, grant = grant, albums = mapOf("WhatsApp" to setOf("W")))

    @Test
    fun `a full grant walks the library and judges every photo, its denied albums among the rules`() = runTest {
        val library = library()
        val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))

        assertEquals(
            ids("A", "B"),
            read.admittedIds(),
            "the screenshot, the low-res copy and the WhatsApp photo are not",
        )
        assertEquals(DiscoverySource.LIBRARY, read.discovery.source)
        assertEquals(5, read.discovery.considered)
        assertEquals(at(NOW), read.discovery.takenAt)
        assertEquals(1, library.walks)
        assertEquals(listOf("albums", "albumMembers(WhatsApp from 2026-07-14T18:00:00Z)"), library.albumReads())
    }

    @Test
    fun `a walk's admitted resources are one request for those alone`() = runTest {
        val library = library()
        val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))

        assertEquals(listOf("A", "B"), read.resourcesOf(read.discovery.admitted).resolvedIds())
        assertEquals("resources([A, B])", library.calls.last())
    }

    @Test
    fun `a partial grant's read selection is the gallery - never walked, no album read, its screenshot admitted`() =
        runTest {
            val library = library(LibraryGrant.LIMITED)
            library.select(photo, screenshot)
            library.clock.now = Instant.parse("2026-07-16T08:00:00Z")
            val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))

            assertEquals(ids("A", "S"), read.admittedIds(), "the member chose each one")
            assertEquals(DiscoverySource.SELECTION, read.discovery.source)
            assertEquals(at("2026-07-16T08:00:00Z"), read.discovery.takenAt, "the selection in hand, as of now")
            assertEquals(listOf("A", "S"), read.resourcesOf(read.discovery.admitted).resolvedIds())
            assertEquals(0, library.walks)
            assertEquals(emptyList(), library.calls, "the selection carries its resources: the gallery is never asked")
        }

    @Test
    fun `no readable selection and no usable grant read nothing and state no admitted set`() = runTest {
        val unread = library(LibraryGrant.LIMITED)
        assertSame(
            DiscoveryRead.NotReadable,
            unread.own.discover(unread.contribution()),
            "an unread selection is not empty",
        )
        for (grant in listOf(LibraryGrant.DENIED, LibraryGrant.NOT_DETERMINED)) {
            val library = library(grant)
            library.select(photo)
            assertSame(DiscoveryRead.NotReadable, library.own.discover(library.contribution()), "$grant")
            assertEquals(0, library.walks, "$grant")
            assertEquals(emptyList(), library.calls, "$grant: not even the albums, whose fetch would raise the dialog")
        }
        assertEquals(0, unread.walks)
        assertEquals(emptyList(), unread.calls)
    }

    @Test
    fun `a membership that shares nothing reads nothing and admits a counted empty set, whatever the grant`() = runTest {
        for (grant in LibraryGrant.entries) {
            val library = library(grant)
            val read = assertIs<DiscoveryRead.Discovered>(
                library.own.discover(library.contribution(Direction.DownloadOnly)),
                "$grant",
            )

            assertEquals(emptyList(), read.admittedIds(), "$grant")
            assertEquals(DiscoverySource.NOTHING_SHARED, read.discovery.source, "$grant")
            assertEquals(0, library.walks, "$grant")
            assertEquals(emptyList(), library.calls, "$grant: neither the library nor an album is read")
        }
    }

    @Test
    fun `a membership that shares nothing needs no record of what was received`() = runTest {
        val library = library()
        library.received.read = ReceivedRead.Unavailable("locked")

        val read = library.own.discover(library.contribution(Direction.Neither))
        assertEquals(emptyList(), assertIs<DiscoveryRead.Discovered>(read).admittedIds())
    }

    @Test
    fun `a photo received after the policy was derived is judged by what was received by then`() = runTest {
        val library = library()
        val contribution = library.contribution()

        library.received.read = ReceivedRead.Ok(Received(ids("B").toSet(), emptySet()))

        val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(contribution))
        assertEquals(ids("A"), read.admittedIds(), "B landed as an import since the policy was derived")
    }

    @Test
    fun `a record of what was received that cannot be read after the read admits nothing`() = runTest {
        val library = library()
        val contribution = library.contribution()

        library.received.read = ReceivedRead.Unavailable("locked")

        assertSame(DiscoveryRead.NotReadable, library.own.discover(contribution))
    }

    @Test
    fun `an unreadable walk is no discovery`() = runTest {
        val library = library()
        library.assetsReadable = false
        assertSame(DiscoveryRead.NotReadable, library.own.discover(library.contribution()))
    }

    @Test
    fun `a membership shares from its event's start while that lies ahead, and its whole range once it passed`() = runTest {
        val library = Library(LibraryAssets.photo("EARLY", BEFORE))
        val membership = event().let { Membership.Active(it, share(it, from = "2026-07-10T00:00:00Z")) }

        library.clock.now = Instant.parse("2026-07-12T12:00:00Z")
        val waiting = library.own.contribution(membership)
        val waitingFrom = assertIs<WalkBounds.Within>(waiting.policy.walkBounds).range.from
        assertEquals(CaptureCutoff(at("2026-07-14T18:00:00Z")), waitingFrom)
        assertEquals(emptyList(), assertIs<DiscoveryRead.Discovered>(library.own.discover(waiting)).admittedIds())

        library.clock.now = Instant.parse(NOW)
        val started = library.own.contribution(membership)
        val startedFrom = assertIs<WalkBounds.Within>(started.policy.walkBounds).range.from
        assertEquals(CaptureCutoff(at("2026-07-10T00:00:00Z")), startedFrom)
        assertEquals(ids("EARLY"), assertIs<DiscoveryRead.Discovered>(library.own.discover(started)).admittedIds())
    }

    @Test
    fun `the preview counts what the range will share, photos waiting for the start among them`() = runTest {
        val library = library()
        library.photos.value += LibraryAssets.photo("EARLY", BEFORE)
        library.clock.now = Instant.parse("2026-07-12T12:00:00Z")

        val counted = library.own.preview(range(from = "2026-07-10T00:00:00Z"))
        assertEquals(3, assertIs<PreviewRead.Counted>(counted).photos, "A, B and EARLY, though the event lies ahead")

        library.received.read = ReceivedRead.Ok(Received(ids("B").toSet(), emptySet()))
        val echoed = library.own.preview(range(from = "2026-07-10T00:00:00Z"))
        assertEquals(2, assertIs<PreviewRead.Counted>(echoed).photos, "a photo this device received is not its own")

        val denied = library(LibraryGrant.DENIED)
        assertSame(PreviewRead.NotReadable, denied.own.preview(range()))
    }

    @Test
    fun `a record of what was received that cannot be read lets nothing be read`() = runTest {
        val library = library()
        library.received.read = ReceivedRead.Unavailable("locked")
        assertSame(DiscoveryRead.NotReadable, library.own.discover(library.contribution()))
        assertEquals(emptyList(), library.calls, "nothing of the library is read")
    }

    @Test
    fun `a full grant resolves from the gallery, by id`() = runTest {
        val library = library()
        assertEquals(listOf("A"), library.own.resolve(ids("A", "GONE").toSet()).resolvedIds())
        assertEquals(listOf("resources([A, GONE])"), library.calls)
    }

    @Test
    fun `a partial grant resolves from the selection alone, and without one nothing resolves`() = runTest {
        val library = library(LibraryGrant.LIMITED)
        assertSame(
            GalleryRead.NotReadable,
            library.own.resolve(ids("A").toSet()),
            "an unread selection resolves nothing",
        )

        library.select(photo)
        assertEquals(
            listOf("A"),
            library.own.resolve(ids("A", "B").toSet()).resolvedIds(),
            "B is not this app's to upload",
        )
        assertEquals(emptyList(), library.calls)

        library.grant.value = LibraryGrant.DENIED
        assertSame(GalleryRead.NotReadable, library.own.resolve(ids("A").toSet()))
    }

    @Test
    fun `a copy of a received photo under a new identity is no own photo, its name read once`() = runTest {
        val copy = LibraryAssets.photo("C", DURING, listOf(LibraryAssets.primaryResource("IMG_1.$MARK.HEIC")))
        val library = Library(photo, copy)
        library.received.read = ReceivedRead.Ok(Received(ids("ORIGINAL").toSet(), setOf(TOKEN)))

        val first = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))
        assertEquals(ids("A"), first.admittedIds(), "the copy carries a received photo's mark")
        assertEquals(listOf("resources([A, C])"), library.calls.filter { it.startsWith("resources") })

        library.calls.clear()
        val second = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))
        assertEquals(ids("A"), second.admittedIds())
        assertEquals(emptyList(), library.calls.filter { it.startsWith("resources") }, "the record answers")
    }

    @Test
    fun `the preview and every other consumer of the read count the copy out too`() = runTest {
        val copy = LibraryAssets.photo("C", DURING, listOf(LibraryAssets.primaryResource("IMG_1.$MARK.HEIC")))
        val library = Library(photo, copy)
        library.received.read = ReceivedRead.Ok(Received(emptySet(), setOf(TOKEN)))

        assertEquals(1, assertIs<PreviewRead.Counted>(library.own.preview(range())).photos)
    }

    @Test
    fun `a selection carries its names, so no name is read`() = runTest {
        val copy = LibraryAssets.photo("C", DURING, listOf(LibraryAssets.primaryResource("IMG_1.$MARK.HEIC")))
        val library = Library(photo, copy, grant = LibraryGrant.LIMITED)
        library.select(photo, copy)
        library.received.read = ReceivedRead.Ok(Received(emptySet(), setOf(TOKEN)))

        val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))
        assertEquals(ids("A"), read.admittedIds())
        assertEquals(emptyList(), library.calls)
    }

    @Test
    fun `nothing received reads no name at all`() = runTest {
        val library = Library(photo, other)

        val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))
        assertEquals(ids("A", "B"), read.admittedIds())
        assertEquals(emptyList(), library.calls.filter { it.startsWith("resources") })
    }

    @Test
    fun `names that cannot be read admit nothing`() = runTest {
        val library = Library(photo)
        library.received.read = ReceivedRead.Ok(Received(emptySet(), setOf(TOKEN)))
        library.resourcesReadable = false

        assertSame(DiscoveryRead.NotReadable, library.own.discover(library.contribution()))
    }

    @Test
    fun `once a batch of names cannot be read, no further batch is asked for`() = runTest {
        val library = Library(*Array(201) { LibraryAssets.photo("P$it", DURING) })
        library.received.read = ReceivedRead.Ok(Received(emptySet(), setOf(TOKEN)))
        library.resourcesReadable = false

        assertSame(DiscoveryRead.NotReadable, library.own.discover(library.contribution()))
        assertEquals(1, library.calls.count { it.startsWith("resources") })
    }

    @Test
    fun `a mark record that cannot be read has the names read instead`() = runTest {
        val copy = LibraryAssets.photo("C", DURING, listOf(LibraryAssets.primaryResource("IMG_1.$MARK.HEIC")))
        val library = Library(photo, copy)
        library.received.read = ReceivedRead.Ok(Received(emptySet(), setOf(TOKEN)))
        library.markDatabases.unreadable(LEDGER_DB_NAME)

        val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))
        assertEquals(ids("A"), read.admittedIds())
        assertEquals(listOf("resources([A, C])"), library.calls.filter { it.startsWith("resources") })
    }

    @Test
    fun `names that could not be recorded are read again, at a resource read's cost only`() = runTest {
        val library = Library(photo)
        library.received.read = ReceivedRead.Ok(Received(emptySet(), setOf(TOKEN)))
        library.marks.of(emptySet()) // the record's first use creates it
        library.markDatabases.fail(LEDGER_DB_NAME, "assetMark", WriteKind.INSERT, times = 1)

        repeat(2) {
            val read = assertIs<DiscoveryRead.Discovered>(library.own.discover(library.contribution()))
            assertEquals(ids("A"), read.admittedIds())
        }
        assertEquals(listOf("resources([A])", "resources([A])"), library.calls.filter { it.startsWith("resources") })
    }

    @Test
    fun `an unread name is no answer, and is not recorded`() {
        val marks = Library().marks
        val unread = mapOf(ids("A").single() to ReceivedMark.Unread)
        assertIs<DbResult.Ok<Unit>>(marks.record(unread))
        assertEquals(emptyMap(), assertIs<DbResult.Ok<Map<AssetId, ReceivedMark>>>(marks.of(unread.keys)).value)
    }

    private companion object {
        const val TOKEN = "q7eqrqa2qe"
        const val MARK = "snapsync-$TOKEN"
    }
}
