package app.snapsync.data.report

import app.snapsync.domain.report.BackgroundRefresh
import app.snapsync.domain.report.Charging
import app.snapsync.domain.report.DeviceConditionsReading
import app.snapsync.domain.report.Fact
import app.snapsync.domain.report.StandbyBucket
import app.snapsync.domain.report.Thermal
import app.snapsync.ports.AppStandby
import app.snapsync.ports.ChargingState
import app.snapsync.ports.ConditionsReading
import app.snapsync.ports.Reading
import app.snapsync.ports.RefreshStatus
import app.snapsync.ports.ThermalState

/** The device's conditions as the platform answered them, in the domain's words — field for field. */
internal object ConditionFields {
    fun of(read: ConditionsReading): DeviceConditionsReading = DeviceConditionsReading(
        powerSaving = fact(read.powerSaving),
        backgroundRefresh = refresh(read.backgroundRefresh),
        standbyBucket = bucket(read.standbyBucket),
        batteryOptimizationExempt = fact(read.batteryOptimizationExempt),
        batteryPercent = fact(read.batteryPercent),
        charging = charging(read.charging),
        thermal = thermal(read.thermal),
    )

    private fun <T> fact(read: Reading<T>): Fact<T> = when (read) {
        is Reading.Known -> Fact.Known(read.value)
        is Reading.Unread -> unread(read)
    }

    private fun unread(read: Reading.Unread): Fact<Nothing> = when (read) {
        Reading.Unsupported -> Fact.Unsupported
        is Reading.Failed -> Fact.Failed(read.reason)
    }

    private fun refresh(read: Reading<RefreshStatus>): Fact<BackgroundRefresh> = when (read) {
        is Reading.Known -> Fact.Known(ConditionWords.refresh(read.value))
        is Reading.Unread -> unread(read)
    }

    private fun bucket(read: Reading<AppStandby>): Fact<StandbyBucket> = when (read) {
        is Reading.Known -> Fact.Known(ConditionWords.bucket(read.value))
        is Reading.Unread -> unread(read)
    }

    private fun charging(read: Reading<ChargingState>): Fact<Charging> = when (read) {
        is Reading.Known -> Fact.Known(ConditionWords.charging(read.value))
        is Reading.Unread -> unread(read)
    }

    private fun thermal(read: Reading<ThermalState>): Fact<Thermal> = when (read) {
        is Reading.Known -> Fact.Known(ConditionWords.thermal(read.value))
        is Reading.Unread -> unread(read)
    }
}

/** Each value a condition can have, as the domain names it. */
private object ConditionWords {
    fun refresh(status: RefreshStatus): BackgroundRefresh = when (status) {
        RefreshStatus.AVAILABLE -> BackgroundRefresh.AVAILABLE
        RefreshStatus.DENIED -> BackgroundRefresh.DENIED
        RefreshStatus.RESTRICTED -> BackgroundRefresh.RESTRICTED
    }

    fun bucket(standby: AppStandby): StandbyBucket = when (standby) {
        AppStandby.ACTIVE -> StandbyBucket.ACTIVE
        AppStandby.WORKING_SET -> StandbyBucket.WORKING_SET
        AppStandby.FREQUENT -> StandbyBucket.FREQUENT
        AppStandby.RARE -> StandbyBucket.RARE
        AppStandby.RESTRICTED -> StandbyBucket.RESTRICTED
    }

    fun charging(state: ChargingState): Charging = when (state) {
        ChargingState.CHARGING -> Charging.CHARGING
        ChargingState.FULL -> Charging.FULL
        ChargingState.NOT_CHARGING -> Charging.NOT_CHARGING
        ChargingState.UNPLUGGED -> Charging.UNPLUGGED
    }

    fun thermal(state: ThermalState): Thermal = when (state) {
        ThermalState.NOMINAL -> Thermal.NOMINAL
        ThermalState.FAIR -> Thermal.FAIR
        ThermalState.SERIOUS -> Thermal.SERIOUS
        ThermalState.CRITICAL -> Thermal.CRITICAL
    }
}
