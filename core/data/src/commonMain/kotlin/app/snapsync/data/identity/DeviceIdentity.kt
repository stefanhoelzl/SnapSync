package app.snapsync.data.identity

import app.snapsync.data.identity.DeviceIdentity.Companion.logged
import app.snapsync.data.identity.DeviceIdentity.Companion.spelled
import app.snapsync.data.identity.DeviceIdentity.Companion.stored
import app.snapsync.data.trust.TrustSlots
import app.snapsync.domain.device.DeviceId
import app.snapsync.domain.program.InvalidProgramState
import app.snapsync.inbound.AppProcessOnly
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.PlatformDeviceId
import app.snapsync.ports.SecureStore
import app.snapsync.ports.SecureStoreRead
import app.snapsync.ports.WriteOutcome
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * **This install's device id**: the byte partition, the manifest key, and the identity every backend call is made
 * under — kept in the `SecureStore`'s shared device-id slot, so the app and the upload extension read **one** item.
 *
 * Two kinds, and only the app's may create one: [StoredDeviceIdentity] (the extension's) reads the slot and nothing
 * else; [MintingDeviceIdentity] (the app's) mints when the slot is genuinely empty. The first id resolved is kept for
 * the process; a failure is never kept, so a resolve attempted while the device is locked is retried on the next call.
 */
interface DeviceIdentity {
    fun id(): DeviceIdRead

    /**
     * The id this install already has, **never minting or writing one** — for a reader that must not create an
     * identity as a side effect (a report): this process's resolution when it has one, else the slot as it stands.
     */
    fun current(): DeviceIdRead

    companion object {
        /** The device-id slot as it stands: the id it holds, none, or why it could not be read. */
        internal fun stored(store: SecureStore, via: DeviceIdRead.Via): DeviceIdRead =
            when (val read = store.read(TrustSlots.DEVICE_ID)) {
                is SecureStoreRead.Found -> spelled(read.value, via, "the stored device id is not a device id")
                SecureStoreRead.Absent -> DeviceIdRead.Absent
                is SecureStoreRead.Unavailable -> DeviceIdRead.Unavailable(read.detail)
            }

        /**
         * [text] as the device id it spells — or, when it spells none, an identity no backend call could be made under,
         * so it is reported as unusable ([otherwise]) rather than handed out. The Keychain keeps what any earlier build
         * wrote, even across a reinstall, so a slot that spells none is a state the device can be in.
         */
        internal fun spelled(text: String, via: DeviceIdRead.Via, otherwise: String): DeviceIdRead =
            DeviceId.parse(text)?.let { DeviceIdRead.Ok(it, via) } ?: DeviceIdRead.Unavailable(otherwise)

        /**
         * Each process logs the id it resolved — the two processes are supposed to print the same id, and when they did
         * not,
         * for nine hours in July, only this line would have said so.
         */
        internal fun logged(read: DeviceIdRead) = when (read) {
            is DeviceIdRead.Ok -> LOG.unlabelled.i("device identity", "id" of read.value, "via" of read.via)
            DeviceIdRead.Absent -> LOG.unlabelled.i("device identity absent, and this process may not mint")
            is DeviceIdRead.Unavailable -> Unit // the caller's skip line names it
        }
    }
}

/** What resolving the device id found. */
sealed interface DeviceIdRead {
    data class Ok(val value: DeviceId, val via: Via) : AppIdRead

    /** The slot holds no id, and this process may not mint one — or a reader asked never to mint. */
    data object Absent : DeviceIdRead

    /**
     * The store could not be read or written, or holds something that is not a device id. Never mistaken for absence.
     */
    data class Unavailable(val detail: String) : AppIdRead

    enum class Via { READ, MINTED }
}

/** What the app's identity resolves: an id, read or minted, or why there is none — never absence, as it mints. */
sealed interface AppIdRead : DeviceIdRead

/**
 * The identity of a process that mints ([MintingDeviceIdentity]): its [id] is never [DeviceIdRead.Absent]. What only
 * the app process does takes this one, so it has no absence to answer; what both processes do takes [DeviceIdentity].
 */
interface AppDeviceIdentity : DeviceIdentity {
    override fun id(): AppIdRead
}

/**
 * One resolution per process, SERIALISED — `lazy`'s synchronized initialisation keeps two first calls from both minting
 * (each would read absent, mint a different id and write it) — and kept only when it found an id: a failed one is
 * replaced by a fresh attempt for the next call.
 */
@OptIn(ExperimentalAtomicApi::class)
abstract class ResolvedOnce<R : DeviceIdRead> internal constructor(private val slot: SecureStore) : DeviceIdentity {
    private val attempt = AtomicReference(lazy(::resolveOnce))
    private val resolved = AtomicReference<DeviceIdRead.Ok?>(null)

    override fun id(): R {
        val current = attempt.load()
        return current.value.also { retryAfter(current, it) }
    }

    /** The resolution this process holds, or else the slot as it stands — never resolving to get one. */
    override fun current(): DeviceIdRead = when (val held = resolved.load()) {
        null -> stored(slot, DeviceIdRead.Via.READ)
        is DeviceIdRead.Ok -> held
    }

    protected abstract fun resolveOnce(): R

    private fun retryAfter(current: Lazy<R>, read: DeviceIdRead) = when (read) {
        is DeviceIdRead.Ok -> resolved.store(read)
        DeviceIdRead.Absent, is DeviceIdRead.Unavailable -> attempt.compareAndSet(current, lazy(::resolveOnce)).let { }
    }
}

/** The upload extension's identity: the shared slot, read; absence is [DeviceIdRead.Absent], never minted over. */
class StoredDeviceIdentity(private val store: SecureStore) : ResolvedOnce<DeviceIdRead>(store) {
    override fun resolveOnce(): DeviceIdRead = stored(store, DeviceIdRead.Via.READ).also(::logged)
}

/**
 * The app's identity: the shared slot → mint → persist. A mint is the platform's own stable id where it offers one
 * ([PlatformDeviceId]), else a random UUID in the platform's canonical upper-case form. "Could not look" never mints,
 * and a refused write fails the resolution — an id is never handed out unsaved. Only the app process constructs one.
 */
class MintingDeviceIdentity @AppProcessOnly constructor(
    private val store: SecureStore,
    private val platformDeviceId: PlatformDeviceId,
) : ResolvedOnce<AppIdRead>(store), AppDeviceIdentity {

    override fun resolveOnce(): AppIdRead = when (val read = stored(store, DeviceIdRead.Via.READ)) {
        is AppIdRead -> read
        DeviceIdRead.Absent -> minted()
    }.also(::logged)

    private fun minted(): AppIdRead {
        val id = mintedId()
        return when (val written = store.write(TrustSlots.DEVICE_ID, id.value)) {
            WriteOutcome.Ok -> DeviceIdRead.Ok(id, DeviceIdRead.Via.MINTED)
            is WriteOutcome.Failed -> DeviceIdRead.Unavailable("write refused: ${written.detail}")
        }
    }

    /** The platform's stable id, or a fresh UUID in its canonical upper-case form — each a device id by contract. */
    private fun mintedId(): DeviceId = DeviceId.parse(uuid())
        ?: throw InvalidProgramState("a minted id is a UUID or a contract-shaped one")

    @OptIn(ExperimentalUuidApi::class)
    private fun uuid(): String {
        val fresh = Uuid.random().toString().uppercase()
        return platformDeviceId.stableId() ?: fresh
    }
}

private val LOG = Log("DeviceIdentity")
