package app.snapsync.data

import app.snapsync.data.Parsed.Companion.parsed
import app.snapsync.data.store.Stored
import app.snapsync.data.store.StoredDate
import app.snapsync.domain.event.EventName
import app.snapsync.domain.event.EventNameVerdict
import app.snapsync.domain.time.Timestamp
import app.snapsync.format.TimestampText

/**
 * A value read from outside the core — a stored row, a server's reply — as the domain takes it, or why the domain
 * refuses it. Nothing refused is guessed around: the caller answers "could not read".
 */
internal sealed interface Parsed<out T> {
    class Ok<T>(val value: T) : Parsed<T>

    class Refused(val detail: String) : Parsed<Nothing>

    companion object {
        /** The id [stored] holds, or that its [column] spells none. */
        internal fun <T : Any> parsed(stored: Stored<T>, column: String): Parsed<T> = when (stored) {
            is Stored.Valid -> Parsed.Ok(stored.value)
            Stored.Empty -> Parsed.Refused("its $column is empty")
        }

        /** The date [stored] holds, or that its [column] spells none. */
        internal fun <T : Any> dated(stored: StoredDate<T>, column: String): Parsed<T> = when (stored) {
            is StoredDate.Read -> Parsed.Ok(stored.value)
            is StoredDate.Unreadable -> Parsed.Refused("its $column is no instant")
        }

        /** The date [stored] holds, none for a row without one, or that its [column] spells none. */
        internal fun <T : Any> datedIfAny(stored: StoredDate<T>?, column: String): Parsed<T?> = when (stored) {
            null -> Parsed.Ok(null)
            is StoredDate -> dated(stored, column)
        }

        /** The ids [stored] hold, or that one of its [column]s spells none. */
        internal fun <T : Any> parsedAll(stored: Collection<Stored<T>>, column: String): Parsed<List<T>> =
            stored.fold<Stored<T>, Parsed<List<T>>>(Parsed.Ok(emptyList())) { ids, next -> ids.with(next, column) }

        private fun <T : Any> Parsed<List<T>>.with(next: Stored<T>, column: String): Parsed<List<T>> =
            when (val read = both(this, parsed(next, column))) {
                is Parsed.Ok -> Parsed.Ok(read.value.first + read.value.second)
                is Parsed.Refused -> read
            }

        /** [first] and [second] together, or the first refusal of the two. */
        internal fun <A, B> both(first: Parsed<A>, second: Parsed<B>): Parsed<Pair<A, B>> = when (first) {
            is Parsed.Ok -> paired(first.value, second)
            is Parsed.Refused -> first
        }

        private fun <A, B> paired(first: A, second: Parsed<B>): Parsed<Pair<A, B>> = when (second) {
            is Parsed.Ok -> Parsed.Ok(first to second.value)
            is Parsed.Refused -> second
        }

        /** [text] as an event's name, or why it is none. */
        internal fun eventName(text: String): Parsed<EventName> = when (val name = EventName.of(text)) {
            is EventNameVerdict.Ok -> Parsed.Ok(name.name)
            EventNameVerdict.Blank, EventNameVerdict.TooLong -> Parsed.Refused("its name is $name")
        }

        /** [text] as an instant, or why it is none. */
        internal fun instant(text: String): Parsed<Timestamp> =
            TimestampText.parse(text)?.let { Parsed.Ok(it) } ?: Parsed.Refused("$text is no instant")
    }
}
