package app.snapsync.architecture

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * **A shipped migration is never edited** (capability `photo-sharing`; `core/data/build.gradle.kts`).
 *
 * Each database's schema is its migration chain and nothing else (`deriveSchemaFromMigrations`). A phone that already
 * ran a migration keeps what that migration did; a fresh install runs whatever the file says now. Editing a migration
 * after it shipped therefore splits the two silently — no compile, no SQLDelight task and no test of the current
 * schema can see it, because each of them reads only the current files. This pins every `.sqm` by its digest, so an
 * edit fails here and shows in the PR as a changed pin.
 *
 * - A NEW migration adds its line below, in the same PR. Until it merges it may still change; update its pin with it.
 * - A CHANGED digest of a merged migration means a shipped migration was edited: revert it and write the change as a
 *   new migration instead.
 */
class MigrationPinTest {

    /**
     * The migration chains' root: `ledger.db`'s and `downloads.db`'s, both in the data layer (receiving moved the
     * downloads chain there in phase 4.5, its files' bytes unchanged). A file's pin is keyed by its path under the root.
     */
    private val chains = listOf(
        File(SourceScan.repoRoot, "core/data/src/commonMain/sqldelight"),
    )

    /** Every migration, by its path under its root in [chains], and the SHA-256 of its bytes. */
    private val pins = mapOf(
        // The v3 baseline and 0.4's own two migrations, back after the chain had been squashed past phones still older
        // than v5, which could then not update (SNAPSYNC-83; 2.sqm and 4.sqm say why). 4.sqm is re-pinned: it was that
        // squashed baseline.
        "download/app/snapsync/data/receiving/db/2.sqm" to
            "145e54506ecb5a1cf1e21c4816728754ba5189b74b6b284355355eca718700c5",
        "download/app/snapsync/data/receiving/db/3.sqm" to
            "50f8bae2ea31ebca93cb454848cada0f6dfb579a19588d556def9f1434d23b3e",
        "download/app/snapsync/data/receiving/db/4.sqm" to
            "cd7b26e4d9f639ec9eb0b80a128962a892d65d627ae956a601e750cbbc0bac92",
        "download/app/snapsync/data/receiving/db/5.sqm" to
            "c11a859ee1880006b5dd325b5c76c535df9cbc5535d2dd3d9d652dfc2c060bfa",
        // Re-pinned after it shipped: its `DROP COLUMN` failed on Android 11–13's SQLite, which no later migration can
        // fix since a fresh install runs this one; rebuilt to leave the same table (the file says why).
        "download/app/snapsync/data/receiving/db/6.sqm" to
            "68c3a7343a7507addda643b84857a0bc44d0b285f649b5d503438bd7b7116349",
        "download/app/snapsync/data/receiving/db/7.sqm" to
            "c5f9d683f65552aa5fa5144ed7c1c7e35d1ea9d8818d2817aee1d609b1552b7e",
        "download/app/snapsync/data/receiving/db/8.sqm" to
            "e25008999997ccaeaa0492557716948217f15127c85b7d7ffb4abb8097658237",
        "download/app/snapsync/data/receiving/db/9.sqm" to
            "acb19f0657a61342cd3c48e4f10cf4c2f9662270705ac4cfdb487cd4286f1791",
        // Not merged yet: the id columns read as a `Stored` (the `InvalidProgramState` change).
        "download/app/snapsync/data/receiving/db/10.sqm" to
            "c6b3f36f768099f74083ea66155ad3c3273d641cb4ca9a7bb21c46265bec45b7",
        // Not merged yet: a union read stores what the others declared (change `count-declared-photos`).
        "download/app/snapsync/data/receiving/db/11.sqm" to
            "8dbc12d5f9b9579d59f9d2b1d391aa5e144cafe8705f7e6c16b8234a07e9d6cf",
        // Not merged yet: `downloadAsset.state` re-typed as the domain's `DownloadState` (phase 4.5, receiving).
        "download/app/snapsync/data/receiving/db/12.sqm" to
            "47e8499f844dd16ff921abba6c1e5c4d8d80aaa6eab75b82ee208367960ff96f",
        // Not merged yet: a received photo keeps its delivery facts until reported (change `delivery-record`).
        "download/app/snapsync/data/receiving/db/13.sqm" to
            "5a53cdea66de2fa74a907584bb9264a54caf177fe804416a78308272cd001df0",
        // Not merged yet: a planned resource's role is the domain's, and a row whose role no build names is dropped.
        "download/app/snapsync/data/receiving/db/14.sqm" to
            "7cba56d336a822e4f522d9b76b62dfff84f2e27d502ac7e00565c81cecb13c50",
        // Re-pinned after it shipped: it failed over the table a phone older than v12 still holds; it now drops it first
        // and leaves the same schema (the file says why).
        "ledger/app/snapsync/data/store/db/11.sqm" to
            "d5088b991219f6c22bcc1596f825d441a33094d607972e2e7de6e56b50ab048c",
        "ledger/app/snapsync/data/store/db/12.sqm" to
            "124dfb8345efa5745dff8df5a584933f86cb9bb0f6c8700d0b61ed7d2c5321b5",
        "ledger/app/snapsync/data/store/db/13.sqm" to
            "495f541590bff52cefbffc96817800604ccef42c95a8fbcbf1800e8a131b1bcf",
        "ledger/app/snapsync/data/store/db/14.sqm" to
            "39642ee5a2d20528e9c65c2b3798927d9b6cbb62633443438672c12704835ab3",
        "ledger/app/snapsync/data/store/db/15.sqm" to
            "47cb425ef439827ece704c3cad4dcbf205a6d8ef523142de8feddf47c19786e6",
        // Phase 4.2 (membership): re-types `ledgerRow` and `membership`, drops `membership.closed` and
        // `pendingLeave.received`.
        "ledger/app/snapsync/data/store/db/16.sqm" to
            "f365d5ba59fd34eb695a684b7fec94130f399573f7a3ab8e598d24100a1fd15f",
        // Not merged yet: the id columns read as a `Stored` (the `InvalidProgramState` change).
        "ledger/app/snapsync/data/store/db/17.sqm" to
            "0e02ac6aa4c4831be3c55745267c54402ed6edd57c2698403aa38b7344caaa03",
        // Not merged yet: phase 4.7 (the album) types `membership.saveToAlbum` and `eventAlbum`'s columns as domain values.
        "ledger/app/snapsync/data/store/db/18.sqm" to
            "3c3af3b1baaa30f425b2d4064e87ba944c244a8ba8d8f89f236027edf93c1a43",
        // Phase 4.4c (sharing: manifest): the manifest record keeps what it declared and how many photos as columns.
        "ledger/app/snapsync/data/store/db/19.sqm" to
            "154b83c49f5c6269175515fd1c2aa1f93bac11e5da49d3bff54784025118f3e3",
        // Not merged yet: an upload row keeps when and by which entry point it was found (change `delivery-record`).
        "ledger/app/snapsync/data/store/db/20.sqm" to
            "93223c34752f3b5770555b5e2fc2554c5dcb37d5e740b247a0e8ccffe8520951",
        // Not merged yet: the mark record, each photo's name read once (change `keep-received-copies-out`).
        "ledger/app/snapsync/data/store/db/21.sqm" to
            "96636a85f7aa728a2da2a9f1abc1b6b8927b879185005aad96be523aba7565ce",
        // Not merged yet: the membership's dates read as a `StoredDate` (post-review phase 1).
        "ledger/app/snapsync/data/store/db/22.sqm" to
            "0e2edeacf57c941d1955c2ffc24456dac147e872ce2b06cd5160919a06a894b1",
    )

    @Test
    fun `every migration is pinned and none has changed`() {
        val found = chains.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "sqm" }
                .map { it.relativeTo(root).invariantSeparatorsPath to sha256(it) }.toList()
        }.toMap()
        assertEquals(
            pins.keys.sorted(),
            found.keys.sorted(),
            "the migrations and their pins differ: a new migration adds its pin here; a pin without a file means a " +
                "shipped migration was deleted, which a device that never ran it can no longer reach",
        )
        pins.forEach { (path, pinned) ->
            assertEquals(
                pinned,
                found.getValue(path),
                "$path changed. If it has merged, it has shipped: revert the edit and write a new migration. " +
                    "If it has not merged yet, update its pin here.",
            )
        }
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
