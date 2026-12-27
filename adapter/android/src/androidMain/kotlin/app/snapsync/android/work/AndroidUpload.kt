package app.snapsync.android.work

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import androidx.core.content.edit
import app.snapsync.android.gallery.MediaOriginals
import app.snapsync.android.gallery.MediaStoreResource
import app.snapsync.annotations.Never
import app.snapsync.annotations.NeverAnswers
import app.snapsync.entry.BeforeListen
import app.snapsync.entry.HandlerSlot
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.inbound.Running
import app.snapsync.ports.BackgroundTime
import app.snapsync.ports.BackgroundTimeHold
import app.snapsync.ports.CreateOutcome
import app.snapsync.ports.FinishedTransfer
import app.snapsync.ports.Transfer
import app.snapsync.ports.TransferFailure
import app.snapsync.ports.TransferHandle
import app.snapsync.ports.TransferHandlers
import app.snapsync.ports.TransferNetwork
import app.snapsync.ports.TransferSession
import app.snapsync.ports.TransferSource
import app.snapsync.ports.UploadTarget
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.headers
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.BadContentTypeFormatException
import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.ConnectionPool
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The Android app uploader: each job is an HTTP PUT of a photo's original, streamed
 * straight from MediaStore ([takesResources] — no staged copy), run in this process.
 *
 * Android has no transfer daemon that finishes an upload for a process that is gone, so:
 * - **While any transfer is live, this adapter holds background time** ([BackgroundTime]): leaving the app does not
 *   freeze them. The hold's expiry cancels every live transfer, reported as a failure, retried on a later run.
 * - **A journal** (the adapter's own preferences) names every job created and not yet reported. A job a killed process
 *   left there — the member revoking access in Settings kills it too — is reported FAILED as soon as the core listens,
 *   so its row is retried rather than waiting on a transfer that no longer exists. A large video stopped mid-way
 *   restarts from the beginning on the next run.
 *
 * **A transfer held to unrestricted networks** ([TransferNetwork.UNRESTRICTED_ONLY]) waits,
 * before it sends a byte, until the default network is unmetered and not withheld — the platform holds nothing here
 * (measured on the API 36 emulator, 2026-10-03: an in-process PUT goes out on cellular and metered Wi-Fi alike), so this
 * adapter plays the part `nsurlsessiond` plays on iOS and the core sees the same created-but-unfinished job either way.
 * A wait the background-time hold outlives ends like any other transfer it stops: reported failed, and re-created by a
 * later run — the upload flow's wake for that run asks for an unmetered network.
 *
 * **One transfer at a time** ([MAX_LIVE]); the next create answers [CreateOutcome.LIMIT_EXCEEDED], and the core
 * tops the freed slot up when it ends. A transfer still waiting for an unmetered network holds no slot — it sends
 * nothing — so turning mobile data on lets a transfer that may use it start beside the waiting ones (measured on the
 * API 36 emulator, 2026-11-06: before, the waiting one refused it); every PUT takes a send permit, so a waiting one
 * the network releases still sends one at a time. Parallel streams add no bandwidth, only divide it: four PUTs on a thin uplink
 * each moved a few KB/s, and all four were cut off with nothing landed (Bugsink SNAPSYNC-54, 2026-10-08) — where one
 * at the whole uplink lands a photo, then the next. On a fast link a photo is megabytes, so one stream loses only the
 * per-request handshake between transfers.
 *
 * Every end is reported inline through [TransferHandlers.onFinished], once — from the transfer's completion, not from
 * inside it, so a transfer cancelled before its coroutine ever ran (a leave right after a create, on a busy device)
 * or ended by an exception nothing expected is still reported, and frees its slot and the hold.
 */
@NeverAnswers(
    Never(handler = "onBackgroundEvents"),
    Never(handler = "onEventsDrained"),
    Never(member = "takesResources", answer = "false"),
    Never(member = "endsWithTheProcess", answer = "false"),
)
class AndroidUpload(
    context: Context,
    private val time: BackgroundTime,
    private val log: Log = Log("upload"),
    /** How many transfers run at once. A contract binding enters its cap with fewer photos through the same path. */
    private val maxLive: Int = MAX_LIVE,
    /** The journal's preferences file; a binding names its own, so two instances share one to play a relaunch. */
    journalName: String = JOURNAL,
    /**
     * Returns once the phone is on an unmetered network this app may use — what a held transfer waits for
     * ([awaitUnrestrictedNetwork] on a device).
     */
    private val unrestricted: suspend () -> Unit,
) : TransferSession {

    private val appContext = context.applicationContext
    private val journal = appContext.getSharedPreferences(journalName, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val live = ConcurrentHashMap<String, Live>()

    /** At most [maxLive] transfers send at once — one a returned network released included. */
    private val sends = Semaphore(maxLive)

    /**
     * A connection per transfer, never a pooled one: a streamed body is sent once, so a pooled connection the server
     * has meanwhile closed fails it outright ("unexpected end of stream" — measured against the loopback fixture) where
     * a fresh connection would have carried it. A photo is megabytes; a handshake each is noise.
     */
    private val client = HttpClient(OkHttp) {
        engine { config { connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)) } }
        install(HttpTimeout) { socketTimeoutMillis = SOCKET_TIMEOUT_MILLIS }
    }
    private var hold: BackgroundTimeHold? = null

    private val handlers = HandlerSlot<TransferHandlers>("TransferSession", BeforeListen.Dropped)

    /** A library item is streamed from MediaStore; an encrypted event's sealed file is sent from disk like it. */
    override val takesResources: Boolean = true

    /** Run in this process; [finish] tells an end before the transfer leaves [live]. */
    override val endsWithTheProcess: Boolean = true

    /** Register the core's handlers, then report what a previous process left unfinished — each as a failure. */
    @CompositionOnly
    override fun inbound(handlers: TransferHandlers) {
        this.handlers.set(handlers)
        val orphans = journal.all.keys.filter { tag -> !live.containsKey(tag) }
        for (tag in orphans) {
            log.unlabelled.i(
                "<tag>: its transfer ended with the process that ran it — reported failed, for a retry",
                "tag" of tag,
            )
            finish(tag, TransferFailure("cancelled"))
        }
    }

    override suspend fun create(source: TransferSource, target: UploadTarget, tag: String): CreateOutcome =
        run {
            start(source, target, tag)
        }.also { log.unlabelled.i("upload.create(tag=<tag>) = <it>", "tag" of tag, "it" of it) }

    private fun start(source: TransferSource, target: UploadTarget, tag: String): CreateOutcome {
        val body = when (source) {
            is TransferSource.Resource -> (source.handle as? MediaStoreResource)?.uri?.let(Body::MediaItem)
            // A file that is not there is no job: refused now, never a transfer that fails later.
            is TransferSource.File -> File(source.path).takeIf { it.isFile }?.let { Body.LocalFile(it, source.from) }
        } ?: return CreateOutcome.FAILED.also {
            log.unlabelled.w("<tag>: the source is neither a MediaStore item nor a file here", "tag" of tag)
        }
        pathOf(target.url)
            ?: return CreateOutcome.FAILED.also { log.unlabelled.w("<tag>: the destination is not a URL", "tag" of tag) }
        synchronized(live) {
            // A transfer still waiting for an unmetered network holds no slot: it sends nothing yet.
            if (live.values.count { !it.waitingForNetwork } >= maxLive) return CreateOutcome.LIMIT_EXCEEDED
            // The journal names the transfer, so a process that dies with it reports it at the next listen.
            journal.edit(commit = true) { putBoolean(tag, true) }
            val transfer = Live(tag, waitingForNetwork = target.network == TransferNetwork.UNRESTRICTED_ONLY)
            live[tag] = transfer
            if (live.size == 1) hold = time.begin("uploads", expiresAll)
            transfer.job = scope.launch { transfer.result = transfer.run(body, target) }
                .apply { invokeOnCompletion(transfer::ended) }
        }
        return CreateOutcome.CREATED
    }

    override suspend fun live(): List<Transfer> = live.values.map { Transfer(it, it.tag) }

    /** What the uploads' background-time hold is held for: its expiry stops every live transfer. */
    private val expiresAll = object : Running {
        override fun expire() = expireAll()
    }

    override suspend fun cancel(transfer: Transfer) {
        (transfer.handle as? Live)?.job?.cancel()
    }

    /** The hold's time is up: stop every transfer; each reports its own failure. */
    private fun expireAll() {
        log.unlabelled.i(
            "background time is up — <live.size> transfer(s) stopped, to restart on a later run",
            "live.size" of live.size,
        )
        live.values.forEach { it.job?.cancel() }
    }

    /** Report [tag]'s end once: persisted by the core inline, then dropped from the journal and the live set. */
    private fun finish(tag: String, error: TransferFailure?) {
        run {
            handlers.orNull("$tag's end")?.onFinished?.deliver(FinishedTransfer(tag, error))
        }.also { log.unlabelled.d("upload.didComplete", "tag" of tag, "error" of error) }
        journal.edit(commit = true) { remove(tag) }
        synchronized(live) {
            live.remove(tag)
            if (live.isEmpty()) {
                hold?.end()
                hold = null
            }
        }
    }

    /** One transfer this process runs. */
    private inner class Live(val tag: String, waitingForNetwork: Boolean) : TransferHandle {
        var job: Job? = null

        /** Whether it still waits for an unmetered network — sending nothing, holding no slot. */
        @Volatile
        var waitingForNetwork: Boolean = waitingForNetwork
            private set

        /** What [run] answered, read by [ended] once the job completes normally. */
        @Volatile
        var result: TransferFailure? = null

        /** The transfer's own outcome: `null` for a success. A cancellation is not caught here — [ended] tells it. */
        suspend fun run(body: Body, target: UploadTarget): TransferFailure? = try {
            if (waitingForNetwork) awaitUnrestricted()
            val status = sends.withPermit { put(body, target) }
            if (status in 200..299) null else TransferFailure("http:$status")
        } catch (e: IOException) {
            log.unlabelled.i(
                "<tag>: the transfer broke: <value>: <e.message>",
                "tag" of tag,
                "value" of (e::class.simpleName),
                "e.message" of e.message,
            )
            TransferFailure("network")
        } catch (e: SecurityException) {
            TransferFailure("the photo can no longer be read: ${e.message}")
        } catch (e: IllegalStateException) {
            TransferFailure("${e::class.simpleName}: ${e.message}")
        }

        /**
         * The job completed — exactly once, however it ended: [run]'s answer, or stopped (a leave's cancel, the hold's
         * expiry — before the body started too, when it never runs at all), or an exception [run] does not expect.
         */
        fun ended(cause: Throwable?) {
            val error = when (cause) {
                null -> result
                is CancellationException -> TransferFailure("cancelled")
                else -> TransferFailure("${cause::class.simpleName}: ${cause.message}")
            }
            if (error != null) log.unlabelled.i("<tag>: failed (<error>)", "tag" of tag, "error" of error)
            finish(tag, error)
        }

        private suspend fun awaitUnrestricted() {
            log.unlabelled.i("<tag>: held for an unmetered network", "tag" of tag)
            unrestricted()
            waitingForNetwork = false
        }

        private suspend fun put(body: Body, target: UploadTarget): Int {
            val (open, length) = when (body) {
                is Body.MediaItem -> {
                    val original = MediaOriginals.of(appContext, body.uri)
                    val length = appContext.contentResolver.openAssetFileDescriptor(original, "r")
                        ?.use { it.length.takeIf { size -> size != AssetFileDescriptor.UNKNOWN_LENGTH } }
                    val opener: () -> InputStream = {
                        appContext.contentResolver.openInputStream(original) ?: throw IOException("the media provider opened no stream")
                    }
                    opener to length
                }
                // A resumed upload sends the file's rest (`docs/architecture.md`, "Resumable uploads").
                is Body.LocalFile -> ({ body.file.inputStream().also { it.skipFully(body.from) } } as () -> InputStream) to
                    body.file.length() - body.from
            }
            val response = client.put(target.url) {
                // The type rides on the body: Ktor refuses a Content-Type or Content-Length set as a plain header.
                headers {
                    target.headers.filterKeys { !it.equals(CONTENT_TYPE, true) && !it.equals(CONTENT_LENGTH, true) }
                        .forEach { (name, value) -> append(name, value) }
                }
                setBody(
                    Stream(
                        open,
                        length,
                        target.headers.entries.firstOrNull { it.key.equals(CONTENT_TYPE, true) }?.value,
                    ),
                )
            }
            return response.status.value.also {
                if (!response.status.isSuccess()) {
                    log.unlabelled.w(
                        "<tag>: the server answered <it>",
                        "tag" of tag,
                        "it" of it,
                    )
                }
            }
        }
    }

    /**
     * What a transfer sends: a library item's original, or a file on this device's disk (an encrypted event's) from
     * byte [LocalFile.from] on.
     */
    private sealed interface Body {
        class MediaItem(val uri: Uri) : Body
        class LocalFile(val file: File, val from: Long) : Body
    }

    /** The source's bytes as a request body, read as they are sent. */
    private class Stream(
        private val open: () -> InputStream,
        length: Long?,
        type: String?,
    ) : OutgoingContent.WriteChannelContent() {
        override val contentLength: Long? = length
        override val contentType: ContentType? = type?.let {
            try {
                ContentType.parse(it)
            } catch (_: BadContentTypeFormatException) {
                null
            }
        }

        override suspend fun writeTo(channel: ByteWriteChannel) {
            open().use {
                val buffer = ByteArray(CHUNK)
                while (true) {
                    val read = it.read(buffer)
                    if (read < 0) break
                    channel.writeFully(buffer, 0, read)
                }
            }
        }
    }

    private companion object {
        /** Skip exactly [count] bytes — `skip` may skip fewer, and an early end must fail the transfer, not shorten it. */
        fun InputStream.skipFully(count: Long) {
            var left = count
            while (left > 0) {
                val skipped = skip(left)
                if (skipped <= 0) {
                    if (read() < 0) throw IOException("the file ended before byte $count")
                    left--
                } else {
                    left -= skipped
                }
            }
        }

        const val JOURNAL = "upload_journal"
        const val MAX_LIVE = 1
        const val CHUNK = 64 * 1024
        const val SOCKET_TIMEOUT_MILLIS = 60_000L
        const val CONTENT_TYPE = "Content-Type"
        const val CONTENT_LENGTH = "Content-Length"
    }
}

/** The path of [url], or `null` when it is no URI. */
private fun pathOf(url: String): String? = try {
    URI(url).rawPath
} catch (_: URISyntaxException) {
    null
}
