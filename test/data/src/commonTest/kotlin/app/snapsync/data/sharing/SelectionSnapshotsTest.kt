@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) // runCurrent

package app.snapsync.data.sharing

import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.sharing.PhotoAccess
import app.snapsync.mock.LibraryAssets
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The selection a partial grant reads: unread — never an empty selection — until one is published.
 */
class SelectionSnapshotsTest {

    private val a = LibraryAssets.photo("A", DURING)
    private val b = LibraryAssets.photo("B", DURING)
    private val c = LibraryAssets.photo("C", DURING)

    private fun SelectionState.ids(): List<AssetId>? = (this as? SelectionState.Read)?.facts()?.map { it.assetId }

    @Test
    fun `a selection is unread until one is published`() {
        val selection = SelectionSnapshots()
        assertNull(selection.read)
    }

    @Test
    fun `the latest selection published is the one read`() {
        val snapshots = SelectionSnapshots()
        snapshots.publish(SelectionState.Read(listOf(a, b)))
        snapshots.publish(SelectionState.Read(listOf(c)))
        assertEquals(ids("C"), snapshots.read?.ids())
    }

    @Test
    fun `waiting for a selection returns once one is read - an empty one is read`() = runTest {
        val selection = SelectionSnapshots()
        var read = false
        launch {
            selection.awaitRead()
            read = true
        }
        runCurrent()
        assertFalse(read, "nothing has been read yet")

        selection.publish(SelectionState.Read(emptyList()))
        runCurrent()
        assertTrue(read)
        assertEquals(emptyList(), assertNotNull(selection.read).facts())
    }

    @Test
    fun `only a partial grant waits for the selection, and the selection counts its photos`() = runTest {
        val selection = SelectionSnapshots()
        assertNull(selection.selectedPhotos, "an unread selection is no count")
        selection.awaitAnswerable(PhotoAccess.FULL)
        selection.awaitAnswerable(PhotoAccess.NONE)
        var answered = false
        launch {
            selection.awaitAnswerable(PhotoAccess.LIMITED)
            answered = true
        }
        runCurrent()
        assertFalse(answered, "a partial grant waits for its selection")

        selection.publish(SelectionState.Read(listOf(a, b)))
        runCurrent()
        assertTrue(answered)
        assertEquals(2, selection.selectedPhotos)
    }

    @Test
    fun `a partial grant's selection is answerable once, when it is read`() = runTest {
        val selection = SelectionSnapshots()
        assertEquals(listOf(Unit), selection.answerableOnce(PhotoAccess.FULL).toList(), "nothing to wait for")
        var answered = 0
        launch { selection.answerableOnce(PhotoAccess.LIMITED).collect { answered++ } }
        runCurrent()
        assertEquals(0, answered, "a partial grant waits for its selection")
        selection.publish(SelectionState.Read(listOf(a)))
        runCurrent()
        assertEquals(1, answered)
    }

    @Test
    fun `a selection's resources are those in hand for the ids asked`() = runTest {
        val resources = SelectionState.Read(listOf(a, b, c)).resources()
        assertEquals(listOf("A", "C"), resources.of(ids("C", "A", "GONE").toSet()).resolvedIds())
        assertEquals(emptyList(), resources.of(emptySet()).resolvedIds())
    }
}
