package app.snapsync.mock

import app.snapsync.ports.AppPlatform
import app.snapsync.ports.BuildInfo
import app.snapsync.ports.NewEvents
import app.snapsync.ports.StoreListing
import kotlin.concurrent.Volatile

/**
 * What the running build IS, as a mock (`docs/testing.md`, "Mocks"): the constants a device's bundle carries. Its
 * levers are [declaredVersion] — a cell the caller holds, so an operator plays a member updating the app in place —
 * read per use, as the backend mock reads the same cell per request; [store], the build's store page, read per use
 * too (the app takes it once, at launch), so an operator plays a build listed in another store, or in none; and
 * [platform], the phone the build is for, read per use as well (the app takes it at launch), so an operator plays an
 * Android build — the same cell the device's integrity mock proves by ([DeviceIntegrityMock]); and [newEvents], how the
 * build creates events, read once per launch. Everything else is fixed
 * at construction: an off-device build knows no device, so its facts read `unknown` unless given them.
 */
class BuildInfoMock(
    /** The backend's device-facing base, carrying exactly one version prefix. */
    val uploadHost: String = "https://in-memory.backend/api/v2",
    val declaredVersion: DeclaredVersion = DeclaredVersion(DeclaredVersion.CURRENT),
    /** Where the build reports, or `null` for one that reports nowhere (a dev build keeps its bug report). */
    val dsn: String? = null,
    /** The build's store page — the update-required screen's one remedy — a cell the caller holds. */
    val store: StorePage = StorePage(null),
    /** The push environment the build's tokens belong to. */
    val pushEnvironment: String = "sandbox",
    val buildNumber: String = UNKNOWN,
    val osVersion: String = UNKNOWN,
    val deviceModel: String = UNKNOWN,
    val reporterEnvironment: String = UNKNOWN,
    /**
     * The platform the build is for — a cell the caller holds: the device's own ([MockDevice.platform]), which its
     * integrity mock reads too. There is no JVM value: the JVM world plays a phone.
     */
    val platform: BuildPlatform = BuildPlatform(AppPlatform.IOS),
    /** The process's own identifier, or `null` for none. */
    val processId: String? = null,
    /** How the build creates events — a cell the caller holds: a build's constant, which a process reads as it launches. */
    val newEvents: BuildNewEvents = BuildNewEvents(NewEvents.ENCRYPTED),
) {
    fun port(): BuildInfo = Face()

    /** The port face a process is handed. */
    internal inner class Face : BuildInfo {
        override val appVersion: String get() = declaredVersion.value
        override val uploadHost: String = this@BuildInfoMock.uploadHost
        override val store: StoreListing? get() = this@BuildInfoMock.store.value
        override val buildNumber: String = this@BuildInfoMock.buildNumber
        override val pushEnvironment: String = this@BuildInfoMock.pushEnvironment
        override val osVersion: String = this@BuildInfoMock.osVersion
        override val deviceModel: String = this@BuildInfoMock.deviceModel
        override val reporterEnvironment: String = this@BuildInfoMock.reporterEnvironment
        override val dsn: String? = this@BuildInfoMock.dsn
        override val platform: AppPlatform get() = this@BuildInfoMock.platform.value
        override val processId: String? = this@BuildInfoMock.processId

        /** Taken as the face is handed over, once per launch: a running process's build does not change. */
        override val newEvents: NewEvents = this@BuildInfoMock.newEvents.value
    }
}

/** A build's store page as a cell its holder changes — `null` for a build that carries none. */
class StorePage(value: StoreListing?) {
    @Volatile var value: StoreListing? = value
}

/**
 * The phone a build is for, as a cell its holder changes: a build's constant, which a process reads as it launches. One
 * per device, read by the build mock and by the device's integrity mock alike — the proof a phone presents is its
 * platform's.
 */
class BuildPlatform(value: AppPlatform) {
    @Volatile var value: AppPlatform = value
}

/** How a build creates events, as a cell its holder changes: a build's constant, which a process reads as it launches. */
class BuildNewEvents(value: NewEvents) {
    @Volatile var value: NewEvents = value
}

/** What an off-device build reads for a device fact it does not have. */
private const val UNKNOWN = "unknown"
