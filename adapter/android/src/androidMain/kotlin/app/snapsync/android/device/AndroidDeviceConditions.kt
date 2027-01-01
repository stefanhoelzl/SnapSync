package app.snapsync.android.device

import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import app.snapsync.platform.PlatformCalls
import app.snapsync.ports.AppStandby
import app.snapsync.ports.ChargingState
import app.snapsync.ports.ConditionsReading
import app.snapsync.ports.DeviceConditions
import app.snapsync.ports.Reading
import app.snapsync.ports.ThermalState

/**
 * The Android [DeviceConditions]: Battery Saver, the battery-optimisation exemption and
 * the thermal status from `PowerManager`, this app's standby bucket from `UsageStatsManager`, and the battery from
 * `BatteryManager`'s properties. None of them needs a permission — each answers about this app or the device it runs
 * on — and every one is a plain read on any thread.
 *
 * iOS's Background App Refresh has no Android counterpart and answers unsupported; the standby bucket and the exemption
 * are what decide how often Android lets this app work in the background.
 */
class AndroidDeviceConditions(context: Context) : DeviceConditions {
    private val app = context.applicationContext
    private val power: PowerManager = app.getSystemService(PowerManager::class.java)
    private val usage: UsageStatsManager = app.getSystemService(UsageStatsManager::class.java)
    private val battery: BatteryManager = app.getSystemService(BatteryManager::class.java)

    override suspend fun read(): ConditionsReading = ConditionsReading(
        powerSaving = fact { Reading.Known(power.isPowerSaveMode) },
        backgroundRefresh = Reading.Unsupported,
        standbyBucket = fact { bucketOf(usage.appStandbyBucket) },
        batteryOptimizationExempt = fact { Reading.Known(power.isIgnoringBatteryOptimizations(app.packageName)) },
        batteryPercent = fact { percentOf(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)) },
        charging = fact { chargingOf(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)) },
        thermal = fact { thermalOf(power.currentThermalStatus) },
    )
}

private fun <T> fact(read: () -> Reading<T>): Reading<T> =
    PlatformCalls.attempt { read() }.getOrElse { Reading.Failed(it.message ?: it::class.java.simpleName) }

private fun bucketOf(bucket: Int): Reading<AppStandby> = when (bucket) {
    UsageStatsManager.STANDBY_BUCKET_ACTIVE -> Reading.Known(AppStandby.ACTIVE)
    UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> Reading.Known(AppStandby.WORKING_SET)
    UsageStatsManager.STANDBY_BUCKET_FREQUENT -> Reading.Known(AppStandby.FREQUENT)
    UsageStatsManager.STANDBY_BUCKET_RARE -> Reading.Known(AppStandby.RARE)
    UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> Reading.Known(AppStandby.RESTRICTED)
    else -> Reading.Failed("an unknown standby bucket: $bucket")
}

// `Integer.MIN_VALUE` is the property's own "not supported here" answer.
private fun percentOf(capacity: Int): Reading<Int> =
    if (capacity in 0..100) Reading.Known(capacity) else Reading.Failed("the battery level is unknown ($capacity)")

private fun chargingOf(status: Int): Reading<ChargingState> = when (status) {
    BatteryManager.BATTERY_STATUS_CHARGING -> Reading.Known(ChargingState.CHARGING)
    BatteryManager.BATTERY_STATUS_FULL -> Reading.Known(ChargingState.FULL)
    BatteryManager.BATTERY_STATUS_NOT_CHARGING -> Reading.Known(ChargingState.NOT_CHARGING)
    BatteryManager.BATTERY_STATUS_DISCHARGING -> Reading.Known(ChargingState.UNPLUGGED)
    else -> Reading.Failed("the battery state is unknown ($status)")
}

private fun thermalOf(status: Int): Reading<ThermalState> = when (status) {
    PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT -> Reading.Known(ThermalState.NOMINAL)
    PowerManager.THERMAL_STATUS_MODERATE -> Reading.Known(ThermalState.FAIR)
    PowerManager.THERMAL_STATUS_SEVERE -> Reading.Known(ThermalState.SERIOUS)
    PowerManager.THERMAL_STATUS_CRITICAL, PowerManager.THERMAL_STATUS_EMERGENCY, PowerManager.THERMAL_STATUS_SHUTDOWN ->
        Reading.Known(ThermalState.CRITICAL)
    else -> Reading.Failed("an unknown thermal status: $status")
}
