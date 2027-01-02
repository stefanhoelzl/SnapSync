package app.snapsync.data.report

import app.snapsync.data.process.FootprintReading
import app.snapsync.domain.process.MemoryFootprint
import app.snapsync.domain.report.BackgroundRefresh
import app.snapsync.domain.report.Charging
import app.snapsync.domain.report.DeviceConditionsReading
import app.snapsync.domain.report.Fact
import app.snapsync.domain.report.StandbyBucket
import app.snapsync.domain.report.Thermal
import app.snapsync.mock.DeviceConditionsMock
import app.snapsync.mock.ProcessInfoMock
import app.snapsync.mock.fixedClock
import app.snapsync.ports.AppStandby
import app.snapsync.ports.ChargingState
import app.snapsync.ports.ConditionsReading
import app.snapsync.ports.ProcessMemory
import app.snapsync.ports.Reading
import app.snapsync.ports.RefreshStatus
import app.snapsync.ports.ThermalState
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZoneContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** The device's surroundings a bug report names: the platform's reading, the zone and the footprint, as read. */
class DeviceConditionsReadTest {
    private val conditions = DeviceConditionsMock()
    private val process = ProcessInfoMock()
    private val read = DeviceConditionsRead(
        conditions.port(),
        fixedClock(Instant.parse("2026-07-06T12:00:00Z"), TimeZoneContext.System.get("Europe/Vienna")),
        FootprintReading(process.port()),
    )

    @Test
    fun `the platform's reading is handed over as it answered`() = runTest {
        conditions.reading = DeviceConditionsMock.TYPICAL.copy(
            powerSaving = Reading.Known(true),
            batteryPercent = Reading.Known(7),
            thermal = Reading.Failed("gone"),
        )
        assertEquals(
            DeviceConditionsReading(
                powerSaving = Fact.Known(true),
                backgroundRefresh = Fact.Known(BackgroundRefresh.AVAILABLE),
                standbyBucket = Fact.Unsupported,
                batteryOptimizationExempt = Fact.Unsupported,
                batteryPercent = Fact.Known(7),
                charging = Fact.Known(Charging.UNPLUGGED),
                thermal = Fact.Failed("gone"),
            ),
            read.read(),
        )
    }

    @Test
    fun `every value a platform can answer keeps its meaning`() = runTest {
        assertEquals(
            BackgroundRefresh.entries.map { it.name },
            RefreshStatus.entries.map { read(it).backgroundRefresh.name() },
        )
        assertEquals(StandbyBucket.entries.map { it.name }, AppStandby.entries.map { read(it).standbyBucket.name() })
        assertEquals(Charging.entries.map { it.name }, ChargingState.entries.map { read(it).charging.name() })
        assertEquals(Thermal.entries.map { it.name }, ThermalState.entries.map { read(it).thermal.name() })
    }

    @Test
    fun `what no platform has and what could not be read stay apart in every field`() = runTest {
        conditions.reading = every(Reading.Unsupported)
        assertEquals(every(Fact.Unsupported), read.read())
        conditions.reading = every(Reading.Failed("gone"))
        assertEquals(every(Fact.Failed("gone")), read.read())
    }

    private fun every(answer: Reading<Nothing>) =
        ConditionsReading(answer, answer, answer, answer, answer, answer, answer)

    private fun every(fact: Fact<Nothing>) = DeviceConditionsReading(fact, fact, fact, fact, fact, fact, fact)

    private suspend fun read(value: Enum<*>): DeviceConditionsReading {
        conditions.reading = when (value) {
            is RefreshStatus -> DeviceConditionsMock.TYPICAL.copy(backgroundRefresh = Reading.Known(value))
            is AppStandby -> DeviceConditionsMock.TYPICAL.copy(standbyBucket = Reading.Known(value))
            is ChargingState -> DeviceConditionsMock.TYPICAL.copy(charging = Reading.Known(value))
            else -> DeviceConditionsMock.TYPICAL.copy(thermal = Reading.Known(value as ThermalState))
        }
        return read.read()
    }

    private fun Fact<Enum<*>>.name(): String? = (this as? Fact.Known)?.value?.name

    @Test
    fun `the zone is the clock's - the footprint the process's, none where the platform reads none`() {
        assertEquals("Europe/Vienna", read.zone())
        process.memory = ProcessMemory(footprintBytes = 42, peakBytes = 43, headroomBytes = 44)
        assertEquals(MemoryFootprint(footprintBytes = 42, peakBytes = 43, headroomBytes = 44), read.footprint())
        process.memory = null
        assertEquals(null, read.footprint())
    }
}
