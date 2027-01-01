package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.WorldEvent
import kotlin.test.Test

/**
 * **A silent push that says less than it should** (`os.pushCarrying`): one naming no event reads nothing, and one whose
 * announced position is none reads as a push that announced none — the handler released either way.
 */
class PushPayloadIntegrationTest {

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "A left event's wakes are ignored",
    )
    fun a_push_naming_no_event_reads_nothing_and_releases_its_handler() = behaviour {
        given { joinedEvent() }

        for (payload in listOf("""{"eventId":42}""", """{"eventId":"E1"}""", """{"aps":{"content-available":1}}""")) {
            whenever { os.pushCarrying(payload) }
            then {
                event<WorldEvent.CompletionReleased>()
                never<WorldEvent.BackendReceived> { it.operation == UNION_READ }
            }
        }
    }

    @Test
    @Verifies(
        spec = "delivery",
        requirement = "Only new photos are announced by a silent wake, and never only by it",
        scenario = "A wake brings new photos in the background",
    )
    fun a_push_whose_position_is_none_reads_what_is_new() = behaviour {
        val event = given { joinedEvent().also { fellowMember(DEV_F, "FA") } }

        for (seq in listOf("\"soon\"", "4.5", "1e6", "\"1000000\"")) {
            whenever { os.pushCarrying("""{"eventId":"$event","seq":$seq}""") }
            then {
                event<WorldEvent.BackendReceived> { it.operation == UNION_READ }
                event<WorldEvent.CompletionReleased>()
            }
        }
    }

    private companion object {
        const val UNION_READ = "eventFiles"
    }
}
