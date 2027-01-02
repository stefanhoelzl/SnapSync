package app.snapsync.ios

import app.snapsync.composition.app.AppDevicePorts
import app.snapsync.ports.EntryEvents
import app.snapsync.ports.NewEvents
import app.snapsync.ports.ProcessMetrics
import app.snapsync.ports.Ui
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState

/**
 * The adapters a production build and a rig build supply differently — the one place the two builds differ
 * (`docs/architecture.md`, "Platform, runtime identity and containment"). `platformAdapters()` answers it
 * from this module's `src/prod`, or — only under `-Psnapsync.rig=true` — from the control channel's source, which
 * decorates the UI, takes how it creates events from the launch's choice and hands the root the ports its launch-time
 * adapters chose (`docs/control-channel.md`, "Launch-time adapters"). There is no flag and no inert stub in either
 * binary.
 */
internal class PlatformAdapters(
    /** How this build creates events: plain in production, for now ([app.snapsync.ports.BuildInfo.newEvents]). */
    val newEvents: NewEvents,
    /**
     * The platform's UI, as this build registers it: the Compose scene itself in production. Lazy, because the scene
     * reads the process's clock, which this set is built before.
     */
    val ui: Lazy<Ui<UiState, UiIntent>>,
    /** The ports this launch composes over: the root's real adapters in production. */
    val ports: AppDevicePorts,
    /** The platform's reports about this process: the root's real adapter in production, decorated on a rig build. */
    val processMetrics: ProcessMetrics,
    /** Compose the graph at launch — [compose] itself in production; nothing on a rig launch whose adapter choice was refused. */
    val launch: (compose: () -> Unit) -> Unit,
    /**
     * Where the runtime tells each entry point's work: nowhere in production, where its log line is the diagnostic;
     * the control channel's event stream on a rig build.
     */
    val entryEvents: EntryEvents,
    /** What only this build's adapter set knows, logged right after the boot banner: nothing in production. */
    val bootLines: List<String>,
)
