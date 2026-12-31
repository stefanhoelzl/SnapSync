package app.snapsync.domain.membership

import app.snapsync.domain.service.FailureCause

// What a member's request of the membership came to, as they are told it — each use case's outcome carries its answer.

/**
 * What a confirmed join came to, as the screen tells it: each refusal the member can act on differently is its own —
 * an event that is over is not a failure a retry heals.
 */
sealed interface JoinCommit {
    /** Joined — or joined already. */
    data object Committed : JoinCommit

    /** The event admits nobody any more. */
    data object EventOver : JoinCommit

    /** Not joined, for [cause]; a retry may. */
    data class Failed(val cause: FailureCause) : JoinCommit

    /** The server accepted no credential of this device's. */
    data object Unverified : JoinCommit

    /** The invite's key does not open the event. */
    data object WrongLink : JoinCommit
}

/** What a settings change came to. */
enum class SettingsAnswer {
    Saved,

    /** Nothing changed: it could not be saved. */
    SaveFailed,

    /** Nothing changed: the settings were for a membership no longer held. */
    NotCurrent,

    /** Nothing changed: the range breaks the share-range rule — no screen can produce one. */
    Refused,
}

/** What a rename came to. */
sealed interface RenameAnswer {
    data object Renamed : RenameAnswer

    /** The name is none the server takes. */
    data object InvalidName : RenameAnswer

    /** Nothing changed, for [cause]. */
    data class Failed(val cause: FailureCause) : RenameAnswer

    /** The server answered that the event's photos were deleted: the event is over. */
    data object EventOver : RenameAnswer
}

/** What a reopened invite of the joined event did to its lost key. */
enum class RestoreAnswer {
    /** The key was lost, and the invite gave it back. */
    Restored,

    /** Nothing was lost, or the invite carried another key: nothing changed. */
    NothingChanged,

    /** The key could not be kept. */
    Failed,
}
