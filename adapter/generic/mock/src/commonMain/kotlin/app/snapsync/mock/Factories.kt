package app.snapsync.mock

import app.snapsync.domain.crash.CrashEvent
import app.snapsync.ports.AppPlatform
import app.snapsync.ports.CrashReporter
import app.snapsync.ports.DeviceIntegrity
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.NetworkMonitor
import app.snapsync.ports.ProcessInfo
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * **The port-typed factories** (`docs/architecture.md`; law "The module set: three groups"): the contract bindings and
 * the tests build a port's in-memory implementation here, over cells they hold — the same `internal` classes a mock's
 * port face is (`docs/testing.md`, "Mocks").
 *
 * The implementations behind these functions are `internal`. `internal` is module-scoped, so a consumer in another
 * module cannot name them, cannot widen them, and cannot reach a member the port does not declare. Honesty is
 * therefore not a rule about what a double may expose; it is a property of what a consumer can express, enforced by
 * the compiler. What an operator may do to a system is its mock's operator face — a separate type — never a member
 * of the port's implementation.
 *
 * A factory needing operator-visible state takes that state as a **parameter**: the caller keeps its own reference
 * and observes it there.
 */
fun inMemoryDeviceIntegrity(
    available: Boolean = true,
    unusable: Set<String> = emptySet(),
    vendorReachable: Boolean = true,
    /** The phone whose proofs it makes: App Attest's on an iPhone, Keystore key attestation's on Android. */
    platform: AppPlatform = AppPlatform.IOS,
): DeviceIntegrity = InMemoryDeviceIntegrity(
    available,
    unusable = unusable,
    vendor = AttestationServer(vendorReachable),
    platform = platform,
)

fun inMemoryCrashReporter(
    started: MutableStateFlow<Boolean>,
    dumps: MutableStateFlow<List<CrashEvent>>,
    events: MutableStateFlow<List<CrashEvent>> = MutableStateFlow(emptyList()),
): CrashReporter = InMemoryCrashReporter(started, ReceivedDumps(dumps), ReceivedEvents(events))

fun inMemoryCrashReporter(): CrashReporter = InMemoryCrashReporter()

/** A process whose footprint is a plausible small app's. */
fun inMemoryProcessInfo(): ProcessInfo = InMemoryProcessInfo()

/** [access] is the caller's own cell: what the operating system reports about the network. */
fun inMemoryNetworkMonitor(access: MutableStateFlow<NetworkAccess>): NetworkMonitor = InMemoryNetworkMonitor(access)
