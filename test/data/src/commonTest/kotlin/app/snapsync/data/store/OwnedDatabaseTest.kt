package app.snapsync.data.store

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.snapsync.data.store.SharedDatabase.Companion.sharedDatabaseOver
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Log
import app.snapsync.inbound.LogLevel
import app.snapsync.inbound.LogLine
import app.snapsync.inbound.LogWriter
import app.snapsync.mock.DatabasesMock
import app.snapsync.ports.Databases
import app.snapsync.ports.DbOpen
import app.snapsync.ports.DbResult
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * A store's own database (`docs/architecture.md`, "Data and cross-process"): a statement that fails on it is a value,
 * the database stays open, and a store that prepares nothing is opened as it is.
 */
@OptIn(CompositionOnly::class)
class OwnedDatabaseTest {

    private val lines = mutableListOf<LogLine>()

    @BeforeTest
    fun record() {
        Log.install(
            listOf(object : LogWriter {
                override fun write(line: LogLine) {
                    lines += line
                }
            }),
        )
    }

    @AfterTest
    fun stop() {
        Log.install(emptyList())
    }

    private val device = DatabasesMock()

    /** A store over `ledger.db` that prepares nothing after its open. */
    private val store = object : OwnedDatabase<LedgerDatabase>(device.port(), LEDGER_DB_NAME, LedgerDatabase.Schema) {
        override fun over(driver: SqlDriver) = sharedDatabaseOver(driver)
    }

    @Test
    fun `a store that prepares nothing answers its statements`() {
        val imported = store.execute { it.legacyImportQueries.selectImported().executeAsList() }
        assertEquals(DbResult.Ok(emptyList()), imported)
    }

    @Test
    fun `a failed statement is a value, and the database stays open`() {
        store.execute { }
        device.lock()
        assertIs<DbResult.Failed>(store.execute { it.legacyImportQueries.selectImported().executeAsList() })

        device.lock(on = false)
        assertEquals(DbResult.Ok(Unit), store.execute { })
        assertEquals(listOf(LEDGER_DB_NAME), device.opened, "a failed statement is not a failed open")
    }

    @Test
    fun `a schema that cannot be brought up to date is reported once, naming where it stood`() {
        leaveAtVersionOne()
        val stuck = object : OwnedDatabase<Unit>(device.port(), "stuck.db", Unmigratable(2)) {
            override fun over(driver: SqlDriver) = Unit
        }

        repeat(3) { assertIs<DbResult.Failed>(stuck.execute { }) }

        val report = lines.single { it.level == LogLevel.ERROR }
        assertEquals(
            listOf("database" to "stuck.db", "from" to 1L, "to" to 2L),
            report.fields.take(3).map { it.name to it.value },
        )
    }

    @Test
    fun `a read-write open answered as only a read-only one may be is a broken port, never a failed store`() {
        for (answer in listOf(DbOpen.Missing, DbOpen.OldSchema)) {
            val broken = object : Databases by device.port() {
                override fun open(name: String, schema: SqlSchema<QueryResult.Value<Unit>>, readOnly: Boolean): DbOpen =
                    answer
            }
            val over = object : OwnedDatabase<Unit>(broken, "broken.db", Unmigratable(1)) {
                override fun over(driver: SqlDriver) = Unit
            }
            assertFailsWith<InvalidProgramState>("$answer") { over.execute { } }
        }
    }

    @Test
    fun `a locked device is not reported`() {
        device.lock()
        assertIs<DbResult.Failed>(store.execute { })
        assertEquals(emptyList(), lines.filter { it.level == LogLevel.ERROR })
    }

    private fun leaveAtVersionOne() {
        assertIs<DbOpen.Opened>(device.port().open("stuck.db", Unmigratable(1), readOnly = false))
    }

    /** A schema at [version] whose migration the database refuses: it creates the table that is there already. */
    private class Unmigratable(override val version: Long) : SqlSchema<QueryResult.Value<Unit>> {
        override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
            driver.execute(null, "CREATE TABLE held (id INTEGER)", 0)
            return QueryResult.Value(Unit)
        }

        override fun migrate(driver: SqlDriver, oldVersion: Long, newVersion: Long, vararg callbacks: AfterVersion) =
            create(driver)
    }
}
