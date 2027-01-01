package app.snapsync.data.store

import app.cash.sqldelight.ColumnAdapter
import app.snapsync.domain.album.AlbumChoice
import app.snapsync.domain.album.AlbumFill
import app.snapsync.domain.album.EventAlbumId
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.asset.ResourceRole
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.event.DeletesAt
import app.snapsync.domain.event.EventEnd
import app.snapsync.domain.event.EventId
import app.snapsync.domain.event.EventStart
import app.snapsync.domain.event.OpenUntil
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.domain.sharing.CaptureCeiling
import app.snapsync.domain.sharing.CaptureCutoff
import app.snapsync.domain.time.Timestamp
import app.snapsync.format.ResourceRoleText
import app.snapsync.format.TimestampText

// The domain's values as the text columns that hold them (`docs/patterns.md`, "Formats live at the boundary"): the one
// place each column's encoding lives, wired once per database.

/**
 * What an id column held, as it was read: the id it spells, or [Empty]. A column is written only from an id, but the
 * rows a device holds were also written by earlier builds and copied in by migrations, so a read cannot promise one —
 * each reader says what a row that holds none means (`docs/patterns.md`, "The data layer").
 *
 * The ONE text an earlier build left that spells no id is the empty string: ledger.db's `12.sqm` parked every row
 * under the empty event, and downloads.db's `6.sqm` gave the rows planned before it one (`PENDING_CLEANUPS.md`,
 * "Parked ledger rows" and "Download rows with an empty event"). Every id any build wrote was the backend's or the
 * platform's canonical id, so any other text is an [InvalidProgramState]: there is no reading of it to offer.
 */
sealed interface Stored<out T : Any> {
    /** The id the column spells, or `null` for [Empty]. */
    val value: T?

    /** The id, for a column no migration ever emptied — every one but an event id's. */
    fun id(): T

    /** The column spells an id. */
    data class Valid<out T : Any>(override val value: T) : Stored<T> {
        override fun id(): T = value
    }

    /** The column holds the empty string a migration left: no id. Written back as it was read. */
    data object Empty : Stored<Nothing> {
        override val value: Nothing? get() = null

        override fun id(): Nothing = throw InvalidProgramState("only an event id column was ever emptied")
    }
}

/** An id column: the id's text exactly as it arrived, and [parse]'s reading of it. */
abstract class StoredIdColumnAdapter<T : Any> : ColumnAdapter<Stored<T>, String> {
    /** The one text a column holds that spells no id. */
    private val noId: Map<String, Stored.Empty> = mapOf(EMPTY to Stored.Empty)

    protected abstract fun parse(text: String): T?

    protected abstract fun text(value: T): String

    override fun decode(databaseValue: String): Stored<T> =
        noId[databaseValue]
            ?: Stored.Valid(parse(databaseValue) ?: throw InvalidProgramState("an id column holds an id or no text"))

    override fun encode(value: Stored<T>): String = when (value) {
        is Stored.Valid -> text(value.value)
        Stored.Empty -> EMPTY
    }

    private companion object {
        const val EMPTY = ""
    }
}

/** An asset id's column: its canonical string ([AssetId]). */
object AssetIdColumnAdapter : StoredIdColumnAdapter<AssetId>() {
    override fun parse(text: String) = AssetId.parse(text)

    override fun text(value: AssetId) = value.value
}

/** An event id's column: the id exactly as it arrived ([EventId]). */
object EventIdColumnAdapter : StoredIdColumnAdapter<EventId>() {
    override fun parse(text: String) = EventId.parse(text)

    override fun text(value: EventId) = value.value
}

/** A device id's column: the id exactly as it arrived ([DeviceId]). */
object DeviceIdColumnAdapter : StoredIdColumnAdapter<DeviceId>() {
    override fun parse(text: String) = DeviceId.parse(text)

    override fun text(value: DeviceId) = value.value
}

/**
 * What a date column held, as it was read: the date it spells, or the text that spells none — which a build never
 * wrote, so the file is damaged. A reader refuses the row ([app.snapsync.data.Parsed]); nothing is guessed for it.
 */
sealed interface StoredDate<out T : Any> {
    /** The column spells a date. */
    data class Read<out T : Any>(val value: T) : StoredDate<T>

    /** The column holds [text], which names no instant. Written back as it was read. */
    data class Unreadable(val text: String) : StoredDate<Nothing>

    companion object {
        /** The column for a date that may be none. */
        fun <T : Any> ofIfAny(value: T?): StoredDate<T>? = value?.let(::Read)
    }
}

/** A date role's column: its timestamp's canonical text ([TimestampText]). Each role says how it wraps a timestamp. */
abstract class TimestampColumnAdapter<T : Any> : ColumnAdapter<StoredDate<T>, String> {
    protected abstract fun wrap(at: Timestamp): T

    protected abstract fun unwrap(value: T): Timestamp

    override fun decode(databaseValue: String): StoredDate<T> =
        TimestampText.parse(databaseValue)?.let { StoredDate.Read(wrap(it)) } ?: StoredDate.Unreadable(databaseValue)

    override fun encode(value: StoredDate<T>): String = when (value) {
        is StoredDate.Read -> TimestampText.format(unwrap(value.value))
        is StoredDate.Unreadable -> value.text
    }
}

object CaptureCutoffColumnAdapter : TimestampColumnAdapter<CaptureCutoff>() {
    override fun wrap(at: Timestamp) = CaptureCutoff(at)

    override fun unwrap(value: CaptureCutoff) = value.at
}

object CaptureCeilingColumnAdapter : TimestampColumnAdapter<CaptureCeiling>() {
    override fun wrap(at: Timestamp) = CaptureCeiling(at)

    override fun unwrap(value: CaptureCeiling) = value.at
}

object EventStartColumnAdapter : TimestampColumnAdapter<EventStart>() {
    override fun wrap(at: Timestamp) = EventStart(at)

    override fun unwrap(value: EventStart) = value.at
}

object EventEndColumnAdapter : TimestampColumnAdapter<EventEnd>() {
    override fun wrap(at: Timestamp) = EventEnd(at)

    override fun unwrap(value: EventEnd) = value.at
}

object OpenUntilColumnAdapter : TimestampColumnAdapter<OpenUntil>() {
    override fun wrap(at: Timestamp) = OpenUntil(at)

    override fun unwrap(value: OpenUntil) = value.at
}

object DeletesAtColumnAdapter : TimestampColumnAdapter<DeletesAt>() {
    override fun wrap(at: Timestamp) = DeletesAt(at)

    override fun unwrap(value: DeletesAt) = value.at
}

/**
 * The membership's album column: 1 for an album, 0 for none — the bytes every build has written there, read as the
 * member's choice. Any other value reads as no album, as SQLDelight's own flag read it.
 */
object AlbumChoiceColumnAdapter : ColumnAdapter<AlbumChoice, Long> {
    override fun decode(databaseValue: Long): AlbumChoice = AlbumChoice.of(saved = databaseValue == 1L)

    override fun encode(value: AlbumChoice): Long = when (value) {
        AlbumChoice.SaveToAlbum -> 1L
        AlbumChoice.LibraryOnly -> 0L
    }
}

/** An event album's column: the id exactly as the platform wrote it. */
object EventAlbumIdColumnAdapter : ColumnAdapter<EventAlbumId, String> {
    override fun decode(databaseValue: String): EventAlbumId = EventAlbumId(databaseValue)

    override fun encode(value: EventAlbumId): String = value.value
}

/** An event album's mark: 1 once it has held a photo, 0 before — any other value reads as not yet filled. */
object AlbumFillColumnAdapter : ColumnAdapter<AlbumFill, Long> {
    override fun decode(databaseValue: Long): AlbumFill = AlbumFill.of(heldAPhoto = databaseValue == 1L)

    override fun encode(value: AlbumFill): Long = when (value) {
        AlbumFill.Filled -> 1L
        AlbumFill.NotYetFilled -> 0L
    }
}

/**
 * A received resource's role: its token ([ResourceRoleText]). Every build stored what the union served, and
 * downloads.db's `14.sqm` dropped the rows whose role no build names, so any other text is an [InvalidProgramState].
 */
object ResourceRoleColumnAdapter : ColumnAdapter<ResourceRole, String> {
    override fun decode(databaseValue: String): ResourceRole =
        ResourceRoleText.parse(databaseValue) ?: throw InvalidProgramState("a role column holds a role")

    override fun encode(value: ResourceRole): String = ResourceRoleText.of(value)
}
