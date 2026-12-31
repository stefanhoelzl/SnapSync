package app.snapsync.domain.upload

/**
 * The transfers being made whose rows are not recorded requested yet, by tag, and the ends told of them meanwhile — a
 * landing until its row is recorded, a failure until its row is returned.
 */
class UnrecordedEnds private constructor(private val making: Set<String>, private val ends: Map<String, TransferEnd>) {
    constructor() : this(emptySet(), emptyMap())

    /** The tags whose failure is held. */
    val failed: Set<String> get() = ends.filterValues { it == TransferEnd.FAILED }.keys

    /** The transfer tagged [tag] is about to be made: an end told from here on is held. */
    fun making(tag: String): UnrecordedEnds = UnrecordedEnds(making + tag, ends - tag)

    /** [tag]'s end as told to a row — or held here, when none is recorded for it. */
    fun rowOf(tag: String): UploadRowRecord = if (tag in making) UploadRowRecord.NOT_YET else UploadRowRecord.MADE

    /** The transfer tagged [tag] [ended]: held while its row is not recorded. */
    fun told(tag: String, ended: TransferEnd): UnrecordedEnds =
        if (tag in making) UnrecordedEnds(making, ends + (tag to ended)) else this

    /** The end held for [tag], or `null` for none. */
    fun of(tag: String): TransferEnd? = ends[tag]

    /** [tag]'s row is recorded: its landing is handed over, a failure stays for whoever returns its row. */
    fun recorded(tag: String): UnrecordedEnds =
        UnrecordedEnds(making - tag, if (ends[tag] == TransferEnd.LANDED) ends - tag else ends)

    /** The failures are handed over: none is held any longer. */
    fun handedOver(): UnrecordedEnds = UnrecordedEnds(making, ends - failed)
}

/** Whether a transfer's row has been recorded requested when its end is told. */
enum class UploadRowRecord { MADE, NOT_YET }

/** Who runs a session's transfers, and so whether one can outlive the app's process. */
enum class TransferLifetime {
    /** They end with the process: every end was told by the time the next one runs. */
    THE_PROCESS,

    /** The operating system runs them: an end may still be on its way. */
    THE_SYSTEM,
    ;

    companion object {
        fun of(endsWithTheProcess: Boolean): TransferLifetime = if (endsWithTheProcess) THE_PROCESS else THE_SYSTEM
    }
}

/** The requested uploads whose transfer is gone, by tag. */
class LostUploads private constructor(val tags: Set<String>) {
    companion object {
        /**
         * Of the [requested] tags: one whose transfer [failed] before its row was recorded, and one the session does
         * not hold among its [live] ones — `null` where that proves nothing.
         */
        fun of(requested: Set<String>, failed: Set<String>, live: Set<String>?): LostUploads =
            LostUploads(requested.filterTo(LinkedHashSet()) { it in failed || (live != null && it !in live) })
    }
}

/** How a session sends a plain resource. */
enum class PlainSend {
    /** From the library, as it reads it. */
    STREAMED,

    /** From a file staged first. */
    FROM_A_FILE,
    ;

    companion object {
        fun of(takesResources: Boolean): PlainSend = if (takesResources) STREAMED else FROM_A_FILE
    }
}
