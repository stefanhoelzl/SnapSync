package app.snapsync.mock

import app.snapsync.domain.report.DiagnosticKeys
import app.snapsync.levers.DeviceConditionsLevers
import app.snapsync.levers.DeviceConditionsView
import app.snapsync.ports.AppStandby
import app.snapsync.ports.ChargingState
import app.snapsync.ports.ConditionsReading
import app.snapsync.ports.DeviceConditions
import app.snapsync.ports.Reading
import app.snapsync.ports.RefreshStatus
import app.snapsync.ports.ThermalState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The device's power, battery, thermal and background-allowance state as the operating system reports it to the app.
 * Opens as an unremarkable iPhone: power saving off, background refresh available, 80 % on battery, nominal, and the
 * two Android-only facts unsupported.
 */
class DeviceConditionsMock(reading: ConditionsReading = TYPICAL) {
    internal val cell = MutableStateFlow(reading)

    /** While set, a read never answers — the platform call that stalls. A process's own, so not persisted. */
    internal val holding = MutableStateFlow(false)

    /** What the operating system reports — any field may be set unsupported or failed. In-process plumbing. */
    var reading: ConditionsReading by cell::value

    /** Leave every read unanswered until released — what a bug report's timeout is for. In-process plumbing. */
    var held: Boolean by holding::value

    fun port(): DeviceConditions = InMemoryDeviceConditions(cell, holding)

    /**
     * Why the operating system refuses a background task request now: while Background App Refresh is off — the user's
     * switch, or a profile's — `BGTaskScheduler` answers `unavailable`. `null` while it is available, or a fact this
     * platform does not report (Android's work is not refused for it).
     */
    internal fun wakeRefusal(): String? = (reading.backgroundRefresh as? Reading.Known)?.value
        ?.takeIf { it != RefreshStatus.AVAILABLE }
        ?.let { "BGTaskScheduler unavailable: background refresh ${it.name.lowercase()}" }

    val operator: DeviceConditionsOperator = DeviceConditionsOperator(this)

    companion object {
        val TYPICAL: ConditionsReading = ConditionsReading(
            powerSaving = Reading.Known(false),
            backgroundRefresh = Reading.Known(RefreshStatus.AVAILABLE),
            standbyBucket = Reading.Unsupported,
            batteryOptimizationExempt = Reading.Unsupported,
            batteryPercent = Reading.Known(80),
            charging = Reading.Known(ChargingState.UNPLUGGED),
            thermal = Reading.Known(ThermalState.NOMINAL),
        )
    }
}

class DeviceConditionsOperator internal constructor(private val mock: DeviceConditionsMock) : DeviceConditionsLevers {
    override suspend fun set(fields: Map<String, String>) {
        val unknown = fields.keys - DeviceConditionsText.keys
        require(unknown.isEmpty()) { "unknown fields $unknown; known: ${DeviceConditionsText.keys}" }
        mock.reading = DeviceConditionsText.apply(mock.reading, fields)
    }

    override suspend fun hold(on: Boolean) {
        mock.held = on
    }

    override suspend fun reading(): DeviceConditionsView =
        DeviceConditionsView(DeviceConditionsText.encode(mock.reading), mock.held)
}

internal class InMemoryDeviceConditions(
    private val reading: MutableStateFlow<ConditionsReading>,
    private val holding: MutableStateFlow<Boolean>,
) : DeviceConditions {
    override suspend fun read(): ConditionsReading {
        if (holding.value) awaitCancellation()
        return reading.value
    }
}

/**
 * A [ConditionsReading] as named texts, keyed by the bug report's own keys — what the mock's persisted state and
 * the `device-conditions` service both speak. A value is the field's label (`true`, `rare`, `42`, `serious`, …),
 * `unsupported`, or `failed:<reason>`.
 */
object DeviceConditionsText {
    private const val UNSUPPORTED = "unsupported"
    private const val FAILED = "failed:"

    fun encode(reading: ConditionsReading): Map<String, String> = with(reading) {
        mapOf(
            DiagnosticKeys.POWER_SAVING to text(powerSaving) { it.toString() },
            DiagnosticKeys.BACKGROUND_REFRESH to text(backgroundRefresh) { it.name.lowercase() },
            DiagnosticKeys.STANDBY_BUCKET to text(standbyBucket) { it.name.lowercase() },
            DiagnosticKeys.BATTERY_OPTIMIZATION_EXEMPT to text(batteryOptimizationExempt) { it.toString() },
            DiagnosticKeys.BATTERY_PERCENT to text(batteryPercent) { it.toString() },
            DiagnosticKeys.BATTERY_CHARGING to text(charging) { it.name.lowercase() },
            DiagnosticKeys.THERMAL to text(thermal) { it.name.lowercase() },
        )
    }

    /** [base] with every field [values] names replaced; a value that does not parse throws, naming the field. */
    fun apply(base: ConditionsReading, values: Map<String, String>): ConditionsReading = with(base) {
        ConditionsReading(
            powerSaving = fact(values, DiagnosticKeys.POWER_SAVING, powerSaving, String::toBooleanStrictOrNull),
            backgroundRefresh = fact(values, DiagnosticKeys.BACKGROUND_REFRESH, backgroundRefresh) { v ->
                RefreshStatus.entries.firstOrNull { it.name.lowercase() == v }
            },
            standbyBucket = fact(values, DiagnosticKeys.STANDBY_BUCKET, standbyBucket) { v ->
                AppStandby.entries.firstOrNull { it.name.lowercase() == v }
            },
            batteryOptimizationExempt =
            fact(
                values,
                DiagnosticKeys.BATTERY_OPTIMIZATION_EXEMPT,
                batteryOptimizationExempt,
                String::toBooleanStrictOrNull,
            ),
            batteryPercent = fact(
                values,
                DiagnosticKeys.BATTERY_PERCENT,
                batteryPercent,
            ) { v -> v.toIntOrNull()?.takeIf { it in 0..100 } },
            charging = fact(
                values,
                DiagnosticKeys.BATTERY_CHARGING,
                charging,
            ) { v -> ChargingState.entries.firstOrNull { it.name.lowercase() == v } },
            thermal = fact(
                values,
                DiagnosticKeys.THERMAL,
                thermal,
            ) { v -> ThermalState.entries.firstOrNull { it.name.lowercase() == v } },
        )
    }

    /** The keys [apply] reads. */
    val keys: Set<String> get() = encode(DeviceConditionsMock.TYPICAL).keys

    private fun <T> text(fact: Reading<T>, label: (T) -> String): String = when (fact) {
        is Reading.Known -> label(fact.value)
        Reading.Unsupported -> UNSUPPORTED
        is Reading.Failed -> FAILED + fact.reason
    }

    private fun <T> fact(values: Map<String, String>, key: String, current: Reading<T>, parse: (String) -> T?): Reading<T> {
        val raw = values[key] ?: return current
        return when {
            raw == UNSUPPORTED -> Reading.Unsupported
            raw.startsWith(FAILED) -> Reading.Failed(raw.removePrefix(FAILED))
            else -> Reading.Known(
                requireNotNull(parse(raw)) { "$key: '$raw' is not a value, '$UNSUPPORTED' or '$FAILED<reason>'" },
            )
        }
    }
}
