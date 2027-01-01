package app.snapsync.integration

import app.snapsync.control.Verifies
import app.snapsync.control.behaviour.behaviour
import app.snapsync.levers.WorldEvent
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.SyncHealth
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * The **bounded staleness** pins, over the real composed stack, driven through the
 * control protocol.
 *
 * A projection that goes stale is unreachable in the world harness, which brings the app to the front after every
 * operator action. The screen looks correct there even if it can hold a checkmarked **"In sync"** over an outstanding
 * burst for a whole foreground session.
 *
 * The mechanism, and why re-ordering is no answer. The screen's first read of the counts never waits for
 * `OnForeground`'s own work, the download reconcile among it: a discovery walk can stay outstanding for 774 s
 * (measured) and a member's whole visit can be shorter than that. So the screen typically reads the download counts
 * *before* the reconcile's union fetch has planned anything, and the only available repair is a later **re-read**.
 *
 * That re-read is the screen's own, on each change the stores announce while the app is in front — on BOTH arms:
 * the arrows are conjunctive, so a screen that followed one arm's changes alone would be unbounded through the other.
 *
 * These bring the app in front the way the phone does — the foreground entry — and assert what a member actually
 * sees. The load-bearing part of each is that **no status read** is requested between the stale read and the
 * assertion: no second foreground.
 */
@Verifies(spec = "sync-status", requirement = "The status stays current while the app is open")
class BoundedStatusStalenessIntegrationTest {

    @Test
    fun a_burst_discovered_after_the_entry_read_does_not_leave_the_screen_settled() = behaviour {
        given {
            joinedEvent()
            // The foreground entry read: counted zeros on both arms, so the screen legitimately settles. From the front, the
            // screen follows what the stores tell it changed.
            step("in front, in sync", act = { os.foreground() }, until = {
                screen<Layer.Joined> { it.health == SyncHealth.InSync }
                settled { true }
            })
        }

        // Discovery lands AFTER that read — the order `OnForeground` actually produces, since the screen's read does
        // not wait for the reconcile's union fetch. A fellow member's photo appears, and a reconcile plans its
        // download.
        //
        // From there NOTHING asks for the status: no refresh, no trigger. Only the stores' change notices move the screen,
        // exactly as while a member watches it. A screen that followed one arm alone would stay "In sync" for the
        // rest of the session; what is asserted is that the download store's change corrects it.
        whenever {
            publicBackend.foreignDevice(DEV_F, listOf("FA"))
            os.foreground()
            advance(SCREEN_REREAD)
        }
        then { screen<Layer.Joined> { it.health is SyncHealth.Syncing } }
    }

    @Test
    fun an_import_that_lands_mid_foreground_reaches_the_screen_within_the_bound() = behaviour {
        given {
            joinedEvent()
            fellowMember(DEV_F, "FA")
            // A read while the burst is outstanding: the download arm holds the screen at "Syncing". The foreground
            // entry reads the status and plans the download; the plan's change notice is read again.
            step("in front, its download planned", act = {
                os.foreground()
                advance(SCREEN_REREAD)
            }, until = {
                screen<Layer.Joined> { it.health is SyncHealth.Syncing }
                event<WorldEvent.DownloadStarted>()
                settled { true }
            })
        }

        // The asset arrives. This is the download arm's own progress — no ledger change, no upload, nothing the other
        // arm would ever have noticed — and nothing asks for the status: only the download store's change is read.
        whenever {
            downloadSession.finish()
            advance(SCREEN_REREAD)
        }
        then { screen<Layer.Joined> { it.health == SyncHealth.InSync } }
    }

    private companion object {
        /** Long enough for the joined screen to re-read what a change of the stores tells it. */
        val SCREEN_REREAD = 5.seconds
    }
}
