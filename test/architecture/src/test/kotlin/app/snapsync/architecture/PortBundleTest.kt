package app.snapsync.architecture

import app.snapsync.composition.app.AppDevicePorts
import app.snapsync.composition.app.AppPorts
import app.snapsync.composition.extension.ExtensionDevicePorts
import app.snapsync.composition.extension.ExtensionPorts
import app.snapsync.composition.process.ProcessPorts
import app.snapsync.ports.Port
import java.io.File
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * **A composition bundle holds ports and nothing else** (`docs/architecture.md`, "The composition layer"; law "Ports
 * are the I/O boundary named for the need").
 *
 * The roots hand their compositions ports — [AppPorts], [ExtensionPorts], [ProcessPorts], [AppDevicePorts],
 * [ExtensionDevicePorts] — and the
 * compositions build every service, read every build constant from the `BuildInfo` port, and leave the main thread to
 * the platform-UI adapters. A service, a constant, a lambda or a dispatcher in a bundle is something a root decided for
 * the core, and the drift this gate exists to end: `AppPorts` once carried a dozen root-built services, the build's
 * constants, two coordination lambdas and the main lane beside its ports, so each root assembled a slightly different
 * graph and nothing said so.
 *
 * Read by reflection over the compiled bundles, so what it checks is what the compiler built: each constructor
 * parameter is a [Port], a `List` of ports (a process's log sinks), a `Lazy` port (the device bundles' first-use adapters),
 * or one of these bundles nested ([ProcessPorts] inside the app's and the extension's).
 *
 * And the other direction: every interface in `:core:ports` extends [Port], so "a port" is a checkable fact rather
 * than a directory. The few that are not ports are listed in [notPorts], with their reason.
 */
class PortBundleTest {

    private val bundles = listOf(
        AppPorts::class.java,
        ExtensionPorts::class.java,
        ProcessPorts::class.java,
        AppDevicePorts::class.java,
        ExtensionDevicePorts::class.java,
    )

    /** Interfaces in `:core:ports` that are NOT ports — each a handle or a value a port hands over. */
    private val notPorts = mapOf(
        "EntryEvent" to "what the runtime tells of an entry point's work — a sealed value the EntryEvents port is handed",
        "BackgroundTimeHold" to "one hold on the process's background time, answered by the BackgroundTime port",
        "LibraryChangeToken" to "an opaque value the gallery answers and is later handed back — a value, not a seam",
        "RefusalCircumstances" to "what the platform said of itself when it refused a hand-off — a value SystemUi answers",
        "Reading" to "one fact of the device's conditions, or why there is none — a value the port answers, not a seam",
        "Observed" to "one fact a refusal's circumstances read, or why there is none — a value, not a seam",
        "DbOpen" to "the result of opening a database — a sealed answer the Databases port returns",
        "RegistrationAnswer" to "what a registration write came to — a sealed answer the ExtensionRegistry port returns",
        "OpenDatabase" to "a database the Databases port opened, which runs its statements — a handle, not a seam",
        "DbResult" to "what a database's statements came to — a sealed answer the open database returns",
        "GalleryResourceHandle" to "the platform's own resource, handed out by the gallery and handed back — a handle, not a seam",
        "ImportOutcome" to "what an import did — a sealed answer the gallery's import returns",
        "GalleryRead" to "what a gallery read produced, or that the gallery cannot be read — a sealed answer",
        "AttestResult" to "what attesting a new key came to — a sealed answer the DeviceIntegrity port returns",
        "RenewResult" to "what a renewal by an attested key came to — a sealed answer the DeviceIntegrity port returns",
        "Proof" to "what the integrity service proved, by kind — a sealed value its answers carry",
        "HttpResult" to "what one exchange came to, an answer or none — a sealed answer the HttpTransport port returns",
        "SecureStoreRead" to "what a secure-store read found — a sealed answer the SecureStore port returns",
        "WriteOutcome" to "what a write to a store that may refuse it came to — a sealed answer the storage ports return",
        "NetworkAccess" to "whether the app can reach the network, as the operating system says — a value the monitor emits",
        "WakeTrigger" to "when the operating system may deliver a wake the app asks for — a sealed value handed to Wake",
        "ScheduleResult" to "what the operating system said to a wake request — a sealed answer the Wake port returns",
        "PrefRead" to "what a preference read found, none, or could not look — a sealed answer the Preferences port returns",
        "FileResult" to "what one file operation came to — a sealed answer the Files port returns",
        "FileAccess" to "a file operation's answer that is never \"not found\" — a sealed answer the Files port returns",
        "FileLocation" to "a platform path's answer, only ok or an unreachable area — a sealed answer the Files port returns",
        "FileFailure" to "every file answer but ok — a sealed answer the Files port returns",
        "ChangeOutcome" to "what the platform answered a change to an upload — a sealed answer",
        "TransferSource" to "the bytes a session transfer sends, a file or a library resource — a sealed value handed in",
        "OsUploadJob" to "one job as the OS's queue presents it — a sealed value the OsUploadQueue port returns",
        "EndedUploadJob" to "a job that ended, landed or not — a sealed value the OsUploadQueue port returns",
        "OsUploadJobHandle" to "the OS's own upload job, presented by the queue and handed back — a handle, not a seam",
        "MetricNode" to "one node of a platform's metric payload, read lazily — a value a port hands over",
        "DateFormats" to "how dates read in one locale, answered by the DateFormatting port — a handle, not a seam",
        "DateLocale" to "which locale a DateFormats formats in — a sealed value handed to the DateFormatting port",
        "Handoff" to "what became of a hand-off to the platform — a sealed answer the SystemUi port returns",
        "LinkDelivery" to "what the platform opened the app with — a sealed value a port hands over",
        "TransferHandle" to "the platform's own transfer, listed by the session and handed back — a handle, not a seam",
    )

    @Test
    fun `every composition bundle field is a port`() {
        val offenders = bundles.flatMap { bundle ->
            primaryConstructor(bundle).genericParameterTypes.withIndex()
                .filterNot { (_, type) -> isPortShaped(type) }
                .map { (index, type) -> "  ${bundle.simpleName} parameter #${index + 1}: ${type.typeName}" }
        }
        assertTrue(
            offenders.isEmpty(),
            "a composition bundle carries something that is not a port. Build a service inside the composition " +
                "(`AppServices`, the extension's services), read a build constant from `BuildInfo`, let the adapter " +
                "that needs the main thread reach it itself — or, if it really is a seam, declare it in :core:ports " +
                "extending `Port`.\n" + offenders.joinToString("\n"),
        )
    }

    @Test
    fun `the gate parsed every bundle (non-vacuity floor)`() {
        val floors = mapOf(
            AppPorts::class.java to 20,
            ExtensionPorts::class.java to 8,
            ProcessPorts::class.java to 7,
            AppDevicePorts::class.java to 20,
            ExtensionDevicePorts::class.java to 10,
        )
        floors.forEach { (bundle, floor) ->
            val count = primaryConstructor(bundle).parameterCount
            assertTrue(
                count >= floor,
                "port-bundle gate: ${bundle.simpleName} read with only $count parameters (expected $floor+)",
            )
        }
    }

    @Test
    fun `every interface in the ports zone extends Port`() {
        val declared = portInterfaces()
        assertTrue(
            declared.size >= 30,
            "port-bundle gate: found only ${declared.size} interfaces in :core:ports — the scan is broken",
        )
        val offenders = (declared - notPorts.keys).filterNot { Port::class.java.isAssignableFrom(portsClass(it)) }
        assertTrue(
            offenders.isEmpty(),
            "an interface in :core:ports does not extend `Port`: ${offenders.sorted()}. A port declares it; a handle " +
                "or a value a port hands over is listed in `notPorts` with its reason.",
        )
        val stale = notPorts.keys - declared
        assertTrue(stale.isEmpty(), "port-bundle gate: `notPorts` lists interfaces that no longer exist: $stale")
        val misfiled = notPorts.keys.filter { Port::class.java.isAssignableFrom(portsClass(it)) }
        assertTrue(misfiled.isEmpty(), "port-bundle gate: $misfiled extend `Port` but are listed as not ports")
    }

    @Test
    fun `the shape check refuses what is not a port`() {
        class Sample(
            val lane: kotlin.coroutines.CoroutineContext,
            val name: String,
            val call: () -> Unit,
            val many: List<String>,
        )
        val types = primaryConstructor(Sample::class.java).genericParameterTypes
        assertTrue(types.none(::isPortShaped), "the shape check admitted a non-port: ${types.map { it.typeName }}")
    }

    private fun primaryConstructor(bundle: Class<*>) =
        bundle.declaredConstructors.filterNot { it.isSynthetic }.maxBy { it.parameterCount }

    private fun isPortShaped(type: Type): Boolean = when (type) {
        is Class<*> -> Port::class.java.isAssignableFrom(type) || type in bundles
        // A generic port (`Ui<S, I>`) is a port whatever it is parameterized over.
        is ParameterizedType -> isPortShaped(type.rawType) ||
            type.rawType in setOf(List::class.java, Lazy::class.java) &&
            type.actualTypeArguments.single().let { isPortShaped(unwrap(it)) }
        else -> false
    }

    private fun unwrap(type: Type): Type = if (type is WildcardType) type.upperBounds.single() else type

    /** The top-level interfaces declared in `:core:ports`, by simple name, read from its source. */
    private fun portInterfaces(): Set<String> {
        val dir = File(SourceScan.repoRoot, "core/ports/src/commonMain/kotlin/app/snapsync/ports")
        assertTrue(dir.isDirectory, "port-bundle gate: $dir is gone — re-point the scan")
        return dir.walk().filter { it.extension == "kt" }.flatMap { file ->
            Regex(
                """^(?:sealed |fun )?interface\s+(\w+)""",
                RegexOption.MULTILINE,
            ).findAll(file.readText()).map { it.groupValues[1] }
        }.toSet()
    }

    private fun portsClass(name: String): Class<*> = Class.forName("app.snapsync.ports.$name")
}
