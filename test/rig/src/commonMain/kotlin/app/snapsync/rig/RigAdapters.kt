package app.snapsync.rig

import app.snapsync.inbound.CompositionOnly
import app.snapsync.ports.MetricHandlers
import app.snapsync.ports.ProcessMetricPayload
import app.snapsync.ports.ProcessMetrics
import app.snapsync.ports.Ui
import app.snapsync.ports.UiHandlers
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState
import kotlin.concurrent.Volatile

// The control channel's adapter (`docs/control-channel.md`, "The control channel (`:test:rig`, `:test:control`)"): what
// a rig build's `platformAdapters()` supplies in place of the production ones. A production build contains none of this
// — the source is compiled only under `-Psnapsync.rig=true`.

/**
 * The platform's UI, decorated for the channel: everything [inner] is shown it is still shown, and the channel's
 * `screen.tap` reaches the core as the [UiIntent] a tap would produce, through the same handlers. [inner] is lazy —
 * the root builds this set before the scene it decorates can be built — and is an adapter choice's screen mock where
 * one mocks it (`docs/control-channel.md`, "Launch-time adapters"). Forwarding [inbound] to [inner] is the one
 * registration the composition makes (a rig decorator's forwarding `inbound` counts as the composition's single one).
 * The channel reads the screen here too ([current]): what the app last showed, never the status host, which reading
 * would assemble. Every state it is shown, it also hands [shown] — a device host's world tells it as
 * [app.snapsync.levers.WorldEvent.UiChanged], the screen being real there.
 */
class RigUi(
    private val inner: Lazy<Ui<UiState, UiIntent>>,
    private val shown: (UiState) -> Unit = {},
) : Ui<UiState, UiIntent> {
    private var handlers: UiHandlers<UiState, UiIntent>? = null

    /** What the app last showed; `null` while no screen was built. Written on main, read by the channel's server. */
    @Volatile
    var current: UiState? = null
        private set

    @CompositionOnly
    override fun inbound(handlers: UiHandlers<UiState, UiIntent>) {
        this.handlers = handlers
        inner.value.inbound(handlers)
    }

    override fun show(state: UiState) {
        inner.value.show(state)
        current = state
        shown(state)
    }

    /** `screen.tap`: [intent], as the screen would have handed it over. */
    fun dispatch(intent: UiIntent) =
        checkNotNull(handlers) { "no composition registered for the Ui port — the intent has no receiver" }
            .onIntent.deliver(intent)
}

/**
 * The platform's reports about this process, decorated for the channel: everything [inner] delivers still arrives, and
 * the channel hands over a synthetic report through the same handlers — real ones arrive about once a day.
 */
class RigProcessMetrics(private val inner: ProcessMetrics) : ProcessMetrics {
    private var handlers: MetricHandlers? = null

    @CompositionOnly
    override fun inbound(handlers: MetricHandlers) {
        this.handlers = handlers
        inner.inbound(handlers)
    }

    /** A report, as the platform would have handed it over. */
    fun deliver(payload: ProcessMetricPayload) =
        checkNotNull(handlers) { "no composition registered for the ProcessMetrics port — the report has no receiver" }
            .onReport.deliver(payload)
}
