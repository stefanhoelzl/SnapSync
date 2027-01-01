package app.snapsync.android.link

import android.content.Context
import android.content.Intent
import app.snapsync.annotations.PlatformEntry
import app.snapsync.entry.BeforeListen
import app.snapsync.entry.HandlerSlot
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.ports.LinkDelivery
import app.snapsync.ports.LinkHandlers
import app.snapsync.ports.Links
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Android [Links]: the intent an App Link opens the activity with — at its creation (a
 * cold start, or an activity the platform recreated) and in `onNewIntent` (a running, single-top activity). The
 * activity forwards each intent whole.
 *
 * It answers the one platform question — is this a VIEW of a web URL — and hands the URI over raw, `toString()` of the
 * intent's data, so the FRAGMENT an event link carries its payload in (`/join#v=3&d=…`) reaches the core unchanged;
 * whether it is an event link, and what opening one does, is the core's. Every other intent is delivered as what it
 * is — a VIEW carrying no URI, or another intent named by its action (the launcher's `MAIN`) — so a device log tells
 * "started with no link" from "never started".
 *
 * An installation may carry an invite too, which Play keeps ([AndroidInstallReferrer]). It is asked for as the first
 * screen of the process is created, and only once the links are listened to: a background start (a push, a work) has no
 * screen to open the join screen on, and a process that listens elsewhere must not use the invite up.
 */
class AndroidLinks internal constructor(private val log: Log, private val installed: AndroidInstallReferrer) : Links {
    constructor(context: Context, log: Log) : this(log, AndroidInstallReferrer(context, Log("InstallReferrer")))

    private val handlers = HandlerSlot<LinkHandlers>("Links", BeforeListen.Logged(log))

    /** Whether this process has asked for the installation's invite. */
    private val askedInstalled = AtomicBoolean(false)

    @CompositionOnly
    override fun inbound(handlers: LinkHandlers) = this.handlers.set(handlers)

    /**
     * A screen was created, with [intent]. A [restored] activity (a rotation, a process the platform brought back)
     * carries the intent it was FIRST started with, already delivered then — so it is not delivered again.
     */
    @PlatformEntry
    fun deliverCreated(intent: Intent?, restored: Boolean) {
        if (!restored) deliverIntent("onCreate", intent)
        handlers.orNull("the first screen", BeforeListen.Dropped)?.let(::askInstalled)
    }

    /** The referrer a Google Play install carried, raw: whether it is an invite is the core's. */
    private fun askInstalled(heard: LinkHandlers) {
        if (!askedInstalled.compareAndSet(false, true)) return
        installed.deliverOnce { heard.onLink.deliver(LinkDelivery.InstallReferrer(INSTALL_REFERRER_HOOK, it)) }
    }

    /** The intent the activity was started or re-delivered with, through [hook]'s path. */
    @PlatformEntry
    fun deliverIntent(hook: String, intent: Intent?) =
        run {
            deliver(deliveryOf(hook, intent))
        }.also {
            log.unlabelled.i(
                "<hook>(action=<value> data=<value2>)",
                "hook" of hook,
                "value" of (intent?.action),
                "value2" of (intent?.data != null),
            )
        }

    private fun deliver(delivery: LinkDelivery) {
        handlers.orNull("a link through ${delivery.hook}")?.onLink?.deliver(delivery)
    }
}

/** The hook a Play-carried invite is delivered on — named in the log only. */
private const val INSTALL_REFERRER_HOOK = "installReferrer"

/** What [intent] opened the app with: a VIEW of a web URL is a link; a VIEW with no URI carries none; the rest is not one. */
private fun deliveryOf(hook: String, intent: Intent?): LinkDelivery {
    val url = intent?.data?.toString()
    val view = intent?.action == Intent.ACTION_VIEW
    return when {
        view && url == null -> LinkDelivery.NoUrl(hook)
        view && url != null && (url.startsWith("https://") || url.startsWith("http://")) -> LinkDelivery.Link(hook, url)
        else -> LinkDelivery.NotALink(hook, intent?.action)
    }
}
