package app.snapsync.data

import app.snapsync.data.mobiledata.MobileDataStore
import app.snapsync.mock.inMemoryPreferences
import app.snapsync.ports.PrefRead
import app.snapsync.ports.Preferences
import app.snapsync.ports.TransferNetwork

/**
 * The device's mobile-data choice over preferences that hold whatever [network] answers at each read — the rule a
 * transfer created now follows, so a test that changes it governs only the transfers made after the change.
 */
internal fun mobileDataAnswering(network: () -> TransferNetwork): MobileDataStore =
    MobileDataStore(
        object : Preferences by inMemoryPreferences() {
            override fun get(key: String): PrefRead = PrefRead.Value(
                when (network()) {
                    TransferNetwork.ANY -> "on"
                    TransferNetwork.UNRESTRICTED_ONLY -> "off"
                },
            )
        },
    )
