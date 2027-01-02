package app.snapsync.data.store

import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.domain.program.Occurrence
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.Databases
import app.snapsync.ports.DbOpen
import app.snapsync.ports.DbResult
import app.snapsync.ports.OpenDatabase
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * A database this process opens **read-write** for the store that owns it — created if missing, migrated if old — and
 * the generated [D] the store builds [over] its driver, once.
 *
 * **Opened on first use, never at construction** (a locked background launch must not be forced into an open early),
 * one open at a time — `lazy`'s synchronized initialisation keeps two first uses from opening twice — and kept only
 * when it succeeded: a failed open is answered and replaced by a fresh attempt for the next use, so a locked device's
 * failure is retried rather than fixed for the process. [prepared] runs once on the database right after the open (the
 * shared database's legacy copy), each of its statement runs failing alone; it answering a failure fails the open.
 *
 * An open that fails while its schema is being brought up to date is reported to the operator, once per process: unlike
 * a locked device's, no retry mends it, and everything the store serves stands still meanwhile (SNAPSYNC-83).
 */
@OptIn(ExperimentalAtomicApi::class)
abstract class OwnedDatabase<D>(
    private val databases: Databases,
    /** The database's file name, as the store names it. */
    val name: String,
    schema: SqlSchema<QueryResult.Value<Unit>>,
) {
    private val schema = TrackedSchema(schema)

    private val log = Log("OwnedDatabase").unlabelled

    private val reported = AtomicBoolean(false)

    /** The generated database over [driver], its column adapters wired. */
    protected abstract fun over(driver: SqlDriver): D

    /**
     * What the store does once on the database, right after the open: nothing, unless it says otherwise. A failure it
     * answers fails the open, which the next use retries.
     */
    protected open fun prepared(database: Opened<D>): DbResult<Unit> = DbResult.Ok(Unit)

    /** That this database changed — a commit made through it, or (told by the store's owner) another process's. */
    val changes: StoreChanges = StoreChanges()

    private val attempt = AtomicReference(lazy(::openOnce))

    /** Runs [statements] on the database: a failed open or a failed statement is [DbResult.Failed]. */
    fun <T> execute(statements: (D) -> T): DbResult<T> {
        val current = attempt.load()
        return when (val open = current.value) {
            is DbResult.Ok -> open.value.handle.execute { statements(open.value.database) }
            is DbResult.Failed -> open.also { val _ = attempt.compareAndSet(current, lazy(::openOnce)) }
        }
    }

    private fun openOnce(): DbResult<Kept<D>> = when (val opened = databases.open(name, schema, readOnly = false)) {
        is DbOpen.Opened -> kept(
            opened.database.execute { driver -> Kept(opened.database, over(AnnouncingDriver(driver, changes))) },
        )
        is DbOpen.Failed -> refused(opened)
        DbOpen.Missing, DbOpen.OldSchema ->
            throw InvalidProgramState("only a read-only open answers a missing or an older database")
    }

    private fun refused(open: DbOpen.Failed): DbResult<Kept<D>> =
        DbResult.Failed(open.detail).also { unfinished(schema.unfinished(), open.detail) }

    private fun unfinished(build: Build, detail: String) = when (build) {
        Build.Finished -> Unit
        is Build.From -> report(build.version, detail)
    }

    private fun report(from: Long, detail: String) = when (Occurrence.of(seenBefore = reported.exchange(true))) {
        Occurrence.AGAIN -> Unit
        Occurrence.FIRST -> log.e(
            "a database could not be brought up to this build's schema",
            "database" of name,
            "from" of from,
            "to" of schema.version,
            "detail" of detail,
        )
    }

    private fun kept(open: DbResult<Kept<D>>): DbResult<Kept<D>> = when (open) {
        is DbResult.Ok -> preparedAs(open, prepared(Opened(open.value.handle, open.value.database)))
        is DbResult.Failed -> open
    }

    private fun preparedAs(open: DbResult.Ok<Kept<D>>, prepared: DbResult<Unit>): DbResult<Kept<D>> = when (prepared) {
        is DbResult.Ok -> open
        is DbResult.Failed -> prepared
    }

    /** The open database and the generated [database] over its driver, used only inside its [handle]'s execute. */
    private class Kept<D>(val handle: OpenDatabase, val database: D)

    /** The database just opened, as [prepared] reaches it: each [execute] its own run of statements, failing alone. */
    class Opened<D> internal constructor(private val handle: OpenDatabase, private val database: D) {
        fun <T> execute(statements: (D) -> T): DbResult<T> = handle.execute { statements(database) }
    }

    /** [schema], knowing which version it was building from while a create or migration has not finished. */
    private class TrackedSchema(private val schema: SqlSchema<QueryResult.Value<Unit>>) :
        SqlSchema<QueryResult.Value<Unit>> {
        private val from = AtomicReference<Build>(Build.Finished)

        override val version: Long get() = schema.version

        /** The last open's create or migration, while it has not finished. */
        fun unfinished(): Build = from.exchange(Build.Finished)

        override fun create(driver: SqlDriver): QueryResult.Value<Unit> = tracked(0) { schema.create(driver) }

        override fun migrate(
            driver: SqlDriver,
            oldVersion: Long,
            newVersion: Long,
            vararg callbacks: AfterVersion,
        ): QueryResult.Value<Unit> = tracked(oldVersion) { schema.migrate(driver, oldVersion, newVersion, *callbacks) }

        private fun tracked(version: Long, build: () -> QueryResult.Value<Unit>): QueryResult.Value<Unit> {
            from.store(Build.From(version))
            return build().also { from.store(Build.Finished) }
        }
    }

    /** Where an open's create or migration stands. */
    private sealed interface Build {
        /** None is under way: it was not needed, or it finished. */
        data object Finished : Build

        /** Started from [version] — 0 for a create — and not finished. */
        class From(val version: Long) : Build
    }
}
