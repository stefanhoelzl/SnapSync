package app.snapsync.composition.app

import app.snapsync.composition.process.ProcessGraph
import app.snapsync.composition.process.SharedStores
import app.snapsync.data.crypto.MetaCipher
import app.snapsync.data.crypto.ServedNames
import app.snapsync.data.identity.MintingDeviceIdentity
import app.snapsync.data.legacy.LegacyRecords
import app.snapsync.data.membership.EventCheckRecord
import app.snapsync.data.membership.PendingLeaves
import app.snapsync.data.push.PushRegistrationRecord
import app.snapsync.data.push.PushTokens
import app.snapsync.data.store.SharedDatabase
import app.snapsync.inbound.AppProcessOnly
import app.snapsync.scheduling.Exclusion

/**
 * **The app process's services**, built over [ports] and the [process] — never by a root (`docs/architecture.md`,
 * "Composition and shells"). Nothing here opens a database, reads the Keychain or resolves the device identity as it is
 * built — every store opens on first use — so a locked background launch composes as before. The app's own uploader
 * reads these same instances, so the ledger, the membership and the manifest record it writes are the ones this graph
 * reads.
 */
@OptIn(AppProcessOnly::class)
class ServicesGraph(ports: AppPorts, process: ProcessGraph) {
    /**
     * The stores the upload extension builds alike. The app copies the records' legacy homes into the shared database
     * at its first open ([LegacyRecords]; a shim, `PENDING_CLEANUPS.md`).
     */
    val shared: SharedStores = SharedStores(
        SharedDatabase(ports.databases, LegacyRecords(process.files, ports.preferences)),
        ports.secureStore,
        ports.preferences,
        process,
    )

    /** The membership change a join holds from its key on — what a sweep of a failed leave's leftovers yields to. */
    val membershipChange: Exclusion = Exclusion("membership change")

    /** The leaves the backend has not confirmed. */
    val pendingLeaves: PendingLeaves = PendingLeaves(shared.records)

    /**
     * The device identity. Minting is the app's alone: it also adopts an id an older build wrote, rather than
     * re-minting a second identity that would orphan this device's byte partition.
     */
    val deviceIdentity: MintingDeviceIdentity = MintingDeviceIdentity(ports.secureStore, ports.platformDeviceId)

    /** An encrypted event's sealed metadata record — its name — sealed and opened (`changes/seal-event-name`). */
    val metaCipher: MetaCipher = MetaCipher(process.crypto)

    /** The names an event's photos are served under, read — opened with the event's key when it is encrypted. */
    val servedNames: ServedNames = ServedNames(shared.eventKeyStore, shared.fileNameCipher)

    /** When a background wake last asked the event for its photos and its state — in the shared database. */
    val eventChecks: EventCheckRecord = EventCheckRecord(shared.records)

    /** The OS-delivered push token, paired with the push service's kind and this build's push environment. */
    val pushTokens: PushTokens = PushTokens(ports.pushNotifications, ports.process.build, deviceIdentity)

    /** The last push registration the backend accepted, against which a delivered token is compared. */
    val pushRecord: PushRegistrationRecord = PushRegistrationRecord(ports.preferences, process.files)
}
