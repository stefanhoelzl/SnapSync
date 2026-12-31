package app.snapsync.android

import app.snapsync.android.link.AndroidInstallReferrer
import app.snapsync.composition.app.AppDevicePorts
import app.snapsync.entry.NoEntryEvents
import app.snapsync.inbound.Log
import app.snapsync.ports.NewEvents

/**
 * A production build's adapter set: the root's real adapters as they are — the Compose screen as the UI among them —
 * events created plain. Compiled only WITHOUT
 * `-Psnapsync.rig=true`; the rig build composes over an adapter choice of real and mocked systems instead. Its crash
 * reporter is the real one, which starts only on a build that carries a destination — a distributed one. It reads the
 * invite a Play install carried, through the real links adapter.
 */
internal fun platformAdapters(root: SnapSyncRoot, real: AppDevicePorts): PlatformAdapters = PlatformAdapters(
    // Until the api stops admitting 0.4, which cannot open an encrypted event's invite (`PENDING_CLEANUPS.md`).
    newEvents = NewEvents.PLAIN,
    ui = real.ui,
    ports = real,
    entryEvents = NoEntryEvents,
    bootLines = listOf("[boot] adapters = all real"),
    afterLaunch = {},
    installReferrer = {
        AndroidInstallReferrer(root.application, root.links, Log("InstallReferrer")).deliverOnce()
    },
)
