package app.snapsync.format

import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.domain.trust.TokenIssuance

/**
 * A refused attestation's body: `attestation rejected: <reason>` or `<reason> (<detail>)`. A reason this build does not
 * know — or none — is [DeviceRefusal.DEVICE_UNVERIFIABLE], the one that never accuses the user; the detail is a
 * diagnostic code, never told to the user.
 */
object RefusalText {
    private const val PREFIX = "attestation rejected:"

    fun parse(body: String): TokenIssuance.Refused {
        val named = body.substringAfter(PREFIX, "").trim()
        val detail = named.substringAfter("(", "").substringBefore(")").trim().takeIf { it.isNotEmpty() }
        val reason = named.substringBefore("(").trim()
        return TokenIssuance.Refused(
            DeviceRefusal.entries.firstOrNull { it.wireName == reason } ?: DeviceRefusal.DEVICE_UNVERIFIABLE,
            detail,
        )
    }
}
