package app.snapsync.domain.upload

/** Whether a recorded walk added rows needing a job. */
enum class RowsAdded {
    SOME,
    NONE,
    ;

    companion object {
        /** What recording the [fresh] resources of a walk added. */
        fun of(fresh: List<FoundResource>): RowsAdded = if (fresh.isEmpty()) NONE else SOME
    }
}

/**
 * Whether a wake tops up a second time: only for the rows its own walk just added. The first top-up already tried
 * every row known before it.
 */
enum class SecondTopUp {
    DUE,
    NOT_DUE,
    ;

    companion object {
        /** After a walk that added [rows] — `null` when the wake walked nothing. */
        fun of(rows: RowsAdded?): SecondTopUp = if (rows == RowsAdded.SOME) DUE else NOT_DUE
    }
}
