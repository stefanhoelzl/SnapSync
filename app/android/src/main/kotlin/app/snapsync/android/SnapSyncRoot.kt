package app.snapsync.android

import android.app.Application
import app.snapsync.android.attest.AndroidDeviceIntegrity
import app.snapsync.android.backend.androidHttpClient
import app.snapsync.android.buildinfo.AndroidBuildInfo
import app.snapsync.android.crypto.AndroidCrypto
import app.snapsync.android.dates.AndroidDateFormatting
import app.snapsync.android.device.AndroidDeviceConditions
import app.snapsync.android.download.AndroidDownload
import app.snapsync.android.gallery.AndroidGallery
import app.snapsync.android.link.AndroidLinks
import app.snapsync.android.logging.AndroidThreadLabel
import app.snapsync.android.logging.FileLogSink
import app.snapsync.android.logging.LogcatSink
import app.snapsync.android.network.AndroidNetworkMonitor
import app.snapsync.android.network.awaitUnrestrictedNetwork
import app.snapsync.android.permission.AndroidPhotoPermission
import app.snapsync.android.process.AndroidProcessInfo
import app.snapsync.android.push.AndroidPushNotifications
import app.snapsync.android.push.FirebaseConfig
import app.snapsync.android.scene.AndroidLifecycle
import app.snapsync.android.scene.AndroidUi
import app.snapsync.android.scene.ForegroundActivity
import app.snapsync.android.storage.AndroidDatabases
import app.snapsync.android.storage.AndroidFiles
import app.snapsync.android.storage.AndroidPlatformDeviceId
import app.snapsync.android.storage.AndroidPreferences
import app.snapsync.android.storage.AndroidSecureStore
import app.snapsync.android.systemui.AndroidSystemUi
import app.snapsync.android.upload.AndroidExtensionRegistry
import app.snapsync.android.work.AndroidBackgroundTime
import app.snapsync.android.work.AndroidUpload
import app.snapsync.android.work.AndroidWake
import app.snapsync.annotations.PlatformEntry
import app.snapsync.composition.app.AppDevicePorts
import app.snapsync.composition.app.AppGraph
import app.snapsync.composition.app.ComposedApp
import app.snapsync.composition.app.ScreenClockGraph
import app.snapsync.composition.app.composeApp
import app.snapsync.composition.process.ProcessPorts
import app.snapsync.dates.DateLocales
import app.snapsync.http.KtorHttpTransport
import app.snapsync.inbound.Field.Companion.of
import app.snapsync.inbound.Log
import app.snapsync.metrics.NoProcessMetrics
import app.snapsync.presentation.CutoffFormatter
import app.snapsync.presentation.StatusContainerHost
import app.snapsync.scheduling.RootScopeFailures
import app.snapsync.sentry.SentryCrashReporter
import app.snapsync.time.SystemClock
import app.snapsync.ui.components.DateFormatter
import app.snapsync.ui.components.ScreenDates
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * **The Android composition root** (`docs/architecture.md`, "The composition layer"): ONE per process, built in
 * `Application.onCreate` — the shared host composition (`composeApp`, whose first act sets the process up) over the
 * ports this build's adapter set hands back ([platformAdapters]) and nothing else. Android runs the activity,
 * the workers and the push service in this one process, so they are all entry ports on this one
 * composition; there is no second root.
 *
 * Nothing is forced at construction that a background start must not build: the core and every service are lazy, and
 * the status host is assembled only when an activity pulls the screen ([AndroidUi.content]) — a process a worker starts
 * builds no UI.
 */
class SnapSyncRoot(internal val application: Application) {

    private val log = Log("SnapSyncRoot")

    /** The process's foreground life. `internal` so a rig build's `os` service delivers through it. */
    internal val lifecycle: AndroidLifecycle by lazy { AndroidLifecycle() }

    /** The links the activity is opened with. `internal` so the activity, and a rig build's `os` service, deliver them. */
    internal val links: AndroidLinks by lazy { AndroidLinks(log) }

    /** The screen an activity pulls. */
    internal val ui: AndroidUi by lazy { AndroidUi(screenDates, log) }

    /** The process's date formatting as the screen renders through it — over the `DateFormatting` port. */
    private val screenDates: ScreenDates by lazy {
        ScreenDates { tag -> DateFormatter(DateLocales.forScreen(ports.dateFormatting.value, tag)::format) }
    }

    /**
     * The process's ONE cutoff formatter: the zone read once from the process's clock; the
     * status host reduces with it and the screen renders with it.
     */
    private val cutoffFormatter: CutoffFormatter by lazy {
        ScreenClockGraph(ports.clock.value, ports.clock.value.timeZone()).formatter
    }

    /**
     * The activity the member is looking at, tracked from the process's start so a system surface — the permission
     * dialog, the share sheet — has something to present from, and a return from Settings re-reads the photo grant.
     */
    private val foreground = ForegroundActivity(application)

    /** The photo grant, and the dialog and selection sheet that change it. */
    private val photoPermission: AndroidPhotoPermission by lazy { AndroidPhotoPermission(application, foreground) }

    /** The Firebase project this build's pushes come from — the resolved deployment's public values. */
    private val firebase = FirebaseConfig(
        projectId = BuildConfig.FIREBASE_PROJECT_ID,
        applicationId = BuildConfig.FIREBASE_APPLICATION_ID,
        apiKey = BuildConfig.FIREBASE_API_KEY,
        senderId = BuildConfig.FIREBASE_SENDER_ID,
    )

    /** This process's REAL adapters — the systems Android has one for — each built on first use. */
    private val real: AppDevicePorts = AppDevicePorts(
        clock = lazyOf(SystemClock),
        crypto = lazy { AndroidCrypto() },
        files = lazy { AndroidFiles(application) },
        databases = lazy { AndroidDatabases(application) },
        preferences = lazy { AndroidPreferences(application) },
        secureStore = lazy { AndroidSecureStore(application) },
        // ANDROID_ID, as a v5 UUID: it survives a reinstall, so a first mint adopts it.
        platformDeviceId = lazy { AndroidPlatformDeviceId(application) },
        integrity = lazy { AndroidDeviceIntegrity() },
        // Plain HTTP over OkHttp; the backend's protocol — base, version, credential — is the core's gateway.
        http = lazy { KtorHttpTransport(androidHttpClient()) },
        lifecycle = lazy { lifecycle },
        links = lazy { links },
        ui = lazy { ui },
        gallery = lazy { AndroidGallery(application, photoPermission, scope) },
        systemUi = lazy { AndroidSystemUi(application, foreground) },
        extensionRegistry = lazyOf(AndroidExtensionRegistry),
        wake = lazy { AndroidWake(application) },
        backgroundTime = lazy { AndroidBackgroundTime(application) },
        // Its transfers hold this launch's background time — the real one, or the mock a rig launch chose.
        uploadSession = lazy {
            AndroidUpload(application, ports.backgroundTime.value, unrestricted = awaitUnrestrictedNetwork(application))
        },
        download = lazy { AndroidDownload(application) },
        pushNotifications = lazy { AndroidPushNotifications(application, firebase) },
        processInfo = lazy { AndroidProcessInfo() },
        // The default network and whether Android blocks it for this app.
        network = lazy { AndroidNetworkMonitor(application) },
        // Battery Saver, the standby bucket, the battery and the thermal status — read only for a bug report.
        deviceConditions = lazy { AndroidDeviceConditions(application) },
        // The crash-reporting seat both platforms share. It starts only when the build carries a destination — a
        // distributed one — and is never touched otherwise.
        crashReporter = lazy { SentryCrashReporter() },
        // ICU's CLDR data: how a date reads on the screen (`docs/architecture.md`, "Localization").
        dateFormatting = lazy { AndroidDateFormatting() },
    )

    /** The adapters that differ between a production and a rig build, chosen at BUILD time. */
    private val adapters: PlatformAdapters = platformAdapters(this, real)

    private val ports: AppDevicePorts get() = adapters.ports

    /** This process's per-process ports — set up by the composition as its first act. */
    private val processPorts: ProcessPorts by lazy {
        ProcessPorts(
            crashReporter = ports.crashReporter.value,
            processMetrics = NoProcessMetrics,
            logSinks = listOf(LogcatSink(), FileLogSink.forApp(application)),
            files = ports.files.value,
            clock = ports.clock.value,
            crypto = ports.crypto.value,
            threadLabel = AndroidThreadLabel(),
            entryEvents = adapters.entryEvents,
            build = AndroidBuildInfo(
                appVersion = BuildConfig.APP_VERSION,
                buildNumber = BuildConfig.VERSION_CODE.toString(),
                uploadHost = BuildConfig.UPLOAD_BASE,
                // An FCM token belongs to the Firebase project that issued it: that project is its push environment.
                pushEnvironment = firebase.projectId,
                playStoreUrl = BuildConfig.PLAY_STORE_URL,
                processId = application.packageName,
                dsn = BuildConfig.SENTRY_DSN,
                reporterEnvironment = BuildConfig.SENTRY_ENVIRONMENT,
                newEvents = adapters.newEvents,
            ),
        )
    }

    // The app-scope error boundary (`RootScopeFailures`). The main lane: the composition's, as on iOS.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + RootScopeFailures())

    /** The core AND the status host over it, from the shared host composition. */
    private val composed: ComposedApp by lazy {
        composeApp(
            scope = scope,
            lane = Dispatchers.Main,
            // The CPU lane: presentation reduces on the platform's pool, off the composition lane.
            reduction = Dispatchers.Default,
            cutoffFormatter = cutoffFormatter,
            // The app's uploader transport is the only uploader Android has (no OS-driven tier).
            ports = ports.appPorts(processPorts, adapters.ui.value),
        ).also { adapters.bootLines.forEach { line -> log.unlabelled.i("boot", "line" of line) } }
    }

    /** The composed core. `internal` for a rig build's channel, which reaches it as a thunk. */
    internal val app: AppGraph get() = composed.core

    /** The status host, assembled on first touch. `internal` for a rig build's channel. */
    internal val host: StatusContainerHost get() = composed.host

    /** Asked at most once per process — the lazy is the once — from the first screen's creation. */
    private val installReferrer: Unit by lazy { adapters.installReferrer() }

    /**
     * **A screen was created** — called by the activity's `onCreate`. The first one in this process asks Play for the
     * invite the installation carried: from a screen, so a background start (a push, a work) never consumes it with
     * nothing to open the join screen on.
     */
    @PlatformEntry
    fun onScreenCreated() {
        installReferrer
    }

    /**
     * **Compose the graph** — called from `Application.onCreate`, on the main thread: composing registers every entry
     * port's handlers, the lifecycle's process observer among them, before any activity can resume.
     */
    @PlatformEntry
    fun onLaunch() {
        composed
        adapters.afterLaunch()
        log.unlabelled.i("onLaunch")
    }
}
