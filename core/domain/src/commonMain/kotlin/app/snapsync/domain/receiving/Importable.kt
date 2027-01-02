package app.snapsync.domain.receiving

import app.snapsync.domain.asset.CaptureDate
import app.snapsync.domain.sharing.PhotoAccess

/** A photo whose every resource is staged and whose import has left no marker yet. */
class Importable(val ref: AssetRef, val captured: CaptureDate)

/** Which photo an import pass takes next. */
sealed interface ImportCandidate {
    class Next(val photo: Importable) : ImportCandidate

    data object None : ImportCandidate

    companion object {
        /** The first of [importable] neither [attempted] in this pass nor [claimed] by an import running here. */
        fun of(importable: List<Importable>, attempted: Set<AssetRef>, claimed: Set<AssetRef>): ImportCandidate =
            importable.firstOrNull { it.ref !in attempted && it.ref !in claimed }?.let(::Next) ?: None
    }
}

/**
 * The refs a whole read of an event's union withdraws here: stored for the event and not yet received, and no longer
 * listed. One whose import runs here is spared — its transaction may still commit.
 */
class WithdrawnRefs private constructor(val refs: List<AssetRef>) {
    companion object {
        fun of(stored: List<AssetRef>, listed: Set<AssetRef>, claimed: Set<AssetRef>): WithdrawnRefs =
            WithdrawnRefs(stored.filter { it !in listed && it !in claimed })
    }
}

/** Whether an import of a photo runs in this process. */
enum class ImportHere {
    RUNNING,
    NOT_RUNNING,
    ;

    companion object {
        /** Of [ref], among the refs [claimed] here. */
        fun of(ref: AssetRef, claimed: Set<AssetRef>): ImportHere = if (ref in claimed) RUNNING else NOT_RUNNING
    }
}

/** What a failed import left of the staged bytes it was handed. */
enum class StagedBytesLeft {
    /** The library took them at ingest: there is nothing to import again. */
    CONSUMED,

    /** They are still staged: a later pass imports them. */
    LEFT,
    ;

    companion object {
        /** As the library reported whether it [consumed] them. */
        fun of(consumed: Boolean): StagedBytesLeft = if (consumed) CONSUMED else LEFT
    }
}

/** Whether anything planned still waits to be downloaded or imported. */
enum class StillWaiting {
    SOME,
    NONE,
    ;

    companion object {
        /** With [toDownload] resources and [toImport] photos on the way. */
        fun of(toDownload: Int, toImport: Int): StillWaiting = if (toDownload > 0 || toImport > 0) SOME else NONE
    }
}

/** Whether a membership's received photos are recorded as recognised. */
enum class RecognitionRecord {
    RECORDED,
    NOT_RECORDED,
    ;

    companion object {
        fun of(recorded: Boolean): RecognitionRecord = if (recorded) RECORDED else NOT_RECORDED
    }
}

/** Why a recognition pass is asked for outside a join. */
enum class RecognitionAsk {
    /** Before a drain imports, or once a grant became usable: unless a pass read this membership's library here. */
    BEFORE_IMPORTING,

    /** After a selection was published: unless one did, or the store still holds the membership recognised. */
    AFTER_SELECTION,
    ;

    /** The ask one pass answers for this and [other]: [BEFORE_IMPORTING] is due wherever [AFTER_SELECTION] is. */
    fun with(other: RecognitionAsk): RecognitionAsk = if (this == other) this else BEFORE_IMPORTING
}

/** Whether a recognition pass is due. */
enum class RecognitionNeed {
    DUE,
    NOT_DUE,
    ;

    companion object {
        /**
         * For [ask], when the grant gives [access]: never without one, never twice in a process ([ranHere]), and after
         * a selection only when the store does not hold the membership [recorded] as recognised.
         */
        fun of(
            access: PhotoAccess,
            ranHere: Boolean,
            ask: RecognitionAsk,
            recorded: RecognitionRecord,
        ): RecognitionNeed = when {
            access == PhotoAccess.NONE || ranHere -> NOT_DUE
            ask == RecognitionAsk.AFTER_SELECTION && recorded == RecognitionRecord.RECORDED -> NOT_DUE
            else -> DUE
        }
    }
}
