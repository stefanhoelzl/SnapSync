package app.snapsync.ios.upload

import app.snapsync.composition.extension.ExtensionDevicePorts
import app.snapsync.extension.IosExtensionHost
import app.snapsync.ports.ExtensionHost
import app.snapsync.ports.NewEvents

/**
 * A production extension's entry port: the adapter itself. Compiled only WITHOUT `-Psnapsync.rig=true`; a rig build
 * takes the control channel's instead, which decorates it to run a requested port contract in place of a cycle, and
 * answers without composing where the launch-time adapters says it must (`docs/control-channel.md`, "Launch-time
 * adapters").
 */
internal fun extensionHost(inner: IosExtensionHost): ExtensionHost = inner

/** A production extension's ports: its real adapters, as they are. A rig build takes its launch-time adapters' instead. */
internal fun extensionPorts(real: ExtensionDevicePorts): ExtensionDevicePorts = real

/** How a production build creates events, as its app says too. This process creates none. */
internal val newEvents: NewEvents = NewEvents.PLAIN
