package app.snapsync.data.store

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.snapsync.data.receiving.DOWNLOADS_DB_NAME
import app.snapsync.data.receiving.ReceivedRead
import app.snapsync.data.receiving.Store
import app.snapsync.data.receiving.ok
import app.snapsync.mock.DatabasesMock
import app.snapsync.ports.DbOpen
import app.snapsync.testids.testAssetId
import app.snapsync.testids.testDeviceId
import app.snapsync.testids.testEventId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A phone that last opened the app before 0.4 updates straight to this build. A phone keeps installing updates nobody
 * opens, so no release may assume the one before it ever ran.
 *
 * The older databases are written out here as 0.3 created them (`v0.3:adapter/generic/app/src/commonMain/sqldelight/`),
 * not built by this build's chain: what is held is that the chain accepts what a device really holds.
 */
class PreZeroFourUpdateTest {

    private val databases = DatabasesMock()

    /** Database [name] as an older build created it, by [statements], at [version]. */
    private fun left(name: String, version: Long, vararg statements: String) {
        val schema = object : SqlSchema<QueryResult.Value<Unit>> {
            override val version = version

            override fun create(driver: SqlDriver) =
                QueryResult.Value(statements.forEach { driver.execute(null, it, 0) })

            override fun migrate(
                driver: SqlDriver,
                oldVersion: Long,
                newVersion: Long,
                vararg callbacks: AfterVersion,
            ) = QueryResult.Value(Unit)
        }
        assertIs<DbOpen.Opened>(databases.port().open(name, schema, readOnly = false))
    }

    @Test
    fun `the photos 0_3 received stay received and its staged files are found`() = runTest {
        left(
            DOWNLOADS_DB_NAME,
            3,
            "CREATE TABLE downloadAsset (sourceDeviceId TEXT NOT NULL, sourceAssetId TEXT NOT NULL, " +
                "state TEXT NOT NULL, creationDate TEXT NOT NULL, createdLocalId TEXT, " +
                "PRIMARY KEY (sourceDeviceId, sourceAssetId))",
            "CREATE INDEX downloadAsset_createdLocalId ON downloadAsset(createdLocalId)",
            "CREATE TABLE downloadResource (sourceDeviceId TEXT NOT NULL, sourceAssetId TEXT NOT NULL, " +
                "resourceKey TEXT NOT NULL, url TEXT NOT NULL, role TEXT NOT NULL, contentType TEXT NOT NULL, " +
                "originalFilename TEXT NOT NULL, stagedPath TEXT, enqueued INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY (sourceDeviceId, sourceAssetId, resourceKey))",
            "INSERT INTO downloadAsset VALUES ('$DEVICE', 'IMP', 'IMPORTED', '2026-08-08T12:00:00Z', 'LOCAL-IMP')",
            "INSERT INTO downloadAsset VALUES ('$DEVICE', 'PEND', 'PENDING', '2026-08-08T12:00:00Z', NULL)",
            "INSERT INTO downloadResource VALUES ('$DEVICE', 'PEND', 'p.heic', 'https://x.invalid/p', 'primary', " +
                "'image/heic', 'P.HEIC', '/private/var/AppGroup/X/download-staging/D/p.heic', 1)",
        )

        val store = Store(databases)

        assertEquals(
            setOf(testAssetId("LOCAL-IMP")),
            assertIs<ReceivedRead.Ok>(store.received.received()).received.handles,
            "what was received is never shared back",
        )
        val census = store.counts.census().ok()
        assertEquals(1 to 2, census.imported to census.stillArriving, "both photos are kept, the received one settled")
        assertEquals(
            listOf("download-staging/D/p.heic"),
            store.strings("SELECT stagedPath FROM downloadResource"),
            "0.4 made a staged path relative to the shared area",
        )
    }

    @Test
    fun `an upload ledger from before 0_4 starts over and works`() {
        left(
            LEDGER_DB_NAME,
            6,
            "CREATE TABLE ledgerRow (key TEXT NOT NULL PRIMARY KEY, assetId TEXT NOT NULL, state TEXT NOT NULL, " +
                "attempt INTEGER NOT NULL, eventId TEXT NOT NULL DEFAULT '', creationDate TEXT NOT NULL DEFAULT '', " +
                "role TEXT NOT NULL DEFAULT '', contentType TEXT NOT NULL DEFAULT '', " +
                "originalFilename TEXT NOT NULL DEFAULT '')",
            "CREATE INDEX ledgerRow_assetId ON ledgerRow(assetId)",
            "INSERT INTO ledgerRow (key, assetId, state, attempt, eventId) VALUES ('k', 'a', 'UPLOADED', 1, '$EVENT')",
        )

        val shared = SharedDatabase(databases.port(), legacy = null)

        assertEquals(
            emptyList(),
            shared.use { it.ledgerQueries.selectManifestRows(EVENT).executeAsList() },
            "its rows are in states this build does not know: the next walk records the photos again",
        )
    }

    private companion object {
        val DEVICE = testDeviceId("DEV-A").value
        val EVENT = testEventId("E1").value
    }
}
