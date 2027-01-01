package app.snapsync.composition.process

import app.snapsync.data.crypto.EventKeyIds
import app.snapsync.data.crypto.EventKeyStore
import app.snapsync.data.crypto.FileCipher
import app.snapsync.data.crypto.FileNameCipher
import app.snapsync.data.membership.MembershipRepository
import app.snapsync.data.mobiledata.MobileDataStore
import app.snapsync.data.sharing.ManifestRecord
import app.snapsync.data.store.SharedDatabase
import app.snapsync.data.time.WallClock
import app.snapsync.data.trust.CachedCredentialStore
import app.snapsync.data.trust.SecureCredentialStore
import app.snapsync.ports.Preferences
import app.snapsync.ports.SecureStore

/**
 * **The stores the app and the upload extension build alike** — one set per process, over the storage both reach: the
 * shared database, the protected store and the shared preferences. What one process writes here the other reads. What
 * the two build differently — the identity, the credential, the received photos, the admission — is each graph's own.
 *
 * Nothing opens a store or reads a port when built: every store opens on first use, so a locked background launch
 * composes.
 */
class SharedStores(
    /** The shared database, `ledger.db`: the upload rows and the small records both processes share. */
    val records: SharedDatabase,
    secureStore: SecureStore,
    preferences: Preferences,
    process: ProcessGraph,
) {
    /**
     * The membership — every trigger re-reads it before acting ([MembershipRepository.reload]), because cross-process
     * writes and a pre-first-unlock seed never notify this process's state flow.
     */
    val membership: MembershipRepository = MembershipRepository(records)

    /** The device manifest's skip record: the one both processes' publishing reads. */
    val manifestRecord: ManifestRecord = ManifestRecord(records)

    /** The device's wall clock, as the layers read time. */
    val clock: WallClock = WallClock(process.clock)

    /**
     * The device token and key id, held in memory between re-reads by this process's one copy: every request reads the
     * token, and a store read each time was measurable.
     */
    val credentials: CachedCredentialStore = CachedCredentialStore(SecureCredentialStore(secureStore))

    /** An event key's id, and a fresh key (the encrypted file format, `docs/architecture.md`). */
    val eventKeyIds: EventKeyIds = EventKeyIds(process.crypto)

    /** The joined event's key, when it is encrypted. */
    val eventKeyStore: EventKeyStore = EventKeyStore(secureStore, eventKeyIds)

    /** An encrypted event's files, sealed and opened a segment at a time over this process's files. */
    val fileCipher: FileCipher = FileCipher(process.crypto, process.files)

    /** An encrypted event's photo names, each sealed and opened for its photo (`changes/seal-file-names`). */
    val fileNameCipher: FileNameCipher = FileNameCipher(process.crypto)

    /** The device's mobile-data choice, which the app's menu writes. */
    val mobileData: MobileDataStore = MobileDataStore(preferences)
}
