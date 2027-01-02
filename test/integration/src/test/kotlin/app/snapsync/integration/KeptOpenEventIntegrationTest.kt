package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.Acts
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.SettledEvent
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.Layer
import kotlin.test.Test

/**
 * An event created ahead of its range and kept open past its end, over the REAL composition (decision record
 * `changes/open-until-for-every-event`): the host chooses a week on the create form, the joined screen says until when
 * others can join before the event has even started, a guest joins days after the end and shares, and with everyone
 * done the event is not finished before the week is over.
 */
class KeptOpenEventIntegrationTest {

    @Test
    @Verifies(
        spec = "event-lifetime",
        requirement = "The open-until date holds deletion back and changes nothing else",
        scenario = "A party kept open before it starts",
    )
    fun a_party_kept_open_a_week_is_not_finished_before_the_week_is_over() = behaviour {
        // Created on 1 June for an evening the next day, others joining for a week after it ends.
        val event = given {
            val event = createdEvent(startsAt = PARTY_START, endsAt = PARTY_END, keepOpenDays = 7)
            step("joined", act = { confirmJoin() }, until = {
                screen<Layer.Joined> { it.joinableUntil != null } // said before the event starts
                settled { true }
            })
            event
        }

        // Two days after the end, a guest scans the invite, joins and shares the photo they took that evening.
        whenever {
            awayUntil(AFTER_THE_PARTY)
            publicBackend.foreignDevice(GUEST, listOf("GUEST-1"), final = true)
            os.foreground()
        }
        then {
            event<WorldEvent.UnionChanged> { it.asset == "GUEST-1" && it.gained }
            event<WorldEvent.DownloadStarted>()
            settled { true }
        }
        whenever {
            downloadSession.finish()
            publicBackend.foreignDeviceReceived(GUEST)
            os.foreground()
        }
        then {
            event<WorldEvent.LibraryAssetCreated> { it.asset == "imported-$GUEST-GUEST-1" }
            settled { it.of(event)?.finished == false } // everyone has everything, but the week is not over
        }

        // After the week, with everyone done, the event is finished.
        whenever {
            awayUntil(AFTER_THE_WEEK)
            os.foreground()
        }
        then { settled { it.of(event)?.finished == true } }
    }

    /** The member puts the phone away until [at]. */
    private suspend fun Acts.awayUntil(at: String) {
        os.background()
        advanceTo(at)
    }

    /** What the backend derives of [event] at this settle. */
    private fun WorldEvent.Settled.of(event: String): SettledEvent? = state.backendEvents?.get(event)

    private companion object {
        const val GUEST = "9e570000-0000-4000-8000-000000000002"

        // An evening the day after every test's clock starts on 1 June 12:00, so it is created ahead of its range.
        const val PARTY_START = "2026-06-02T18:00:00"
        const val PARTY_END = "2026-06-02T23:00:00"

        /** Two days after the end, inside the week the host chose. */
        const val AFTER_THE_PARTY = "2026-06-04T23:00:00Z"

        /** Past the week the host chose: open until 9 June 23:00. */
        const val AFTER_THE_WEEK = "2026-06-10T12:00:00Z"
    }
}
