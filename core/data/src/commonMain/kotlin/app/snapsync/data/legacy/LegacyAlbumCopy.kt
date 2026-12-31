package app.snapsync.data.legacy

import app.snapsync.data.store.LegacySource
import app.snapsync.data.store.Stored
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.format.LegacyAlbum
import app.snapsync.format.LegacyAlbumText
import app.snapsync.inbound.Log
import app.snapsync.ports.PrefRead
import app.snapsync.ports.Preferences

/**
 * The event-album map's copy: which album each event's photos went into, and whether it was filled. An entry naming no
 * event is dropped: its album is found again by name at the next placement.
 */
internal class LegacyAlbumCopy(private val preferences: Preferences, private val homes: LegacyHomes) {
    private val log = Log("LegacyRecords")

    fun copy(db: LedgerDatabase) =
        copy(db, preferences.get(LegacyHomes.ALBUM_MAP_KEY), preferences.get(LegacyHomes.ALBUM_FILLED_KEY))

    private fun copy(db: LedgerDatabase, map: PrefRead, filled: PrefRead) = when (map) {
        is PrefRead.Value, PrefRead.Absent -> when (filled) {
            is PrefRead.Value, PrefRead.Absent ->
                copy(db, LegacyAlbumText.decode(LegacyHomes.textOf(map), LegacyHomes.textOf(filled)))
            is PrefRead.Unavailable -> unreadable()
        }
        is PrefRead.Unavailable -> unreadable()
    }

    private fun unreadable() = log.unlabelled.w("legacy event-album map unreadable — retried at the next open")

    private fun copy(db: LedgerDatabase, albums: List<LegacyAlbum>) {
        db.transaction {
            albums.forEach { db.eventAlbumQueries.importAlbum(Stored.Valid(it.event), it.album, it.fill) }
            db.legacyImportQueries.markImported(LegacySource.ALBUM.key)
        }
        homes.forgetAlbums()
    }
}
