package app.snapsync.data.receiving

import app.snapsync.data.receiving.DownloadDatabaseFile.Companion.read
import app.snapsync.data.receiving.PlanStatements.record
import app.snapsync.data.receiving.PlanStatements.withdrawn
import app.snapsync.data.receiving.RowStatements.markEnqueued
import app.snapsync.data.receiving.RowStatements.pending
import app.snapsync.data.receiving.RowStatements.settledAmong
import app.snapsync.data.receiving.RowStatements.valid
import app.snapsync.data.receiving.db.DownloadStoreQueries
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.event.EventId
import app.snapsync.domain.receiving.ForeignPhotos
import app.snapsync.domain.receiving.StagedPath
import app.snapsync.domain.receiving.UnionPage
import app.snapsync.domain.receiving.UnionReadPlan

/** What the store plans of an event's union: its open foreign photos, and the transfers that fetch them. */
class ReceivingPlans(private val store: DownloadStore) {

    /** The union position [event] was last read to and what the others declared then — `null`s for none. */
    fun position(event: EventId): DownloadRead<StoredPosition> = store.read { q ->
        StoredPosition(
            q.selectUnionCursor(valid(event)).executeAsOneOrNull(),
            q.selectUnionOthersDeclared(valid(event)).executeAsOneOrNull()?.othersDeclared,
        )
    }

    /**
     * Plan [page], read for [event] as [plan] says, for the device [me]: record its open foreign photos and their
     * resources, tag every foreign photo — settled ones included — as the event's, store the position the read covered
     * when it moved off [stored] in the SAME transaction, prune after a whole read, and start the transfers of what is
     * not yet staged. One transaction for the plan, where a transaction per photo paid a durable commit each (a
     * 101-photo backlog cost ~11.5 s on an iPhone XS).
     */
    suspend fun plan(
        event: EventId,
        page: UnionPage,
        plan: UnionReadPlan.Reading,
        me: DeviceId,
        stored: StoredPosition,
    ): DownloadRead<Planned> =
        store.locked {
            when (val foreign = recorded(event, page, me, stored)) {
                is DownloadRead.Ok -> pruned(event, foreign.value, plan)
                is DownloadRead.Unavailable -> foreign
            }
        }

    /** [page]'s foreign photos as this store knows them, and [page] recorded, against one view. */
    private fun recorded(
        event: EventId,
        page: UnionPage,
        me: DeviceId,
        stored: StoredPosition,
    ): DownloadRead<ForeignPhotos> = store.read { q ->
        ForeignPhotos.of(page.photos, me, settledAmong(q, page.photos.map { it.ref })).also { foreign ->
            q.transaction { record(q, event, page, foreign, page.moved(stored.position, stored.othersDeclared)) }
        }
    }

    private suspend fun pruned(
        event: EventId,
        foreign: ForeignPhotos,
        plan: UnionReadPlan.Reading,
    ): DownloadRead<Planned> =
        when (val left = store.read { q -> LeftToFetch(stranded(q, event, foreign, plan), pending(q)) }) {
            is DownloadRead.Ok -> started(foreign.open.size, left.value)
            is DownloadRead.Unavailable -> left
        }

    /**
     * A whole read prunes (decision record `changes/incremental-union`, D7): [event]'s rows the union no longer lists
     * and this device has not received are dropped with their staged bytes — never settled, so a photo that comes back
     * is planned again — sparing every claimed import.
     */
    private fun stranded(
        q: DownloadStoreQueries,
        event: EventId,
        foreign: ForeignPhotos,
        plan: UnionReadPlan.Reading,
    ): List<StagedPath> = when (plan) {
        UnionReadPlan.Whole ->
            q.transactionWithResult { withdrawn(q, event, foreign.refs.toSet(), store.claims.refs) }
        is UnionReadPlan.Since -> emptyList()
    }

    private suspend fun started(planned: Int, left: LeftToFetch): DownloadRead<Planned> {
        store.staging.release(left.stranded)
        store.transfers.enqueue(left.pending)
        return store.read { q ->
            q.transaction { left.pending.forEach { markEnqueued(q, it.tag) } }
            Planned(planned, left.stranded.size, left.pending.size)
        }
    }

    /** Once a page is recorded: the files its prune [stranded], and the resources still [pending]. */
    private class LeftToFetch(val stranded: List<StagedPath>, val pending: List<PendingResource>)
}

/** What the store kept of an event's last union read: the position, and what the others declared at it. */
class StoredPosition(val position: Long?, val othersDeclared: Long?)

/** What a plan did: [planned] open photos recorded, [pruned] staged files freed, [pending] resources handed on. */
class Planned(val planned: Int, val pruned: Int, val pending: Int)
