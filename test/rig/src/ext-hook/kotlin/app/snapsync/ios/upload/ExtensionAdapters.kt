package app.snapsync.ios.upload

import app.snapsync.composition.extension.ExtensionDevicePorts
import app.snapsync.contract.extension.ContractRunningExtensionHost
import app.snapsync.extension.IosExtensionHost
import app.snapsync.launchadapters.AdapterFacts
import app.snapsync.launchadapters.AdapterProcess
import app.snapsync.launchadapters.LaunchAdapters
import app.snapsync.launchadapters.chosenExtensionHost
import app.snapsync.launchadapters.randomDeviceId
import app.snapsync.logging.appMarketingVersion
import app.snapsync.ports.ExtensionHost
import app.snapsync.ports.NewEvents

// A rig extension's adapter set, compiled into `:app:ios:extension` in place of its `src/entries` only under
// `-Psnapsync.rig=true`. Both read the launch-time adapters (`docs/control-channel.md`, "Launch-time adapters") — the
// one the app already read, when the control channel runs this root inside the app; the extension's own read, in its
// own process. Wiring only: every decision is `LaunchAdapters`'s, in `:test:launch-adapters`.

/**
 * The adapter, decorated so a port-contract run the app's rig requested through the App Group takes the place of a
 * cycle — and answered without composing where the launch-time adapters says nothing may compose here. The root asks for
 * its ports first, so the launch this reads is the one they were built from.
 */
internal fun extensionHost(inner: IosExtensionHost): ExtensionHost =
    chosenExtensionHost(ContractRunningExtensionHost(inner), LaunchAdapters.alreadyRead())

/** The extension root's ports: [real], with the launch-time adapters' mocked systems swapped in. */
internal fun extensionPorts(real: ExtensionDevicePorts): ExtensionDevicePorts = launch(real).portsFor(real)

/** How this launch's build creates events, as its app says too — read, as above, after the root asked for its ports. */
internal val newEvents: NewEvents get() = LaunchAdapters.alreadyRead().newEvents

/** The OS-driven upload mechanism exists wherever this process does, so its registration is one a mock can model. */
private fun launch(real: ExtensionDevicePorts): LaunchAdapters =
    LaunchAdapters.load(real.files.value, AdapterProcess.EXTENSION, extensionFacts)

private val extensionFacts = AdapterFacts(
    osDrivenUpload = true,
    appVersion = appMarketingVersion(),
    freshDeviceId = ::randomDeviceId,
)
