package app.snapsync.data.sharing

import app.snapsync.data.gallery.GalleryTranslation.assetId
import app.snapsync.data.gallery.GalleryTranslation.mark
import app.snapsync.data.receiving.ReceivedPhotosRead
import app.snapsync.data.receiving.ReceivedRead
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.receiving.ReceivedMark
import app.snapsync.domain.sharing.AdmissionVerdict
import app.snapsync.domain.sharing.CandidateSet
import app.snapsync.domain.sharing.Copies
import app.snapsync.domain.sharing.PolicyNow
import app.snapsync.domain.sharing.SelectionPolicy
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.DbResult
import app.snapsync.ports.GalleryRead

private val log = Log("EchoSuppression")

/**
 * **What keeps a received photo from being shared back**, as [OwnPhotos] reads it: the photos this device received
 * ([received]) — by the library asset each import created, and by each one's mark, which still names a received photo
 * the library holds again under a new identity (a gallery's copy, a restore, a Photos duplicate; decision record
 * `changes/keep-received-copies-out`).
 *
 * A read is admitted by what was received **as of after it**: an import stores its handle before its photo can be seen,
 * so only a record read after the photos covers every one of them. Where a read holds no names (an iPhone's library),
 * the policy says which it needs ([SelectionPolicy.needingMark]) — only photos it would otherwise admit, and none while
 * nothing was received — and they come from the mark record ([marks]), the rest read in batches of resources and
 * recorded, so each photo's name is read once.
 */
class EchoSuppression(private val received: ReceivedPhotosRead, private val marks: AssetMarks) {

    /** What this device has received by now. */
    suspend fun received(): ReceivedRead = received.received()

    /**
     * [read] admitted by [contribution]'s policy as of what was received after it, with every name the policy needs —
     * nothing admitted when that record or those names cannot be read.
     */
    suspend fun admitted(contribution: Contribution, read: Candidates): AdmissionVerdict {
        val now = received.received()
        return when (val judging = contribution.judgedBy(now)) {
            is PolicyNow.Judges -> admittedBy(judging.policy, read, now)
            PolicyNow.CannotJudge -> AdmissionVerdict.NotReadable
        }
    }

    private suspend fun admittedBy(policy: SelectionPolicy, read: Candidates, now: ReceivedRead): AdmissionVerdict {
        val named = named(read, policy)
        return policy.admit(named).also { copiesKeptOut(named, now) }
    }

    /** [read]'s candidates with every name [policy] needs — not readable when a batch of names was not. */
    private suspend fun named(read: Candidates, policy: SelectionPolicy): CandidateSet {
        val needed = policy.needingMark(read.candidates)
        val recorded = recorded(needed)
        return when (val found = readNames(needed - recorded.keys, read.resources)) {
            is Names.Read -> read.candidates.marked(recorded + found.marks)
            Names.NotReadable -> CandidateSet.NotReadable
        }
    }

    /** What the mark record holds of [ids] — nothing when it cannot be read, so the names are read instead. */
    private suspend fun recorded(ids: Set<AssetId>): Map<AssetId, ReceivedMark> = when (val record = marks.of(ids)) {
        is DbResult.Ok -> record.value
        is DbResult.Failed -> emptyMap<AssetId, ReceivedMark>().also {
            log.w("the mark record could not be read — the names are read", "detail" of record.detail)
        }
    }

    /** The names of [ids], read batch by batch and each batch recorded, until one could not be read. */
    private suspend fun readNames(ids: Set<AssetId>, resources: AssetResources): Names =
        ids.chunked(NAME_BATCH).fold<_, Names>(Names.Read(emptyMap())) { names, batch ->
            when (names) {
                is Names.Read -> names.and(readBatch(batch.toSet(), resources))
                Names.NotReadable -> names
            }
        }

    private suspend fun readBatch(ids: Set<AssetId>, resources: AssetResources): Names =
        when (val read = resources.of(ids)) {
            is GalleryRead.Read -> Names.Read(read.value.associate { it.asset.id.assetId() to it.mark() })
                .also { record(it.marks) }
            GalleryRead.NotReadable -> Names.NotReadable
        }

    /** Record [names]; one that cannot be recorded is read again next time, at a resource read's cost only. */
    private suspend fun record(names: Map<AssetId, ReceivedMark>) = when (val written = marks.record(names)) {
        is DbResult.Ok -> Unit
        is DbResult.Failed ->
            log.w("the names read could not be recorded", "names" of names.size, "detail" of written.detail)
    }

    /** One line for a read that found copies of received photos: the assets the library holds them as. */
    private suspend fun copiesKeptOut(candidates: CandidateSet, now: ReceivedRead) = when (now) {
        is ReceivedRead.Ok -> copiesKeptOut(now.received.copiesAmong(candidates.assets))
        is ReceivedRead.Unavailable -> Unit
    }

    private suspend fun copiesKeptOut(copies: Copies) = when (copies) {
        Copies.None -> Unit
        is Copies.Found -> log.i(
            "kept copies of received photos out",
            "copies" of copies.assets.size,
            "assets" of copies.assets.map { "${it.key.value}=${it.value}" },
        )
    }

    /** The names a read was asked for. */
    private sealed interface Names {
        class Read(val marks: Map<AssetId, ReceivedMark>) : Names {
            fun and(next: Names): Names = when (next) {
                is Read -> Read(marks + next.marks)
                NotReadable -> next
            }
        }

        data object NotReadable : Names
    }

    private companion object {
        /** Names read per resource request: one batch's worth is recorded before the next is asked. */
        const val NAME_BATCH = 200
    }
}
