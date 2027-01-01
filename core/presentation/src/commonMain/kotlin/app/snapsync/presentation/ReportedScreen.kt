package app.snapsync.presentation

import app.snapsync.ui.state.JoinedSurface
import app.snapsync.ui.state.Layer
import app.snapsync.ui.state.UiState

/**
 * What the member was looking at when they sent a report, as its reader is told — the surface's name, and the join
 * phase where there is one: a gate stuck on `LoadFailed` is a different report from one parked on `Ready`.
 *
 * Deliberately coarse. It carries no event id or user data — those are already in the state section, in a field that
 * says what they are — and it names code, so it is never shown on a screen and never translated.
 */
@Suppress("HardCodedUiText") // names code, in a bug report
internal object ReportedScreen {
    fun of(state: UiState): String = when (val layer = state.layer) {
        is Layer.JoiningEvent -> "JoiningEvent:${layer.phase.screenName}"
        is Layer.Joined -> joined(layer)
        is Layer.CreateEvent -> "CreateEvent"
        Layer.CreatingEvent -> "CreatingEvent"
        is Layer.UpdateRequired -> "UpdateRequired"
        is Layer.MembershipUnreadable -> "MembershipUnreadable"
    }

    /** The settings sheet covers the joined layer, a pending switch's dialog included. */
    private fun joined(layer: Layer.Joined): String {
        val switch = layer.pendingSwitch
        return when {
            layer.surface is JoinedSurface.Reconfigure -> "Reconfigure"
            switch == null -> "Joined"
            else -> "Switch:${switch.phase.screenName}"
        }
    }
}
