package app.snapsync.rig

import app.snapsync.inbound.CompositionOnly
import app.snapsync.ports.Ui
import app.snapsync.ports.UiHandlers
import app.snapsync.ui.state.UiIntent
import app.snapsync.ui.state.UiState

// The control channel's adapter (`docs/testing.md`, "The control channel"): what a rig build's `platformAdapters()`
// supplies in place of the production ones. A production build contains none of this — the source is compiled only
// under `-Psnapsync.rig=true`.

/**
 * The platform's UI, decorated for the channel: everything [inner] is shown it is still shown, and the channel's
 * `/user` verbs reach the core as the [UiIntent]s a tap would produce, through the same handlers. [inner] is lazy — the
 * root builds this set before the scene it decorates can be built — and is an adapter choice's screen mock where one mocks
 * it (`docs/testing.md`, "Launch-time adapters"). Forwarding
 * [inbound] to [inner] is the one registration the composition makes (a rig decorator's forwarding `inbound` counts as
 * the composition's single one). Every state it is shown, it also hands [shown] — a device host's world tells it as
 * [app.snapsync.levers.WorldEvent.UiChanged], the screen being real there.
 */
class RigUi(
    private val inner: Lazy<Ui<UiState, UiIntent>>,
    private val shown: (UiState) -> Unit = {},
) : Ui<UiState, UiIntent> {
    private var handlers: UiHandlers<UiState, UiIntent>? = null

    @CompositionOnly
    override fun inbound(handlers: UiHandlers<UiState, UiIntent>) {
        this.handlers = handlers
        inner.value.inbound(handlers)
    }

    override fun show(state: UiState) {
        inner.value.show(state)
        shown(state)
    }

    /** A `/user` verb: [intent], as the screen would have handed it over. */
    fun dispatch(intent: UiIntent) =
        checkNotNull(handlers) { "no composition registered for the Ui port — the intent has no receiver" }
            .onIntent.deliver(intent)
}
