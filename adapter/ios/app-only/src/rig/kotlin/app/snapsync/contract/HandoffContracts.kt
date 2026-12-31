@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package app.snapsync.contract

import app.snapsync.background.SystemBackgroundTimeApi
import app.snapsync.config.IosBuildInfo
import app.snapsync.config.osCarriesOsDrivenUpload
import app.snapsync.contracts.AppSettingsContract
import app.snapsync.contracts.AppSettingsState
import app.snapsync.contracts.BackgroundTimeContract
import app.snapsync.contracts.Binding
import app.snapsync.contracts.BindingKind
import app.snapsync.contracts.CONTRACT_REFUSED
import app.snapsync.contracts.CallLog
import app.snapsync.contracts.Contract
import app.snapsync.contracts.Entered
import app.snapsync.contracts.ExtensionRegistryContract
import app.snapsync.contracts.Host
import app.snapsync.contracts.InAppContract
import app.snapsync.contracts.LinkOpenerContract
import app.snapsync.contracts.LinkOpenerState
import app.snapsync.contracts.Recorder
import app.snapsync.contracts.Replayer
import app.snapsync.contracts.SharePresenterState
import app.snapsync.contracts.ShownSettings
import app.snapsync.contracts.WakeContract
import app.snapsync.contracts.proxy.recorded
import app.snapsync.contracts.recordingName
import app.snapsync.contracts.render
import app.snapsync.contracts.run
import app.snapsync.gallery.currentPhotoPermission
import app.snapsync.link.RefusalFacts
import app.snapsync.link.SystemUrlOpenerApi
import app.snapsync.link.UrlOpenerApi
import app.snapsync.logging.documentsDirectory
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.NewEvents
import app.snapsync.ports.SystemUi
import app.snapsync.systemui.IosSystemUi
import kotlinx.coroutines.delay
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSISO8601DateFormatter
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.UIKit.UIApplication
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch

/*
 * The hand-off ports' contract bindings on iOS (`docs/architecture.md`): `LinkOpenerContract` recorded on a
 * device and replayed on every CI build, both hand-off contracts run live in the simulator app.
 *
 * Compiled into this module's `iosMain` only under `-Psnapsync.rig=true`, and into `iosTest` otherwise — one
 * file, so the recorder and the replayer cannot spell a call differently.
 */

private fun call(url: NSURL): String = "openURL:options:completionHandler:(url=${url.absoluteString} options={})"

private fun afterRefusalCall(url: NSURL): String =
    "applicationState+canOpenURL+connectedScenes.activationState(url=${url.absoluteString})"

/** How a recording spells iOS's answers after a refusal: `applicationState=0 canOpenURL=true scenes=0,2`. */
private fun RefusalFacts.recorded(): String =
    "applicationState=$applicationState canOpenURL=$canOpen scenes=${sceneStates.joinToString(",")}"

/** The recorded spelling read back; a line in any other shape fails the replay naming it. */
private fun refusalFactsOf(answer: String): RefusalFacts {
    val parts = answer.split(" ").associate { it.substringBefore("=") to it.substringAfter("=") }
    fun part(name: String) = parts[name] ?: error("'$answer' records no $name")
    return RefusalFacts(
        applicationState = part("applicationState").toLong(),
        canOpen = part("canOpenURL").toBooleanStrict(),
        sceneStates = part("scenes").split(",").filter { it.isNotEmpty() }.map { it.toLong() },
    )
}

/** Passes every call to [real] and records it, with iOS's answer, in the clause block [recorder] has open. */
internal class RecordingUrlOpenerApi(private val real: UrlOpenerApi, private val recorder: Recorder) : UrlOpenerApi {
    override fun open(url: NSURL, completion: (Boolean) -> Unit) =
        real.open(url) { opened ->
            recorder.record(call(url), "$opened")
            completion(opened)
        }

    override fun afterRefusal(url: NSURL, completion: (RefusalFacts) -> Unit) =
        real.afterRefusal(url) { facts ->
            recorder.record(afterRefusalCall(url), facts.recorded())
            completion(facts)
        }
}

/** Answers every call from one clause's recorded block, exactly and in order. */
internal class ReplayingUrlOpenerApi(private val replayer: Replayer) : UrlOpenerApi {
    override fun open(url: NSURL, completion: (Boolean) -> Unit) =
        completion(replayer.answer(call(url)).toBooleanStrict())

    override fun afterRefusal(url: NSURL, completion: (RefusalFacts) -> Unit) =
        completion(refusalFactsOf(replayer.answer(afterRefusalCall(url))))
}

internal const val SIM_APP_UNREACHABLE_CLAIMED =
    "opening a URL another app claims backgrounds the app under test mid-run; this state is recorded on a device"

/**
 * The real [IosSystemUi] in the app on a device, recording its `openURL` call and iOS's answer. Replayed on
 * every CI build by `IosLinkOpenerReplayContractTest`.
 */
internal class DeviceLinkOpenerBinding(private val recorder: Recorder) : Binding<LinkOpenerState, SystemUi> {
    override val host = Host.IOS_DEVICE_APP
    override val kind = BindingKind.Live
    override val adapter = IosSystemUi::class
    override val reaches = setOf(LinkOpenerState.CLAIMED, LinkOpenerState.UNCLAIMED)

    override fun create(state: LinkOpenerState, clauseId: String, log: CallLog): Entered<SystemUi> {
        if (state !in reaches) return Entered.Unreachable("recorded with the browser allowed")
        recorder.open(clauseId)
        return Entered.Ready(IosSystemUi(RecordingUrlOpenerApi(SystemUrlOpenerApi, recorder)).recorded(log))
    }
}

/**
 * The real [IosSystemUi] in the app on a device whose browser a person withheld (Screen Time → Content & Privacy →
 * Allowed Apps → Safari off), recording the refused `openURL` and what iOS says of itself after it. Replayed on every
 * CI build by `IosLinkOpenerReplayContractTest`.
 */
internal class DeviceLinkOpenerRestrictedBinding(private val recorder: Recorder) : Binding<LinkOpenerState, SystemUi> {
    override val host = Host.IOS_DEVICE_APP
    override val kind = BindingKind.Live
    override val adapter = IosSystemUi::class
    override val precondition = "BROWSER_RESTRICTED"
    override val reaches = setOf(LinkOpenerState.RESTRICTED)

    override fun create(state: LinkOpenerState, clauseId: String, log: CallLog): Entered<SystemUi> {
        if (state !in reaches) return Entered.Unreachable("recorded with the browser withheld")
        recorder.open(clauseId)
        return Entered.Ready(IosSystemUi(RecordingUrlOpenerApi(SystemUrlOpenerApi, recorder)).recorded(log))
    }
}

/**
 * The link opener, recorded under the browser condition the person running it states — no app can read whether Screen
 * Time withholds the browser, so it is a precondition of the run (`docs/architecture.md`, "An authorization the process
 * cannot give itself is a precondition of the run"): no `browser` parameter, or `allowed`, records the ordinary run;
 * `restricted` the run with Safari withheld.
 */
private fun recordLinkOpener(params: Map<String, String>): String = when (params["browser"]) {
    null, "allowed" -> recordAppOnDevice(LinkOpenerContract, null) { DeviceLinkOpenerBinding(it) }
    "restricted" -> recordAppOnDevice(LinkOpenerContract, null, BROWSER_RESTRICTED) {
        DeviceLinkOpenerRestrictedBinding(it)
    }
    else ->
        CONTRACT_REFUSED +
            "state the browser's condition: no ?browser, or ?browser=allowed (Safari allowed), or ?browser=restricted " +
            "(Screen Time → Content & Privacy → Allowed Apps → Safari off).\n"
}

private const val BROWSER_RESTRICTED = "BROWSER_RESTRICTED"

/** How a recording names the binding's reading of the screen: has the app left the front. */
internal const val LEFT_THE_FRONT = "appLeftTheFront()"

/**
 * The real [IosSystemUi] in the app on a device, recording its `openURL` call, iOS's answer, and the binding's reading
 * of the screen. iOS offers an app no read of which app is in front; what it shows is this app leaving the front once it
 * asked iOS for its own Settings page, and iOS answering that open as done — the page is what came up. `leave` waits
 * for the person to come back to the app, holding background time so the run outlives the trip. Replayed on every CI
 * build by `IosAppSettingsReplayContractTest`.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class DeviceAppSettingsBinding(private val recorder: Recorder) : Binding<AppSettingsState, ShownSettings> {
    override val host = Host.IOS_DEVICE_APP
    override val kind = BindingKind.Live
    override val adapter = IosSystemUi::class
    override val reaches = setOf(AppSettingsState.SHOWABLE)

    override fun create(state: AppSettingsState, clauseId: String, log: CallLog): Entered<ShownSettings> {
        recorder.open(clauseId)
        val hold = holdBackgroundTime()
        // iOS answers an open later; a read waits for it, so the recording holds the answer before the screen it led to,
        // as a replay — which answers at once — reads them.
        val unanswered = AtomicInt(0)
        val recording = RecordingUrlOpenerApi(SystemUrlOpenerApi, recorder)
        val opener = object : UrlOpenerApi by recording {
            override fun open(url: NSURL, completion: (Boolean) -> Unit) {
                unanswered.incrementAndFetch()
                recording.open(url) { opened ->
                    unanswered.decrementAndFetch()
                    completion(opened)
                }
            }
        }
        return Entered.Ready(
            ShownSettings(
                ui = IosSystemUi(opener).recorded(log),
                settingsInFront = {
                    while (unanswered.load() > 0) delay(POLL_MILLIS)
                    appInBackground().also { recorder.record(LEFT_THE_FRONT, "$it") }
                },
                leave = { while (appInBackground()) delay(POLL_MILLIS) },
            ),
            dispose = { releaseBackgroundTime(hold) },
        )
    }

    private companion object {
        const val POLL_MILLIS = 250L
    }
}

/**
 * This module's contracts the rig can run on a device, by name — `contract.run(<name>)`. Each answers with the
 * recording to commit verbatim at `test/contracts/recordings/<name>.rec`, the name its header's `contract`,
 * `host` and (where declared) `grant` lines spell ([recordingName]).
 *
 * [refusal] is the rig's precondition for a run that rewrites durable OS state: the registration contract's
 * full-grant run disables and re-enables the extension, which wipes every in-flight upload job, so it is
 * refused while a membership could own one. It answers the reason, or `null` to proceed.
 */
fun appDeviceContracts(refusal: () -> String? = { null }): List<InAppContract> = listOf(
    InAppContract(LinkOpenerContract.name, Host.IOS_DEVICE_APP) { params -> recordLinkOpener(params) },
    InAppContract(WakeContract.name, Host.IOS_DEVICE_APP) { recordScheduler() },
    InAppContract(AppSettingsContract.name, Host.IOS_DEVICE_APP) {
        recordAppOnDevice(AppSettingsContract, null) { DeviceAppSettingsBinding(it) }
    },
    InAppContract(ExtensionRegistryContract.name, Host.IOS_DEVICE_APP) { recordRegistry(refusal) },
    InAppContract(BackgroundTimeContract.name, Host.IOS_DEVICE_APP) { recordBackgroundTimeExpiry() },
) + relaunchContracts() + downloadRelaunchContracts() + metricsContracts()

/**
 * Runs the registration contract on an OS without the mechanism, or else under the grant this process holds — the
 * grant is a precondition of the run, not something a binding can enter (`docs/architecture.md`, "An authorization
 * the process cannot give itself is a precondition of the run") — so a person switches it in Settings between the two
 * recordings.
 */
private fun recordRegistry(refusal: () -> String?): String = if (!osCarriesOsDrivenUpload()) {
    // Below 26.1 the registration selector does not exist: the grant decides nothing, and nothing may call it.
    recordAppOnDevice(ExtensionRegistryContract, null, BELOW_IOS_26_1) { DeviceRegistryNoMechanismBinding(it) }
} else {
    recordRegistryUnderGrant(refusal)
}

private fun recordRegistryUnderGrant(refusal: () -> String?): String = when (val grant = currentPhotoPermission()) {
    LibraryGrant.GRANTED -> refusal()?.let { "$CONTRACT_REFUSED$it\n" }
        ?: recordAppOnDevice(ExtensionRegistryContract, grant) { DeviceRegistryGrantedBinding(it) }
    LibraryGrant.LIMITED ->
        recordAppOnDevice(ExtensionRegistryContract, grant) { DeviceRegistryLimitedBinding(it) }
    else ->
        CONTRACT_REFUSED +
            "the registration contract records under a full grant or a partial one; this process holds $grant. " +
            "Set photo access in Settings and re-run.\n"
}

/**
 * Runs [contract] against this app's real platform through the recording binding [binding] builds, under
 * [grant] or [precondition] where the binding declares one, and renders the recording.
 *
 * It refuses on a simulator: a recording taken there would be filed under the device's name.
 */
internal fun <K : Enum<K>, T> recordAppOnDevice(
    contract: Contract<K, T>,
    grant: LibraryGrant?,
    precondition: String? = null,
    binding: (Recorder) -> Binding<K, T>,
): String {
    if (NSProcessInfo.processInfo.environment["SIMULATOR_DEVICE_NAME"] != null) {
        return CONTRACT_REFUSED +
            "this process is a simulator app, not ${Host.IOS_DEVICE_APP}; record ${contract.name} on a device.\n"
    }
    val recorder = Recorder()
    val results = run(contract, binding(recorder))
    val env = IosBuildInfo(NewEvents.PLAIN)
    val header = listOf("contract" to contract.name, "host" to Host.IOS_DEVICE_APP.name) +
        listOfNotNull(grant?.let { "grant" to it.name }, precondition?.let { "precondition" to it }) +
        listOf(
            "file" to recordingName(contract.name, Host.IOS_DEVICE_APP, grant, precondition) + ".rec",
            "device" to env.deviceModel,
            "os" to env.osVersion,
            "build" to env.buildNumber,
            "kotlin" to KotlinVersion.CURRENT.toString(),
            "recorded" to NSISO8601DateFormatter().stringFromDate(NSDate()),
        ) + results.map { "live ${it.clauseId}" to it.outcome.render() }
    return recorder.recording(header).render().also { keepRecording(contract.name, grant, precondition, it) }
}

/**
 * Keeps [text] in the app's `Documents/contracts/` as well as answering it, under the name it is committed as: a run
 * that takes the app to the background — the phone locked, the home screen shown — may find the rig's connection
 * gone by the time it answers, and the device tooling pulls `Documents/` like `debug.log`.
 */
internal fun keepRecording(contract: String, grant: LibraryGrant?, precondition: String?, text: String) {
    val dir = documentsDirectory()?.let { "$it/contracts" } ?: return
    NSFileManager.defaultManager.createDirectoryAtPath(
        dir,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    val name = recordingName(contract, Host.IOS_DEVICE_APP, grant, precondition)
    NSString.create(
        string = text,
    ).writeToFile("$dir/$name.rec", atomically = true, encoding = NSUTF8StringEncoding, error = null)
}

/**
 * Runs [block] holding the app's background time, so a run the person sends to the background — by locking the phone,
 * or going to the home screen — runs to its end rather than being suspended mid-clause. The system's expiry ends the
 * hold early; what the run has by then is what it answers.
 */
internal fun <T> whileHoldingBackgroundTime(name: String, block: () -> T): T {
    var identifier: ULong? = null
    identifier = SystemBackgroundTimeApi.begin(name) { identifier?.let(SystemBackgroundTimeApi::end) }
    try {
        return block()
    } finally {
        identifier?.let(SystemBackgroundTimeApi::end)
    }
}

/** The real [IosSystemUi] in the simulator app, for the state that leaves the app where it is. */
class SimAppLinkOpenerBinding : Binding<LinkOpenerState, SystemUi> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosSystemUi::class
    override val reaches = setOf(LinkOpenerState.UNCLAIMED)

    override fun create(state: LinkOpenerState, clauseId: String, log: CallLog): Entered<SystemUi> = when (state) {
        LinkOpenerState.UNCLAIMED -> Entered.Ready(IosSystemUi().recorded(log))
        LinkOpenerState.CLAIMED -> Entered.Unreachable(SIM_APP_UNREACHABLE_CLAIMED)
        LinkOpenerState.RESTRICTED ->
            Entered.Unreachable("a withheld browser is a person's setting; it is recorded on a device")
    }
}

/**
 * The real [IosSystemUi] in the simulator app, which the rig drives in the foreground. Disposal dismisses the
 * sheet the clause presented, so the next contract finds the app as it was.
 */
class SimAppSharePresenterBinding : Binding<SharePresenterState, SystemUi> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosSystemUi::class
    override val reaches = setOf(SharePresenterState.PRESENTABLE)

    override fun create(state: SharePresenterState, clauseId: String, log: CallLog): Entered<SystemUi> =
        if (state in reaches) {
            Entered.Ready(IosSystemUi().recorded(log), dispose = ::dismissPresented)
        } else {
            Entered.Unreachable("the rig drives the simulator app in the foreground, its window built")
        }
}

/** Dismisses whatever the key window's root controller presents. Called off the main queue, by the runner. */
private fun dismissPresented() = dispatch_sync(dispatch_get_main_queue()) {
    UIApplication.sharedApplication.keyWindow?.rootViewController?.let { root ->
        root.presentedViewController?.let { root.dismissViewControllerAnimated(false, completion = null) }
    }
}
