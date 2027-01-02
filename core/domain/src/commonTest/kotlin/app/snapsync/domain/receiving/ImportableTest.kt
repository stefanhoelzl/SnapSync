package app.snapsync.domain.receiving

import app.snapsync.domain.asset.CaptureDate
import app.snapsync.domain.event.ts
import app.snapsync.domain.sharing.PhotoAccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** What an import pass takes, spares and leaves, and when a recognition of received photos is due. */
class ImportableTest {
    private val a = Importable(ref("A"), CaptureDate.Undated)
    private val b = Importable(ref("B"), CaptureDate.Undated)

    @Test
    fun the_next_photo_is_the_first_neither_attempted_here_nor_claimed() {
        fun next(attempted: Set<AssetRef> = emptySet(), claimed: Set<AssetRef> = emptySet()) =
            ImportCandidate.of(listOf(a, b), attempted, claimed)

        assertEquals(a, assertIs<ImportCandidate.Next>(next()).photo)
        assertEquals(b, assertIs<ImportCandidate.Next>(next(attempted = setOf(a.ref))).photo)
        assertEquals(b, assertIs<ImportCandidate.Next>(next(claimed = setOf(a.ref))).photo)
        assertEquals(ImportCandidate.None, next(attempted = setOf(a.ref), claimed = setOf(b.ref)))
        assertEquals(ImportCandidate.None, ImportCandidate.of(emptyList(), emptySet(), emptySet()))
    }

    @Test
    fun a_photo_no_longer_listed_is_withdrawn_unless_its_import_runs_here() {
        val stored = listOf(ref("LISTED"), ref("GONE"), ref("IMPORTING"))
        val withdrawn = WithdrawnRefs.of(stored, listed = setOf(ref("LISTED")), claimed = setOf(ref("IMPORTING")))
        assertEquals(listOf(ref("GONE")), withdrawn.refs)
    }

    @Test
    fun an_import_runs_here_when_its_photo_is_claimed_here() {
        assertEquals(ImportHere.RUNNING, ImportHere.of(a.ref, claimed = setOf(a.ref)))
        assertEquals(ImportHere.NOT_RUNNING, ImportHere.of(a.ref, claimed = setOf(b.ref)))
    }

    @Test
    fun a_failed_import_left_its_bytes_unless_the_library_took_them() {
        assertEquals(StagedBytesLeft.CONSUMED, StagedBytesLeft.of(consumed = true))
        assertEquals(StagedBytesLeft.LEFT, StagedBytesLeft.of(consumed = false))
    }

    @Test
    fun anything_to_download_or_to_import_still_waits() {
        assertEquals(StillWaiting.NONE, StillWaiting.of(toDownload = 0, toImport = 0))
        assertEquals(StillWaiting.SOME, StillWaiting.of(toDownload = 1, toImport = 0))
        assertEquals(StillWaiting.SOME, StillWaiting.of(toDownload = 0, toImport = 1))
    }

    @Test
    fun a_look_for_marked_photos_covers_its_window_or_every_date() {
        val window = CaptureScope.Window(ts("2026-07-14T00:00:00Z"), ts("2026-07-15T00:00:00Z"))
        val within = CaptureDate.Dated(ts("2026-07-14T12:00:00Z"))
        val after = CaptureDate.Dated(ts("2026-07-16T12:00:00Z"))
        assertTrue(window.includes(within))
        assertFalse(window.includes(after))
        for (captured in listOf(within, after, CaptureDate.Undated)) assertTrue(CaptureScope.Any.includes(captured))
    }

    @Test
    fun a_recognition_is_due_once_per_process_and_only_with_a_grant() {
        assertEquals(RecognitionRecord.RECORDED, RecognitionRecord.of(recorded = true))
        assertEquals(RecognitionRecord.NOT_RECORDED, RecognitionRecord.of(recorded = false))
        for (ask in RecognitionAsk.entries) for (recorded in RecognitionRecord.entries) {
            fun need(access: PhotoAccess, ranHere: Boolean) = RecognitionNeed.of(access, ranHere, ask, recorded)
            assertEquals(RecognitionNeed.NOT_DUE, need(PhotoAccess.NONE, ranHere = false), "$ask $recorded")
            assertEquals(RecognitionNeed.NOT_DUE, need(PhotoAccess.FULL, ranHere = true), "$ask $recorded")
        }
    }

    @Test
    fun only_a_selection_is_satisfied_by_what_the_store_holds() {
        fun need(ask: RecognitionAsk, recorded: RecognitionRecord) =
            RecognitionNeed.of(PhotoAccess.LIMITED, ranHere = false, ask, recorded)

        assertEquals(
            RecognitionNeed.NOT_DUE,
            need(RecognitionAsk.AFTER_SELECTION, RecognitionRecord.RECORDED),
        )
        assertEquals(RecognitionNeed.DUE, need(RecognitionAsk.AFTER_SELECTION, RecognitionRecord.NOT_RECORDED))
        assertEquals(RecognitionNeed.DUE, need(RecognitionAsk.BEFORE_IMPORTING, RecognitionRecord.RECORDED))
        assertEquals(RecognitionNeed.DUE, need(RecognitionAsk.BEFORE_IMPORTING, RecognitionRecord.NOT_RECORDED))
    }

    @Test
    fun one_pass_for_two_asks_is_due_whenever_either_is() {
        for (one in RecognitionAsk.entries) for (other in RecognitionAsk.entries) {
            for (recorded in RecognitionRecord.entries) {
                fun need(ask: RecognitionAsk) = RecognitionNeed.of(PhotoAccess.FULL, ranHere = false, ask, recorded)
                val either = if (need(one) == RecognitionNeed.DUE) RecognitionNeed.DUE else need(other)
                assertEquals(either, need(one.with(other)), "$one with $other, $recorded")
            }
        }
    }
}
