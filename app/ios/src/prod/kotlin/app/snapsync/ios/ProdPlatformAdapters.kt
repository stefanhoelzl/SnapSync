package app.snapsync.ios

import app.snapsync.background.IosWake
import app.snapsync.composition.app.AppDevicePorts
import app.snapsync.entry.NoEntryEvents
import app.snapsync.inbound.Log
import app.snapsync.ports.NewEvents
import app.snapsync.ports.ProcessMetrics

/**
 * A production build's adapter set: the root's real adapters as they are — the Compose scene as the UI among them —
 * events created plain, and a launch that always composes. Compiled only WITHOUT
 * `-Psnapsync.rig=true`; a rig build takes the control channel's instead.
 */
internal fun platformAdapters(real: AppDevicePorts, metrics: ProcessMetrics): PlatformAdapters = PlatformAdapters(
    // Until the api stops admitting 0.4, which cannot open an encrypted event's invite (`PENDING_CLEANUPS.md`).
    newEvents = NewEvents.PLAIN,
    ui = real.ui,
    ports = real,
    processMetrics = metrics,
    entryEvents = NoEntryEvents,
    launch = { compose -> compose() },
    bootLines = emptyList(),
)

/** The root's wake: production's [IosWake], over the system's own task scheduler. */
internal fun rootWake(log: Log): IosWake = IosWake(log)
