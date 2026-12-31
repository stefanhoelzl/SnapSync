package app.snapsync.domain.sharing

import app.snapsync.domain.asset.AssetFacts
import app.snapsync.domain.asset.AssetId
import app.snapsync.domain.receiving.ReceivedMark
import app.snapsync.domain.time.Timestamp
import kotlin.jvm.JvmInline

/** The photo grant, as the selection speaks it. [NONE] is refused or not yet decided: there is nothing to read. */
enum class PhotoAccess { FULL, LIMITED, NONE }

/**
 * What may be read for a member's photos right now — decided before anything is read, so a read can only be the one
 * the grant allows.
 *
 * Under a full grant the library is walked. Under a partial grant the hand-picked selection IS the gallery, read from
 * the snapshot the app already holds — never a walk; and until that snapshot has been read there is no answer at all:
 * an unread selection is not an empty one (an empty one would withdraw every photo). The plan to read a selection
 * carries the selection it reads, [S] — whatever the reader holds it as — so no reader can plan a selection it has not
 * got.
 */
sealed interface ReadPlan<out S> {
    /**
     * Whether a membership of [direction] needs the album denylist for this plan: only when the library itself is
     * walked for photos it shares. A selection is not judged by it, and under no grant or an undecided one the album
     * structure must not be touched (on iOS a fetch there raises the permission dialog).
     */
    fun denylist(direction: Direction): AlbumDenylistNeed

    data object Walk : ReadPlan<Nothing> {
        override fun denylist(direction: Direction): AlbumDenylistNeed = AlbumDenylistNeed.of(direction)
    }

    class Snapshot<out S>(val selection: S) : ReadPlan<S> {
        override fun denylist(direction: Direction): AlbumDenylistNeed = AlbumDenylistNeed.NOT_NEEDED
    }

    data object NotReadable : ReadPlan<Nothing> {
        override fun denylist(direction: Direction): AlbumDenylistNeed = AlbumDenylistNeed.NOT_NEEDED
    }

    companion object {
        /** The read [access] allows, with the [selection] as last read — `null` while none has been. */
        fun <S : Any> of(access: PhotoAccess, selection: S?): ReadPlan<S> = when (access) {
            PhotoAccess.FULL -> Walk
            PhotoAccess.LIMITED -> when (selection) {
                null -> NotReadable
                else -> Snapshot(selection)
            }
            PhotoAccess.NONE -> NotReadable
        }
    }
}

/** Whether a read of the member's photos must know which are in a denylisted album ([ReadPlan.denylist]). */
enum class AlbumDenylistNeed {
    NEEDED,
    NOT_NEEDED,
    ;

    companion object {
        /** For a walk of the library: only a membership that shares judges what it finds. */
        internal fun of(direction: Direction): AlbumDenylistNeed = if (direction.includesUpload) NEEDED else NOT_NEEDED
    }
}

/** A read's candidates, before admission — as the [ReadPlan] produced them, with the moment the read began. */
sealed interface CandidateSet {
    /** The photos read — none for a read that read nothing. */
    val assets: List<AssetFacts>

    /** The library, walked within the policy's capture dates. */
    class Walked(override val assets: List<AssetFacts>, val takenAt: Timestamp) : CandidateSet {
        override fun marked(
            marks: Map<AssetId, ReceivedMark>,
        ): CandidateSet = Walked(assets.map { it.marked(marks) }, takenAt)
    }

    /** The member's hand-picked selection. */
    class Selected(override val assets: List<AssetFacts>, val takenAt: Timestamp) : CandidateSet {
        override fun marked(
            marks: Map<AssetId, ReceivedMark>,
        ): CandidateSet = Selected(assets.map { it.marked(marks) }, takenAt)
    }

    /**
     * Nothing was read, and none needed to be: the membership shares nothing, so whatever the grant, the read is the
     * whole of what it shares from — none of its photos — and admits a counted empty set.
     */
    class NothingShared(val takenAt: Timestamp) : CandidateSet {
        override val assets: List<AssetFacts> get() = emptyList()

        override fun marked(marks: Map<AssetId, ReceivedMark>): CandidateSet = this
    }

    /** Nothing could be read; no admitted set can be stated. */
    data object NotReadable : CandidateSet {
        override val assets: List<AssetFacts> get() = emptyList()

        override fun marked(marks: Map<AssetId, ReceivedMark>): CandidateSet = this
    }

    /** These candidates with the [marks] a read of their names found; every other candidate as it was. */
    fun marked(marks: Map<AssetId, ReceivedMark>): CandidateSet
}

/** Where a [Discovery]'s photos came from. */
enum class DiscoverySource { LIBRARY, SELECTION, NOTHING_SHARED }

/** [SelectionPolicy.admit]'s answer. */
sealed interface AdmissionVerdict {
    class Discovered(val discovery: Discovery) : AdmissionVerdict

    /** No admitted set can be stated — never the same as an empty one, which settles the status screen. */
    data object NotReadable : AdmissionVerdict
}

/**
 * One read of the member's photos, admitted.
 *
 * It exists only for a read that saw the whole of what this member shares from — the library walked under a full
 * grant, or the read selection under a partial one — so a photo inside the range that it does not hold has left, and
 * its rows may go. A read that could not be made produces no discovery at all.
 */
class Discovery internal constructor(
    val admitted: List<AdmittedAsset>,
    /** When the read began: everything captured before then that it does not hold was not there to be shared. */
    val takenAt: Timestamp,
    val source: DiscoverySource,
    /** How many candidates the read offered before admission. */
    val considered: Int,
)

// The selection's evidence (`docs/patterns.md`, "Evidence types"): a step that needs the policy to have admitted a
// photo requires its evidence, and each has one mint, its constructor's opt-in pinned to that site (`OptInPinsTest`).
// Never stored, never serialized, never a data class.

@RequiresOptIn("Only SelectionPolicy.admit admits an asset.", level = RequiresOptIn.Level.ERROR)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CONSTRUCTOR)
annotation class MintsAdmittedAsset

@RequiresOptIn("Only SelectionPolicy.admitRecorded admits a ledger row.", level = RequiresOptIn.Level.ERROR)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CONSTRUCTOR)
annotation class MintsAdmittedRow

/** An asset the policy admitted, with the facts it was admitted on. */
class AdmittedAsset @MintsAdmittedAsset constructor(val facts: AssetFacts)

/** A ledger row's asset the policy admitted. */
@JvmInline
value class AdmittedRow @MintsAdmittedRow constructor(val assetId: AssetId)
