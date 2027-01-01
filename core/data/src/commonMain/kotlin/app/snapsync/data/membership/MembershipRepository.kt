package app.snapsync.data.membership

import app.snapsync.data.membership.MembershipEnds.leave
import app.snapsync.data.membership.MembershipRows.membership
import app.snapsync.data.membership.MembershipWrites.enter
import app.snapsync.data.membership.MembershipWrites.markDeleted
import app.snapsync.data.membership.MembershipWrites.membershipRead
import app.snapsync.data.membership.MembershipWrites.reconfigure
import app.snapsync.data.membership.MembershipWrites.update
import app.snapsync.data.store.SharedDatabase
import app.snapsync.domain.event.Event
import app.snapsync.domain.membership.ConfirmedDeletion
import app.snapsync.domain.membership.Enrolled
import app.snapsync.domain.membership.LeftMembership
import app.snapsync.domain.membership.Membership
import app.snapsync.domain.membership.MembershipRead
import app.snapsync.domain.membership.Share
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.DbResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

/**
 * **This device's membership** (`docs/architecture.md`, "Data and cross-process") — the `membership` row of the shared
 * database, and every write that changes it. Both processes read it; the app writes it.
 *
 * Reinstalling is leaving: the database dies with the install, so a reinstalled device reads not joined and rejoins
 * only by opening the invite again.
 *
 * Every write after the entry is a **compare-and-set**: it names the membership it was decided for, and changes the
 * row only while it still holds that event, not deleted — a decision taken over a membership a switch, a leave or a
 * deletion replaced meanwhile changes nothing and says so. A leave is **one transaction**: the row, the leave owed to
 * the backend, and the event's check times, together or not at all. So is a share change and the manifest version.
 *
 * [state] is seeded by its first use — never at construction, so building the composition opens no database — and
 * re-read by [reload] at every entry: another process's commit is not otherwise seen here.
 */
class MembershipRepository(private val db: SharedDatabase) {

    private val seeded = MutableStateFlow<StateFlow<MembershipRead>?>(null)

    private val held = lazy { MutableStateFlow(read()).also { seeded.value = it } }

    /** The membership as last read conclusively — [MembershipRead.Unreadable] only until a read was. */
    val state: StateFlow<MembershipRead> get() = held.value

    /**
     * [state] as it changes, from its first use on — following it never seeds it, so a composition that follows it
     * opens no database: a locked background launch reads nothing until its work does.
     */
    val changes: Flow<MembershipRead> = flow { seeded.filterNotNull().collect { emitAll(it) } }

    /** The membership as the store holds it now. Never raises. */
    fun read(): MembershipRead = when (val read = db.execute { it.membershipRead() }) {
        is DbResult.Ok -> read.value
        is DbResult.Failed -> MembershipRead.Unavailable("the shared database is unreadable: ${read.detail}")
    }.also(::logged)

    /**
     * Re-read the membership into [state]. A read that could not be made keeps the last conclusive one: at an entry's
     * cadence a passing failure would otherwise drop a good membership from the screen. The read is
     * made inside the update, so of two reloads at once the one overtaken reads again and never shows an older row.
     */
    fun reload() {
        held.value.update { shown -> afterReload(shown, read()) }
    }

    /** Enter [enrolled]'s membership — only while this device holds none. */
    fun enter(enrolled: Enrolled): EnterWrite = when (
        val entered = written(db.execute { it.transactionWithResult { it.enter(enrolled.membership) } })
    ) {
        is DbResult.Ok -> entered.value
        is DbResult.Failed -> EnterWrite.Failed(entered.detail)
    }

    /** Mark [active] deleted, as [evidence] proves it is — while it is still the active membership. */
    fun markDeleted(active: Membership.Active, evidence: ConfirmedDeletion): MarkWrite = when (
        val marked = written(db.execute { it.transactionWithResult { it.markDeleted(evidence.event, active) } })
    ) {
        is DbResult.Ok -> marked.value
        is DbResult.Failed -> MarkWrite.Failed(marked.detail)
    }

    /** Fold [event] — the server's facts of [active]'s event — into it, while it is still the active membership. */
    fun update(active: Membership.Active, event: Event): UpdateWrite =
        answered(written(db.execute { it.transactionWithResult { it.update(Membership.Active(event, active.share)) } }))

    /**
     * Replace [active]'s share with [share] and advance the manifest version — in ONE transaction, so a share that
     * landed is always one a cycle publishes, and one that did not changed nothing.
     */
    fun reconfigure(active: Membership.Active, share: Share): UpdateWrite =
        answered(
            written(db.execute { it.transactionWithResult { it.reconfigure(Membership.Active(active.event, share)) } }),
        )

    /**
     * Leave the membership held: in ONE transaction the membership goes, the leave is recorded as owed to the backend,
     * and the event's check times are forgotten — or nothing happens and the member stays fully joined.
     */
    fun leave(): LeaveWrite = when (val left = written(db.execute { it.transactionWithResult { it.leave() } })) {
        is DbResult.Ok -> left.value
        is DbResult.Failed -> LeaveWrite.Failed(left.detail)
    }

    private fun answered(updated: DbResult<UpdateWrite>): UpdateWrite = when (updated) {
        is DbResult.Ok -> updated.value
        is DbResult.Failed -> UpdateWrite.Failed(updated.detail)
    }

    /** [write] as it answered — and, once it was made, the membership re-read. */
    private fun <T> written(write: DbResult<T>): DbResult<T> = when (write) {
        is DbResult.Ok -> write.also { reload() }
        is DbResult.Failed -> write
    }

    private companion object {
        private fun logged(read: MembershipRead) = when (read) {
            is MembershipRead.Unreadable ->
                log.unlabelled.w("membership unreadable — never \"not joined\"", "detail" of read.detail)
            is MembershipRead.Joined, is MembershipRead.NotJoined -> Unit
        }

        /** What a reload keeps: a conclusive read, or — when the fresh one is not — the last conclusive one. */
        private fun afterReload(last: MembershipRead, fresh: MembershipRead): MembershipRead = when (fresh) {
            is MembershipRead.Joined, is MembershipRead.NotJoined -> fresh
            is MembershipRead.Unreadable -> kept(last, fresh)
        }

        private fun kept(last: MembershipRead, fresh: MembershipRead.Unreadable): MembershipRead = when (last) {
            is MembershipRead.Joined, is MembershipRead.NotJoined -> last
            is MembershipRead.Unreadable -> fresh
        }
    }
}

private val log = Log("MembershipRepository")

/** What [MembershipRepository.enter] did. */
sealed interface EnterWrite {
    data class Entered(val active: Membership.Active) : EnterWrite

    /** This device is already a member of that event: nothing was written. */
    data object AlreadyJoined : EnterWrite

    /** This device is a member of another event: nothing was written — a switch leaves first. */
    data object JoinedElsewhere : EnterWrite

    data class Failed(val detail: String) : EnterWrite
}

/** What [MembershipRepository.markDeleted] did. */
sealed interface MarkWrite {
    data class Marked(val deleted: Membership.Deleted) : MarkWrite

    /** The membership was no longer the active one: nothing was written. */
    data object Superseded : MarkWrite

    data class Failed(val detail: String) : MarkWrite
}

/** What [MembershipRepository.update] or [MembershipRepository.reconfigure] did. */
sealed interface UpdateWrite {
    data class Updated(val active: Membership.Active) : UpdateWrite

    /** The membership was no longer the active one: nothing was written. */
    data object Superseded : UpdateWrite

    data class Failed(val detail: String) : UpdateWrite
}

/** What [MembershipRepository.leave] did. */
sealed interface LeaveWrite {
    class Left(val evidence: LeftMembership) : LeaveWrite

    /** No membership was held: nothing was written. */
    data object NotJoined : LeaveWrite

    /** Nothing was written: the member is fully joined. */
    data class Failed(val detail: String) : LeaveWrite
}
