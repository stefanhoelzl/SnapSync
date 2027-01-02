package app.snapsync.contracts

/**
 * **The operating system's side of the app's entry ports** — what a test plays to make the platform deliver
 * (`docs/control-channel.md`, "The control channel (`:test:rig`, `:test:control`)"). Each platform implements it over
 * its own adapters' deliveries: the iOS rig over the iOS adapters' `deliver…` methods, the JVM host over the entry
 * mocks' deliveries. The control channel's `os` service delivers through this interface, so a method of it means the
 * same delivery on every host.
 *
 * [done] is the operating system's completion block where the platform hands one over; it is released once.
 */
interface EntryDriver {
    /** The app became active. */
    fun foreground()

    /** The app is leaving the active state. */
    fun background()

    /** The push service issued this device [hex] as its token. */
    fun pushToken(hex: String)

    /** The push service could not issue a token. */
    fun pushTokenFailure(description: String)

    /**
     * A silent push naming [eventId] (or none) arrived — announcing the union position [announced] when given, as a
     * deployed backend's wake does. A mocked push service with no [announced] names its mock backend's last wake.
     */
    fun silentPush(eventId: String?, announced: Long?, done: () -> Unit)

    /** A silent push carrying exactly [payload] arrived. */
    fun pushCarrying(payload: Map<Any?, Any?>, done: () -> Unit)

    /** A running app was handed [url] as a Universal Link. */
    fun continueLink(url: String)

    /** The operating system launched the scheduled background task [identifier]. */
    fun backgroundTask(identifier: String, done: () -> Unit)

    /** The operating system relaunched the app for the background transfer session [identifier]'s events. */
    fun backgroundTransfers(identifier: String, done: () -> Unit)
}
