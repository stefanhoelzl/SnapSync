package app.snapsync.android

import app.snapsync.composition.app.AppDevicePorts
import app.snapsync.ports.EntryEvents
import app.snapsync.ports.NewEvents
import app.snapsync.ports.Ui
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState

/**
 * The adapters a production build and a rig build supply differently — the one place the two builds differ
 * (`docs/architecture.md`, "A build-time-only module is contained by compilation"). `platformAdapters()` answers it from
 * this module's `src/prod`, or — only under `-Psnapsync.rig=true` — from the control channel's source. There is no flag
 * and no inert stub in either binary.
 */
internal class PlatformAdapters(
    /** How this build creates events: plain in production, for now ([app.snapsync.ports.BuildInfo.newEvents]). */
    val newEvents: NewEvents,
    /** The platform's UI, as this build registers it — decorated for the channel on a rig build. */
    val ui: Lazy<Ui<UiState, UiIntent>>,
    /** The ports this launch composes over. */
    val ports: AppDevicePorts,
    /**
     * Where the runtime tells each entry point's work: nowhere in production, where its log line is the diagnostic;
     * the control channel's event stream on a rig build.
     */
    val entryEvents: EntryEvents,
    /** What only this build's adapter set knows, logged right after the boot banner. */
    val bootLines: List<String>,
    /** What this build starts once the root has composed — the control channel, on a rig build. */
    val afterLaunch: () -> Unit,
    /**
     * Asks Play for the invite this installation carried — the production build's
     * `AndroidInstallReferrer`; nothing on a rig build, which Play never installed and whose links may be mocked. Run
     * once per process, as the first screen is created.
     */
    val installReferrer: () -> Unit,
)
