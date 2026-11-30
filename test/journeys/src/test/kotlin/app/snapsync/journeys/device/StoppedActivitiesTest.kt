package app.snapsync.journeys.device

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What `dumpsys activity activities` says of an app's screens (API 36, measured 2026-11-30). */
class StoppedActivitiesTest {
    private val app = "app.snapsync"

    @Test
    fun `a screen in front is not stopped though the launcher behind it is`() =
        assertFalse(StoppedActivities.all(record(app, "RESUMED") + record(LAUNCHER, "STOPPED"), app))

    @Test
    fun `a screen still pausing after Home is not stopped`() =
        assertFalse(StoppedActivities.all(record(LAUNCHER, "RESUMED") + record(app, "PAUSED"), app))

    @Test
    fun `a stopped screen is stopped though the launcher is in front`() =
        assertTrue(StoppedActivities.all(record(LAUNCHER, "RESUMED") + record(app, "STOPPED"), app))

    @Test
    fun `every screen of the app must have stopped`() =
        assertFalse(StoppedActivities.all(record(app, "STOPPED") + record(app, "STOPPING"), app))

    @Test
    fun `an app with no screen has none that stopped`() =
        assertFalse(StoppedActivities.all(record(LAUNCHER, "STOPPED"), app))

    @Test
    fun `an app whose name this one's begins is another app`() =
        assertFalse(StoppedActivities.all(record("$app.other", "STOPPED"), app))

    @Test
    fun `a record with no state does not take the next one's`() =
        assertFalse(StoppedActivities.all(heading(app) + record(LAUNCHER, "STOPPED"), app))

    private fun record(owner: String, state: String) =
        heading(owner) + "      state=$state delayedResume=false finishing=false\n"

    /** One record's first lines, as the dump prints them: the last paused activity names the app as well. */
    private fun heading(owner: String) =
        "  * Task{40f133b #8 type=standard A=10216:$owner U=0 visible=false mode=fullscreen sz=1}\n" +
            "    mLastPausedActivity: ActivityRecord{110212111 u0 $owner/.android.MainActivity t8}\n" +
            "    * Hist  #0: ActivityRecord{110212111 u0 $owner/.android.MainActivity t8}\n" +
            "      packageName=$owner processName=$owner\n"

    private companion object {
        const val LAUNCHER = "com.google.android.apps.nexuslauncher"
    }
}
