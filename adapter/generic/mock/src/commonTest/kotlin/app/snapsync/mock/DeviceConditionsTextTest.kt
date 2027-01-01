package app.snapsync.mock

import app.snapsync.domain.report.DiagnosticKeys
import app.snapsync.ports.AppStandby
import app.snapsync.ports.Reading
import app.snapsync.ports.ThermalState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The device-condition texts the mock's persisted state and the rig's lever share. */
class DeviceConditionsTextTest {

    @Test
    fun `every field round-trips — unsupported and failed included`() {
        val reading = DeviceConditionsMock.TYPICAL.copy(
            standbyBucket = Reading.Known(AppStandby.RARE),
            thermal = Reading.Failed("thermal service: gone"),
        )
        assertEquals(
            reading,
            DeviceConditionsText.apply(DeviceConditionsMock.TYPICAL, DeviceConditionsText.encode(reading)),
        )
    }

    @Test
    fun `a field not named keeps its value`() {
        val applied = DeviceConditionsText.apply(
            DeviceConditionsMock.TYPICAL,
            mapOf(DiagnosticKeys.THERMAL to "serious"),
        )
        assertEquals(DeviceConditionsMock.TYPICAL.copy(thermal = Reading.Known(ThermalState.SERIOUS)), applied)
    }

    @Test
    fun `a value that does not parse is refused naming its field`() {
        val error = assertFailsWith<IllegalArgumentException> {
            DeviceConditionsText.apply(DeviceConditionsMock.TYPICAL, mapOf(DiagnosticKeys.BATTERY_PERCENT to "140"))
        }
        assertEquals(true, error.message?.startsWith(DiagnosticKeys.BATTERY_PERCENT))
    }
}
