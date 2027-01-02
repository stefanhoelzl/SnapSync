package app.snapsync.contract

import app.snapsync.config.osCarriesOsDrivenUpload
import app.snapsync.contracts.Binding
import app.snapsync.contracts.BindingKind
import app.snapsync.contracts.CallLog
import app.snapsync.contracts.Entered
import app.snapsync.contracts.ExtensionRegistryState
import app.snapsync.contracts.Host
import app.snapsync.contracts.Recorder
import app.snapsync.contracts.Replayer
import app.snapsync.contracts.proxy.recorded
import app.snapsync.inbound.Log
import app.snapsync.ios.registry.ExtensionRegistrationApi
import app.snapsync.ios.registry.PhotoKitExtensionRegistry
import app.snapsync.ios.registry.PlatformWriteAnswer
import app.snapsync.ios.registry.SystemExtensionRegistrationApi
import app.snapsync.ports.ExtensionRegistry
import app.snapsync.ports.LibraryGrant

/*
 * `ExtensionRegistryContract`'s iOS bindings (`docs/contracts.md`, "Port contracts"): the real
 * `PhotoKitExtensionRegistry` recorded in the app on a device — once under a full grant, once under a partial
 * one, and once on an OS below 26.1, which carries no mechanism — and replayed on every CI build.
 *
 * Compiled into this module's `iosMain` only under `-Psnapsync.rig=true`, and into `iosTest` otherwise — one
 * file, so the recorder and the replayer cannot spell a call differently.
 */

private fun setCall(enabled: Boolean) = "setUploadJobExtensionEnabled(enabled=$enabled)"
private const val IS_ENABLED_CALL = "isUploadJobExtensionEnabled()"

private fun PlatformWriteAnswer.render() = "ok=$ok domain=${errorDomain ?: "-"} code=${errorCode ?: "-"}"

private fun parseAnswer(rendered: String): PlatformWriteAnswer {
    val fields = rendered.split(' ').associate { it.substringBefore('=') to it.substringAfter('=') }
    return PlatformWriteAnswer(
        ok = fields.getValue("ok").toBooleanStrict(),
        errorDomain = fields.getValue("domain").takeIf { it != "-" },
        errorCode = fields.getValue("code").takeIf { it != "-" }?.toLong(),
    )
}

/** Passes every call to [real] and records it, with iOS's answer, in the clause block [recorder] has open. */
internal class RecordingRegistrationApi(
    private val real: ExtensionRegistrationApi,
    private val recorder: Recorder,
) : ExtensionRegistrationApi {
    override fun setEnabled(enabled: Boolean): PlatformWriteAnswer =
        real.setEnabled(enabled).also { recorder.record(setCall(enabled), it.render()) }

    override fun isEnabled(): Boolean = real.isEnabled().also { recorder.record(IS_ENABLED_CALL, "$it") }
}

/** Answers every call from one clause's recorded block, exactly and in order. */
internal class ReplayingRegistrationApi(private val replayer: Replayer) : ExtensionRegistrationApi {
    override fun setEnabled(enabled: Boolean): PlatformWriteAnswer = parseAnswer(replayer.answer(setCall(enabled)))
    override fun isEnabled(): Boolean = replayer.answer(IS_ENABLED_CALL).toBooleanStrict()
}

private val logger = Log("RegistryContract")

/**
 * The registry in [state], over [api]. The record is entered through the port's own write — recorded like any
 * other call — whose answer is not judged here: the clause judges what follows. A partial grant enters nothing,
 * because the platform refuses the write in both directions.
 */
internal fun registryInState(
    api: ExtensionRegistrationApi,
    carries: () -> Boolean,
    state: ExtensionRegistryState,
    log: CallLog,
    afterDispose: () -> Unit = {},
): Entered<ExtensionRegistry> {
    // The OS fact the registry is built on, recorded as the block's first call.
    val supported = carries()
    when (state) {
        ExtensionRegistryState.RECORD_ABSENT -> api.setEnabled(false)
        ExtensionRegistryState.RECORD_PRESENT -> api.setEnabled(true)
        // Neither can be written under a partial grant: the record is whatever the full-grant run left.
        ExtensionRegistryState.UNDER_PARTIAL_GRANT, ExtensionRegistryState.RECORD_PRESENT_UNDER_PARTIAL_GRANT -> Unit
        ExtensionRegistryState.NO_MECHANISM -> error("a device that carries the mechanism never enters $state")
    }
    return Entered.Ready(PhotoKitExtensionRegistry(logger, api, supported).recorded(log), dispose = afterDispose)
}

internal const val REGISTRY_NEEDS_FULL_GRANT =
    "the registration can be written only under a full photo grant; this binding runs under a partial one"
internal const val REGISTRY_NEEDS_PARTIAL_GRANT =
    "this binding runs under a full photo grant; the partial-grant refusal is recorded by the LIMITED binding"

/**
 * The real registry in the app on a device under a FULL grant, recording every call and iOS's answer.
 * Replayed on every CI build by `PhotoKitExtensionRegistryReplayContractTest`.
 */
internal class DeviceRegistryGrantedBinding(private val recorder: Recorder) :
    Binding<ExtensionRegistryState, ExtensionRegistry> {
    override val host = Host.IOS_DEVICE_APP
    override val kind = BindingKind.Live
    override val adapter = PhotoKitExtensionRegistry::class
    override val grant = LibraryGrant.GRANTED
    override val reaches = setOf(ExtensionRegistryState.RECORD_ABSENT, ExtensionRegistryState.RECORD_PRESENT)

    override fun create(state: ExtensionRegistryState, clauseId: String, log: CallLog): Entered<ExtensionRegistry> {
        if (state !in reaches) return Entered.Unreachable(REGISTRY_NEEDS_PARTIAL_GRANT)
        recorder.open(clauseId)
        val api = RecordingRegistrationApi(SystemExtensionRegistrationApi, recorder)
        return registryInState(api, recordedOsFact(recorder), state, log)
    }
}

/**
 * The real registry in the app on a device under a PARTIAL grant, which a person sets in Settings before the
 * run — after the app joined an event of our own under the full grant, which registered the extension (a run of
 * [DeviceRegistryGrantedBinding] leaves no record), so `A_PARTIAL_GRANT_READS_NO_RECORD` reads with a record present.
 * Replayed on every CI build by
 * `PhotoKitExtensionRegistryReplayContractTest`.
 */
internal class DeviceRegistryLimitedBinding(private val recorder: Recorder) :
    Binding<ExtensionRegistryState, ExtensionRegistry> {
    override val host = Host.IOS_DEVICE_APP
    override val kind = BindingKind.Live
    override val adapter = PhotoKitExtensionRegistry::class
    override val grant = LibraryGrant.LIMITED
    override val reaches =
        setOf(ExtensionRegistryState.UNDER_PARTIAL_GRANT, ExtensionRegistryState.RECORD_PRESENT_UNDER_PARTIAL_GRANT)

    override fun create(state: ExtensionRegistryState, clauseId: String, log: CallLog): Entered<ExtensionRegistry> {
        if (state !in reaches) return Entered.Unreachable(REGISTRY_NEEDS_FULL_GRANT)
        recorder.open(clauseId)
        val api = RecordingRegistrationApi(SystemExtensionRegistrationApi, recorder)
        return registryInState(api, recordedOsFact(recorder), state, log)
    }
}

/** The one OS fact the registry is built on, as a recording spells it. */
private const val OS_CARRIES_CALL = "osCarriesOsDrivenUpload()"

/** The condition the no-mechanism recording is taken under, which names its file. */
internal const val BELOW_IOS_26_1 = "BELOW_IOS_26_1"

/**
 * The registry on an OS with no mechanism, over [api]: built on the OS fact [carries] answers — the device's, recorded
 * as the block's first call, or the recording's on a replay — and asking the OS nothing else.
 */
internal fun registryWithoutMechanism(
    api: ExtensionRegistrationApi,
    carries: () -> Boolean,
    log: CallLog,
    afterDispose: () -> Unit = {},
): Entered<ExtensionRegistry> =
    Entered.Ready(PhotoKitExtensionRegistry(logger, api, supported = carries()).recorded(log), dispose = afterDispose)

/** The fact on the device, recorded in the block [recorder] has open. */
internal fun recordedOsFact(recorder: Recorder): () -> Boolean =
    { osCarriesOsDrivenUpload().also { recorder.record(OS_CARRIES_CALL, "$it") } }

/** The fact as the recording holds it. */
internal fun replayedOsFact(replayer: Replayer): () -> Boolean = { replayer.answer(OS_CARRIES_CALL).toBooleanStrict() }

/**
 * The real registry in the app on a device below iOS 26.1 (the XS), recording the OS fact it is built on and every
 * call it makes — none. Replayed on every CI build by `PhotoKitExtensionRegistryReplayContractTest`.
 */
internal class DeviceRegistryNoMechanismBinding(private val recorder: Recorder) :
    Binding<ExtensionRegistryState, ExtensionRegistry> {
    override val host = Host.IOS_DEVICE_APP
    override val kind = BindingKind.Live
    override val adapter = PhotoKitExtensionRegistry::class
    override val precondition = "BELOW_IOS_26_1"
    override val reaches = setOf(ExtensionRegistryState.NO_MECHANISM)

    override fun create(state: ExtensionRegistryState, clauseId: String, log: CallLog): Entered<ExtensionRegistry> {
        if (state !in reaches) return Entered.Unreachable("an OS below 26.1 carries no mechanism to hold a record")
        recorder.open(clauseId)
        return registryWithoutMechanism(
            RecordingRegistrationApi(SystemExtensionRegistrationApi, recorder),
            recordedOsFact(recorder),
            log,
        )
    }
}
