package app.snapsync.domain.store

/** Whether every record an older build kept elsewhere is in the database by now. */
enum class LegacyProgress {
    COMPLETE,

    /** Some source is still to be copied, so the tables are not authoritative yet. */
    PENDING,
    ;

    companion object {
        /** With [imported] recorded as copied, of all the [sources] there are. */
        fun of(sources: Collection<String>, imported: Set<String>): LegacyProgress =
            if (imported.containsAll(sources)) COMPLETE else PENDING
    }
}
