package app.snapsync.domain.sharing

/** The policy a read of the member's photos is judged by, as of what this device has received by then. */
sealed interface PolicyNow {
    class Judges(val policy: SelectionPolicy) : PolicyNow

    /** What was received cannot be read, and the policy needs it: nothing can be admitted. */
    data object CannotJudge : PolicyNow
}

/** Whether a walk of the library is answered from the last one. */
enum class WalkMemoVerdict {
    SERVE,
    WALK_AGAIN,
    ;

    companion object {
        /** For a walk [asked] now, when the last one was [held] — of the [sameLibrary], unchanged since, or not. */
        fun of(sameLibrary: Boolean, held: WalkBounds.Within, asked: WalkBounds.Within): WalkMemoVerdict =
            if (sameLibrary && held == asked) SERVE else WALK_AGAIN
    }
}
