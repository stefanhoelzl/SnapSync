package app.snapsync.domain.trust

/** Whether a refresh may publish what it found: only the one that began last. */
enum class RefreshStanding {
    LATEST,

    /** A later refresh began meanwhile, and publishes its own. */
    OUTDATED,
    ;

    companion object {
        /** Of the refresh numbered [refresh], when [latest] is the number of the last one that began. */
        fun of(refresh: Long, latest: Long): RefreshStanding = if (refresh == latest) LATEST else OUTDATED
    }
}

/** How a caller that asked for a refresh, and now holds the lock, gets one. */
enum class RefreshShare {
    /**
     * One began after it asked, and read the store after whatever its caller cleared: that one's outcome is its own.
     */
    JOINS,

    /** None did: it runs one. */
    RUNS,
    ;

    companion object {
        /** With [begun] refreshes begun by now, of which [asked] had when the caller asked. */
        fun of(begun: Long, asked: Long): RefreshShare = if (begun > asked) JOINS else RUNS
    }
}
