package app.snapsync.journeys.device

/**
 * Whether one app's screens have stopped, read from `dumpsys activity activities`: each `* Hist #n: ActivityRecord{…}`
 * of the app, and the `state=` of that record — never of the next one, which may be the launcher's. Home answers while
 * the app's screen is still pausing. A task removed then loses its process only if the screen stops and is destroyed
 * before the system's destroy timeout; otherwise it was seen to stay, cached, past the 10 s a swipe is allowed.
 */
object StoppedActivities {
    private val RECORD = Regex("""\* Hist\s+#\d+: ActivityRecord\{\S+ \S+ ([^/\s]+)/""")
    private val STATE = Regex("""^\s*state=(\w+)""")

    /** Whether [app] has a screen and every one of them is stopped. */
    fun all(dump: String, app: String): Boolean {
        val states = states(dump, app)
        return states.isNotEmpty() && states.all { it == "STOPPED" }
    }

    /** The state of each of [app]'s records, in the order the system lists them. */
    private fun states(dump: String, app: String): List<String> {
        var owner: String? = null
        return dump.lines().mapNotNull { line ->
            RECORD.find(line)?.let { owner = it.groupValues[1] }
            STATE.find(line)?.groupValues?.get(1)?.takeIf { owner == app }?.also { owner = null }
        }
    }
}
