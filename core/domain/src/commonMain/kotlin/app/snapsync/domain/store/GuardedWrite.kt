package app.snapsync.domain.store

/**
 * Whether a write that names the state it was decided for found it: a row that moved on meanwhile is left alone, so
 * what follows a landed write must not follow a missed one.
 */
enum class GuardedWrite {
    LANDED,

    /** No row was in that state any more, or none was there at all. */
    MISSED,
    ;

    companion object {
        /** A write that changed [changedRows] rows. */
        fun of(changedRows: Long): GuardedWrite = if (changedRows > 0) LANDED else MISSED
    }
}
