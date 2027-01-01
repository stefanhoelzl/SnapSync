package app.snapsync.device

import app.snapsync.platform.PlatformCalls
import app.snapsync.ports.ConditionsReading
import app.snapsync.ports.DeviceConditions
import app.snapsync.ports.Reading
import app.snapsync.ports.ThermalState
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoThermalState
import platform.Foundation.isLowPowerModeEnabled
import platform.Foundation.thermalState

/**
 * The iOS [DeviceConditions] any process may read: Low Power Mode and the thermal state, from `NSProcessInfo`. The
 * upload extension's own — Background App Refresh and the battery are `UIApplication`'s and `UIDevice`'s, which an app
 * extension may not link — and what the app's `IosDeviceConditions` adds those to.
 *
 * What this process cannot read answers `Reading.Unsupported`, as a fact the platform has no notion of does: the delivery
 * context leaves it out either way (`ConditionFacts`), and the same device's app requests carry it. Android's standby
 * bucket and battery-optimisation exemption have no iOS counterpart at all.
 */
class IosProcessConditions : DeviceConditions {
    override suspend fun read(): ConditionsReading {
        val process = NSProcessInfo.processInfo
        return ConditionsReading(
            powerSaving = fact { process.isLowPowerModeEnabled() },
            backgroundRefresh = Reading.Unsupported,
            standbyBucket = Reading.Unsupported,
            batteryOptimizationExempt = Reading.Unsupported,
            batteryPercent = Reading.Unsupported,
            charging = Reading.Unsupported,
            thermal = fact { thermalOf(process.thermalState) },
        )
    }
}

private fun <T> fact(read: () -> T): Reading<T> =
    PlatformCalls.attempt {
        Reading.Known(read())
    }.getOrElse { Reading.Failed(it.message ?: it::class.simpleName.orEmpty()) }

// Every case the SDK declares. A table rather than `when`: the metadata compile sees it as an `expect` enum and demands
// an `else`, which each target's compile then rejects as redundant — and a case Apple adds later misses the table and
// is reported as failed rather than guessed.
private val THERMAL = mapOf(
    NSProcessInfoThermalState.NSProcessInfoThermalStateNominal to ThermalState.NOMINAL,
    NSProcessInfoThermalState.NSProcessInfoThermalStateFair to ThermalState.FAIR,
    NSProcessInfoThermalState.NSProcessInfoThermalStateSerious to ThermalState.SERIOUS,
    NSProcessInfoThermalState.NSProcessInfoThermalStateCritical to ThermalState.CRITICAL,
)

private fun thermalOf(state: NSProcessInfoThermalState): ThermalState =
    THERMAL[state] ?: error("an unknown thermal state: $state")
