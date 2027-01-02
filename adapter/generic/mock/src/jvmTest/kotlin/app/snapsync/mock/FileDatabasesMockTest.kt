package app.snapsync.mock

import app.cash.sqldelight.db.SqlDriver
import app.snapsync.contracts.Binding
import app.snapsync.contracts.BindingKind
import app.snapsync.contracts.CallLog
import app.snapsync.contracts.DatabasesContract
import app.snapsync.contracts.DatabasesState
import app.snapsync.contracts.DatabasesSubject
import app.snapsync.contracts.Entered
import app.snapsync.contracts.currentHost
import app.snapsync.contracts.proxy.recorded
import app.snapsync.contracts.verify
import app.snapsync.ports.DbOpen
import app.snapsync.ports.DbResult
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The databases mock with a directory — the launch-time adapters' persisted databases (`docs/control-channel.md`,
 * "Launch-time adapters") — holds to the same contract as the in-memory one, and a second mock over the same directory
 * (the next launch, or the other process) opens what the first wrote.
 */
class FileDatabasesMockTest {

    private fun directory(): String = Files.createTempDirectory("mock-databases").toString()

    private val binding = object : Binding<DatabasesState, DatabasesSubject> {
        override val host = currentHost
        override val kind = BindingKind.Fake
        override val adapter = Process::class
        override val reaches =
            setOf(
                DatabasesState.ABSENT,
                DatabasesState.CURRENT,
                DatabasesState.OLD,
                DatabasesState.NEWER,
                DatabasesState.UNOPENABLE,
                DatabasesState.SHARED,
                DatabasesState.CONTENDED,
            )
        override fun create(state: DatabasesState, clauseId: String, log: CallLog): Entered<DatabasesSubject> {
            val refusals = if (state == DatabasesState.UNOPENABLE) {
                mapOf(
                    DatabasesContract.NAME to DbOpen.Failed("unopenable"),
                )
            } else {
                emptyMap()
            }
            val device = DatabasesMock(refusals, directory())
            val databases = device.port().recorded(log)
            when (state) {
                DatabasesState.CURRENT, DatabasesState.SHARED, DatabasesState.CONTENDED ->
                    DatabasesContract.enterCurrent(databases)
                DatabasesState.OLD -> DatabasesContract.enterOld(databases)
                DatabasesState.NEWER -> DatabasesContract.enterNewer(databases)
                DatabasesState.ABSENT, DatabasesState.UNOPENABLE -> Unit
            }
            return Entered.Ready(
                DatabasesSubject(databases, elsewhere = device::port, contend = { device.contend() }),
            )
        }
    }

    @Test
    fun `the file-backed databases satisfy the Databases contract`() = verify(DatabasesContract, binding)

    @Test
    fun `the next launch opens what the last one wrote`() {
        val dir = directory()
        DatabasesContract.enterCurrent(DatabasesMock(directory = dir).port())
        val next = DatabasesMock(directory = dir).port()
        val opened =
            assertIs<DbOpen.Opened>(next.open(DatabasesContract.NAME, DatabasesContract.Current, readOnly = true))
        val driver = assertIs<DbResult.Ok<SqlDriver>>(opened.database.execute { it }).value
        val kept = driver.executeQuery(null, "SELECT v FROM probe WHERE id = 1", { c ->
            app.cash.sqldelight.db.QueryResult.Value(if (c.next().value) c.getString(0) else null)
        }, 0).value
        assertEquals(DatabasesContract.KEPT, kept)
    }
}
