package app.snapsync.databases

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import app.snapsync.engine.LEDGER_APP_GROUP
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.objc.checkedObjC
import app.snapsync.objc.isNoSuchFile
import app.snapsync.platform.PlatformCalls
import app.snapsync.ports.DatabaseHandlers
import app.snapsync.ports.Databases
import app.snapsync.ports.DbOpen
import co.touchlab.sqliter.DatabaseConfiguration
import co.touchlab.sqliter.NO_VERSION_CHECK
import co.touchlab.sqliter.createDatabaseManager
import co.touchlab.sqliter.getVersion
import co.touchlab.sqliter.withConnection
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileProtectionKey
import kotlin.concurrent.Volatile

/**
 * The iOS [Databases]: SQLite files in the **App-Group container**, over SQLDelight's native driver — so the app
 * and the upload extension open the same file (WAL: one writer per kind of write, concurrent readers).
 *
 * [basePath] is the container, resolved once: the production constructor looks it up when the adapter is
 * built — a path resolve, not I/O, so building the composition still opens nothing — and a test passes a
 * directory it owns, because a bundle-less test binary has no App-Group entitlement. `null` is a build without
 * that entitlement: every open then answers [DbOpen.Failed] naming it. Before this port the store factories
 * crashed the process there instead; a store that cannot be reached now fails where it is used, which every
 * caller of a store already handles.
 *
 * **Placement is the failure to guard.** The base path travels through the driver's `onConfiguration` into
 * `extendedConfig.basePath`, a nested copy whose failure mode is not an error but a database opened *somewhere
 * else* — the process's private sandbox — where every read and write succeeds and the two processes silently
 * stop sharing it. `IosDatabasesContractTest` opens the databases for real.
 *
 * **File protection** is set explicitly to `CompleteUntilFirstUserAuthentication` on every open, so the
 * extension can open a database on a **locked** device (readable after the first unlock since boot) without
 * that depending on the absence of a `default-data-protection = NSFileProtectionComplete` entitlement. WAL means
 * three files; a missing `-wal`/`-shm` is a harmless no-op.
 *
 * **A read-only open never creates, migrates or writes**: it checks the file exists, then opens with SQLiter's
 * version check disabled and reads `user_version` itself, answering [DbOpen.OldSchema] below the schema's.
 * (SQLiter keeps its `SQLITE_OPEN_READONLY` flag internal, so "read-only" is this class's discipline — no DDL, no
 * migration, and a caller that reads only — not the connection's mode.)
 *
 * **What the other process committed arrives as a Darwin notification** ([DarwinCommits]): each commit through an
 * opened driver posts the database's notification, and each opened driver observes it, delivering a notice that is
 * not its own commit to [DatabaseHandlers.onChangedElsewhere]. One open per database per process is the shape
 * production has (the storage services keep theirs): two opens in one process are two connections, and each would
 * hear the other's commits as another process's.
 */
@OptIn(ExperimentalForeignApi::class)
class IosDatabases(private val basePath: String?) : Databases {

    /** Production: the shared App-Group container (a secondary constructor, not a default — `docs/architecture.md`). */
    constructor() : this(
        NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(LEDGER_APP_GROUP)?.path,
    )

    private val log = Log("databases")

    /** Who is told of another process's commits; until someone listens, nobody is. */
    @Volatile
    private var handlers: DatabaseHandlers? = null

    @CompositionOnly
    override fun inbound(handlers: DatabaseHandlers) {
        this.handlers = handlers
    }

    /** [driver], announcing its commits to the other process and hearing the other process's. */
    private fun signalled(name: String, driver: SqlDriver): SqlDriver {
        val commits = DarwinCommits(name, driver, log) { handlers?.onChangedElsewhere?.deliver(name) }
        return CommitSignalling(driver, committed = commits::post, closed = commits::close)
    }

    override fun open(name: String, schema: SqlSchema<QueryResult.Value<Unit>>, readOnly: Boolean): DbOpen {
        val base = basePath
            ?: return DbOpen.Failed(
                "App Group container '$LEDGER_APP_GROUP' unavailable — the application-groups entitlement is " +
                    "missing or unprovisioned",
            )
        if (readOnly && !NSFileManager.defaultManager.fileExistsAtPath("$base/$name")) return DbOpen.Missing
        val opened = PlatformCalls.attempt {
            if (readOnly) openReadOnly(base, name, schema) else openReadWrite(base, name, schema)
        }.getOrElse { return DbOpen.Failed("${it::class.simpleName}: ${it.message}") }
        return when (opened) {
            is Driven.Opened -> signalledOpen(name, opened.driver)
            is Driven.Answered -> opened.answer
        }
    }

    // The commit signalling reads the database too (`PRAGMA data_version`), so it can fail like the open: then the open
    // failed, and the driver it would have wrapped is closed.
    private fun signalledOpen(name: String, driver: SqlDriver): DbOpen =
        PlatformCalls.attempt { DbOpen.Opened(IosOpenDatabase(signalled(name, driver))) }.getOrElse {
            driver.close()
            DbOpen.Failed("${it::class.simpleName}: ${it.message}")
        }

    /** An open's outcome before the commit signalling wraps it: the driver, or the port's answer without one. */
    private sealed interface Driven {
        class Opened(val driver: SqlDriver) : Driven

        class Answered(val answer: DbOpen) : Driven
    }

    private fun openReadWrite(base: String, name: String, schema: SqlSchema<QueryResult.Value<Unit>>): Driven {
        // The driver creates a new file at the schema's version and migrates an older one, inside its own open.
        val driver = NativeSqliteDriver(
            schema = schema,
            name = name,
            onConfiguration = { it.copy(extendedConfig = it.extendedConfig.copy(basePath = base)) },
        )
        // The driver connects lazily: until its first statement it has neither opened, created nor migrated the file,
        // so a database that cannot be opened would answer `Opened` and fail only at first use. One read here makes
        // the open real — a failure throws into `open`'s guard and answers `Failed` — and creates the file before
        // anyone looks for it.
        userVersion(driver)
        protect(base, name)
        return Driven.Opened(driver)
    }

    private fun userVersion(driver: SqlDriver): Long =
        driver.executeQuery(null, "PRAGMA user_version", { cursor ->
            QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L)
        }, 0).value

    private fun openReadOnly(base: String, name: String, schema: SqlSchema<QueryResult.Value<Unit>>): Driven {
        val manager = createDatabaseManager(
            DatabaseConfiguration(
                name = name,
                version = NO_VERSION_CHECK,
                create = {},
                extendedConfig = DatabaseConfiguration.Extended(basePath = base),
            ),
        )
        val version = manager.withConnection { it.getVersion() }.toLong()
        return when {
            version < schema.version -> Driven.Answered(DbOpen.OldSchema)
            version > schema.version -> Driven.Answered(
                DbOpen.Failed("schema version $version is newer than this build's ${schema.version}"),
            )
            else -> Driven.Opened(NativeSqliteDriver(manager))
        }
    }

    private fun protect(base: String, name: String) {
        val attributes = mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionCompleteUntilFirstUserAuthentication)
        for (suffix in listOf("", "-wal", "-shm")) {
            val path = "$base/$name$suffix"
            checkedObjC("setAttributes") { NSFileManager.defaultManager.setAttributes(attributes, path, error = it) }
                .onFailure {
                    if (!it.isNoSuchFile) {
                        log.unlabelled.w(
                            "file protection not set on <path>",
                            "path" of path,
                            cause = it,
                        )
                    }
                }
        }
    }
}
