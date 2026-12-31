package app.snapsync.domain.program

/** Whether something told once — once per process, or once per change — is met for the first time. */
enum class Occurrence {
    FIRST,
    AGAIN,
    ;

    companion object {
        fun of(seenBefore: Boolean): Occurrence = if (seenBefore) AGAIN else FIRST
    }
}
