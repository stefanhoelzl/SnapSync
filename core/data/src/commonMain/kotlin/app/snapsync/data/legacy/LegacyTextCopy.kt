package app.snapsync.data.legacy

import app.snapsync.data.store.LegacySource
import app.snapsync.data.store.Stored
import app.snapsync.data.store.db.LedgerDatabase
import app.snapsync.domain.sharing.PublishedDeclaration
import app.snapsync.format.LegacyLeavesText
import app.snapsync.format.LegacyManifestDecode
import app.snapsync.format.LegacyManifestText
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.FileArea
import app.snapsync.ports.FileFailure
import app.snapsync.ports.FileResult
import app.snapsync.ports.Files

/** The file-held sources' copy: the manifest record and the pending leaves, each its rows and its mark in one go. */
internal class LegacyTextCopy(private val files: Files, private val homes: LegacyHomes) {
    private val log = Log("LegacyRecords")

    /**
     * One that does not parse is dropped, which costs one republish. The builds that kept it in a file never declared a
     * share settled.
     */
    fun copyManifest(db: LedgerDatabase) = when (
        val text = textOf(
            db,
            LegacySource.MANIFEST,
            LegacyHomes.LAST_UPLOADED,
        )
    ) {
        LegacyText.NothingToCopy -> Unit
        is LegacyText.Held -> {
            db.transaction {
                manifest(db, LegacyManifestText.decode(text.text))
                db.legacyImportQueries.markImported(LegacySource.MANIFEST.key)
            }
            homes.delete(LegacyHomes.LAST_UPLOADED)
        }
    }

    fun copyLeaves(db: LedgerDatabase) = when (
        val text = textOf(db, LegacySource.PENDING_LEAVES, LegacyHomes.PENDING_LEAVES)
    ) {
        LegacyText.NothingToCopy -> Unit
        is LegacyText.Held -> {
            db.transaction {
                LegacyLeavesText.decode(text.text)
                    .forEach { db.pendingLeaveQueries.recordPendingLeave(Stored.Valid(it)) }
                db.legacyImportQueries.markImported(LegacySource.PENDING_LEAVES.key)
            }
            homes.delete(LegacyHomes.PENDING_LEAVES)
        }
    }

    /** What [source]'s file at [path] holds: absent is marked, so never asked again, unreadable is not. */
    private fun textOf(db: LedgerDatabase, source: LegacySource, path: String): LegacyText =
        when (val read = files.read(FileArea.SHARED, path)) {
            is FileResult.Ok -> LegacyText.Held(read.value.decodeToString())
            FileResult.NotFound -> absent(db, source)
            is FileFailure -> unreadable(source, read)
        }

    private fun absent(db: LedgerDatabase, source: LegacySource): LegacyText {
        db.legacyImportQueries.markImported(source.key)
        return LegacyText.NothingToCopy
    }

    private fun unreadable(source: LegacySource, read: FileFailure): LegacyText {
        log.unlabelled.w("legacy source unreadable — retried at the next open", "source" of source.key, "read" of read)
        return LegacyText.NothingToCopy
    }

    private fun manifest(db: LedgerDatabase, decoded: LegacyManifestDecode) = when (decoded) {
        is LegacyManifestDecode.Valid -> db.uploadedManifestQueries.recordUploaded(
            Stored.Valid(decoded.event),
            decoded.version,
            decoded.manifest,
            PublishedDeclaration.SHARING,
            decoded.assets,
        ).let { }
        LegacyManifestDecode.Unparsed -> log.unlabelled.w("legacy manifest record does not parse — dropped")
        LegacyManifestDecode.NoEvent -> log.unlabelled.w("legacy manifest record names no event — dropped")
    }

    /** What a source's file gives the copy. */
    private sealed interface LegacyText {
        class Held(val text: String) : LegacyText

        /** None now: the file is not there, or cannot be read yet. */
        data object NothingToCopy : LegacyText
    }
}
