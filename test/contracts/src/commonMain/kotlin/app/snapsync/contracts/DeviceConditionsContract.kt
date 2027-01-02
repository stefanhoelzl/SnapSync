package app.snapsync.contracts

import app.snapsync.ports.ConditionsReading
import app.snapsync.ports.DeviceConditions
import app.snapsync.ports.Reading
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/** The states a [DeviceConditions] can be found in, as far as a clause cares: which platform's notions it carries. */
enum class DeviceConditionsState {
    /** A running app on an iPhone: Low Power Mode, Background App Refresh and the thermal state, and no standby bucket. */
    IPHONE,

    /** A running app on Android: Battery Saver, the standby bucket, the optimisation exemption and the thermal status. */
    ANDROID,

    /**
     * An iPhone process without `UIApplication` — the upload extension: Low Power Mode and the thermal state, which any
     * process reads, and nothing UIKit answers.
     */
    IPHONE_PROCESS,
}

/**
 * What the device-condition read promises (`docs/contracts.md`, "Port contracts" — this list IS the port's
 * specification).
 *
 * The battery is held only to its range, never to being known: a simulator has no battery and answers it failed, and a
 * clause that demanded it would make the one CI host for iOS unable to run the contract at all.
 */
object DeviceConditionsContract : Contract<DeviceConditionsState, DeviceConditions>("DeviceConditions") {

    override val clauses = clauses {

        clause(
            "AN_IPHONE_ANSWERS_ITS_OWN_FACTS_AND_NOT_ANDROIDS",
            DeviceConditionsState.IPHONE,
            covers = cells {
                on<DeviceConditions>().answers(DeviceConditions::read).returns()
            },
        ) { conditions ->
            val reading = conditions.read()
            assertKnown(reading.powerSaving, "power saving")
            assertKnown(reading.backgroundRefresh, "background refresh")
            assertKnown(reading.thermal, "thermal state")
            assertIs<Reading.Unsupported>(
                reading.standbyBucket,
                "an iPhone has no standby bucket: ${reading.standbyBucket}",
            )
            assertIs<Reading.Unsupported>(
                reading.batteryOptimizationExempt,
                "an iPhone has no battery-optimisation exemption: ${reading.batteryOptimizationExempt}",
            )
            assertBatteryInRange(reading)
        }

        clause(
            "AN_ANDROID_ANSWERS_ITS_OWN_FACTS_AND_NOT_IPHONES",
            DeviceConditionsState.ANDROID,
            covers = cells {
                on<DeviceConditions>().answers(DeviceConditions::read).returns()
            },
        ) { conditions ->
            val reading = conditions.read()
            assertKnown(reading.powerSaving, "battery saver")
            assertKnown(reading.standbyBucket, "standby bucket")
            assertKnown(reading.batteryOptimizationExempt, "battery-optimisation exemption")
            assertKnown(reading.thermal, "thermal status")
            assertIs<Reading.Unsupported>(
                reading.backgroundRefresh,
                "Android has no Background App Refresh: ${reading.backgroundRefresh}",
            )
            assertBatteryInRange(reading)
        }

        clause(
            "AN_IPHONE_PROCESS_WITHOUT_UIKIT_ANSWERS_WHAT_ANY_PROCESS_READS",
            DeviceConditionsState.IPHONE_PROCESS,
            covers = cells {
                on<DeviceConditions>().answers(DeviceConditions::read).returns()
            },
        ) { conditions ->
            val reading = conditions.read()
            assertKnown(reading.powerSaving, "power saving")
            assertKnown(reading.thermal, "thermal state")
            mapOf(
                "background refresh" to reading.backgroundRefresh,
                "battery level" to reading.batteryPercent,
                "charging state" to reading.charging,
                "standby bucket" to reading.standbyBucket,
                "battery-optimisation exemption" to reading.batteryOptimizationExempt,
            ).forEach { (what, fact) ->
                assertIs<Reading.Unsupported>(fact, "a process without UIKit cannot read its $what: $fact")
            }
        }
    }

    private fun assertKnown(fact: Reading<*>, what: String) {
        if (fact !is Reading.Known) fail("a running process reads its $what: $fact")
    }

    private fun assertBatteryInRange(reading: ConditionsReading) {
        (reading.batteryPercent as? Reading.Known)?.let {
            assertTrue(it.value in 0..100, "a battery level is a percentage: ${it.value}")
        }
        assertTrue(reading.charging !is Reading.Unsupported, "every platform has a charging state: ${reading.charging}")
        assertTrue(
            reading.batteryPercent !is Reading.Unsupported,
            "every platform has a battery level: ${reading.batteryPercent}",
        )
    }
}
