package app.snapsync.ports

/**
 * What the operating system says about the device's power and background allowance — one answer of
 * [DeviceConditions.read]. Each field is a [Reading]: a platform answers [Reading.Unsupported] for what it has no notion
 * of, so neither adapter invents a value.
 */
data class ConditionsReading(
    /** Low Power Mode on iOS, Battery Saver on Android. */
    val powerSaving: Reading<Boolean>,
    /** iOS only. */
    val backgroundRefresh: Reading<RefreshStatus>,
    /** Android only. */
    val standbyBucket: Reading<AppStandby>,
    /** Android only: whether the user exempted this app from battery optimisation. */
    val batteryOptimizationExempt: Reading<Boolean>,
    /** 0–100. */
    val batteryPercent: Reading<Int>,
    val charging: Reading<ChargingState>,
    val thermal: Reading<ThermalState>,
)

/** One fact of the device, as the platform answered it. */
sealed interface Reading<out T> {
    data class Known<out T>(val value: T) : Reading<T>

    /** There is no value, and why. */
    sealed interface Unread : Reading<Nothing>

    /** The platform, or this process, has no notion of it. */
    data object Unsupported : Unread

    /** The read failed, and why. */
    data class Failed(val reason: String) : Unread
}

/** iOS's per-app Background App Refresh. */
enum class RefreshStatus {
    AVAILABLE,

    /** The user switched it off, for this app or for every app. */
    DENIED,

    /** Not the user's to change: a device-management profile, or parental controls. */
    RESTRICTED,
}

/** Android's app standby bucket — how often the system lets this app run jobs and alarms. */
enum class AppStandby { ACTIVE, WORKING_SET, FREQUENT, RARE, RESTRICTED }

/** Whether the device is on external power. */
enum class ChargingState {
    CHARGING,
    FULL,

    /** On power but not charging — Android's own state (a weak charger, or a battery held below full). */
    NOT_CHARGING,
    UNPLUGGED,
}

/**
 * How hot the device is, on iOS's four-step scale. Android's finer thermal statuses map onto it (none/light → nominal,
 * moderate → fair, severe → serious, critical/emergency/shutdown → critical).
 */
enum class ThermalState { NOMINAL, FAIR, SERIOUS, CRITICAL }
