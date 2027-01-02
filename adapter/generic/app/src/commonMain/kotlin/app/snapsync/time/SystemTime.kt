package app.snapsync.time

import app.snapsync.ports.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext

/** The production [Clock]: the device's system clock and its current default zone. */
object SystemClock : Clock {
    override fun now(): kotlin.time.Instant = kotlin.time.Clock.System.now()
    override fun timeZone(): TimeZone = TimeZoneContext.System.currentTimeZone()
}
