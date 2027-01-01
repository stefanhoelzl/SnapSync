package app.snapsync.device

import app.snapsync.platform.PlatformCalls
import app.snapsync.ports.ChargingState
import app.snapsync.ports.ConditionsReading
import app.snapsync.ports.DeviceConditions
import app.snapsync.ports.Reading
import app.snapsync.ports.RefreshStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundRefreshStatus
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryState
import kotlin.math.roundToInt

/**
 * The iOS [DeviceConditions] of the app process: what any process reads ([IosProcessConditions] — Low Power Mode and
 * the thermal state, from `NSProcessInfo`), and over it the battery from `UIDevice` and Background App Refresh from
 * `UIApplication`. App-only, because those two are UIKit, which an app extension may not link.
 *
 * Android's standby bucket and battery-optimisation exemption have no iOS counterpart and answer unsupported.
 *
 * THE BATTERY. `UIDevice` reports the battery only while `batteryMonitoringEnabled` is on, and that switch is the whole
 * app's: so the read turns it on, reads, and puts it back as it found it, in one hop onto the main thread (where
 * `UIDevice` and `UIApplication` must be read), so no other main-thread code can see it switched. A device that cannot
 * say — the simulator, which has no battery — answers level `-1` and state unknown, read here as failed rather than as
 * a level of zero.
 */
class IosDeviceConditions : DeviceConditions {
    private val process = IosProcessConditions()

    override suspend fun read(): ConditionsReading {
        val main = withContext(Dispatchers.Main) { MainThreadFacts.read() }
        return process.read().copy(
            backgroundRefresh = main.backgroundRefresh,
            batteryPercent = main.batteryPercent,
            charging = main.charging,
        )
    }
}

/** What only the main thread may read: Background App Refresh and the battery. */
private class MainThreadFacts(
    val backgroundRefresh: Reading<RefreshStatus>,
    val batteryPercent: Reading<Int>,
    val charging: Reading<ChargingState>,
) {
    companion object {
        fun read(): MainThreadFacts {
            val device = UIDevice.currentDevice
            val wasMonitoring = device.batteryMonitoringEnabled
            device.batteryMonitoringEnabled = true
            try {
                return MainThreadFacts(
                    backgroundRefresh = fact { refreshOf(UIApplication.sharedApplication.backgroundRefreshStatus) },
                    batteryPercent = levelOf(device.batteryLevel),
                    charging = chargingOf(device.batteryState),
                )
            } finally {
                device.batteryMonitoringEnabled = wasMonitoring
            }
        }
    }
}

private fun <T> fact(read: () -> T): Reading<T> =
    PlatformCalls.attempt {
        Reading.Known(
            read(),
        )
    }.getOrElse { Reading.Failed(it.message ?: it::class.simpleName.orEmpty()) }

// Each table names every case the SDK declares. Tables rather than `when`: the metadata compile sees these as `expect`
// enums and demands an `else`, which each target's compile then rejects as redundant — and a case Apple adds later
// misses the table and is reported as failed rather than guessed.

private val REFRESH = mapOf(
    UIBackgroundRefreshStatus.UIBackgroundRefreshStatusAvailable to RefreshStatus.AVAILABLE,
    UIBackgroundRefreshStatus.UIBackgroundRefreshStatusDenied to RefreshStatus.DENIED,
    UIBackgroundRefreshStatus.UIBackgroundRefreshStatusRestricted to RefreshStatus.RESTRICTED,
)

private val CHARGING = mapOf(
    UIDeviceBatteryState.UIDeviceBatteryStateCharging to ChargingState.CHARGING,
    UIDeviceBatteryState.UIDeviceBatteryStateFull to ChargingState.FULL,
    UIDeviceBatteryState.UIDeviceBatteryStateUnplugged to ChargingState.UNPLUGGED,
)

private fun refreshOf(status: UIBackgroundRefreshStatus): RefreshStatus =
    REFRESH[status] ?: error("an unknown background refresh status: $status")

private fun levelOf(level: Float): Reading<Int> =
    if (level < 0f) Reading.Failed("the battery level is unknown") else Reading.Known((level * 100).roundToInt())

// `UIDeviceBatteryStateUnknown` is the one declared case missing from the table: a device that cannot say.
private fun chargingOf(state: UIDeviceBatteryState): Reading<ChargingState> =
    CHARGING[state]?.let { Reading.Known(it) } ?: Reading.Failed("the battery state is unknown ($state)")
