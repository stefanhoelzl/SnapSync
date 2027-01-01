package app.snapsync.mock

import app.snapsync.ports.Clock
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

/** A [Clock] stopped at [now], in [zone] — the time port's double. */
fun fixedClock(now: Instant, zone: TimeZone = TimeZone.UTC): Clock = object : Clock {
    override fun now(): Instant = now
    override fun timeZone(): TimeZone = zone
}
