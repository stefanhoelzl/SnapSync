@file:OptIn(CompositionOnly::class, ExperimentalForeignApi::class, BetaInteropApi::class)

package app.snapsync.contract

import app.snapsync.background.IosBackgroundTime
import app.snapsync.config.IosBuildInfo
import app.snapsync.contracts.BackgroundTimeContract
import app.snapsync.contracts.BackgroundTimeState
import app.snapsync.contracts.Binding
import app.snapsync.contracts.BindingKind
import app.snapsync.contracts.BuildInfoContract
import app.snapsync.contracts.BuildInfoState
import app.snapsync.contracts.CallLog
import app.snapsync.contracts.ClauseFiles
import app.snapsync.contracts.DatabasesContract
import app.snapsync.contracts.DeviceConditionsContract
import app.snapsync.contracts.DeviceConditionsState
import app.snapsync.contracts.DownloadContract
import app.snapsync.contracts.Entered
import app.snapsync.contracts.GalleryChange
import app.snapsync.contracts.GalleryContract
import app.snapsync.contracts.GalleryImportContract
import app.snapsync.contracts.GalleryImportState
import app.snapsync.contracts.GalleryReaderContract
import app.snapsync.contracts.GalleryReaderState
import app.snapsync.contracts.GalleryState
import app.snapsync.contracts.Host
import app.snapsync.contracts.ImportAlbum
import app.snapsync.contracts.ImportDeliveries
import app.snapsync.contracts.ImportedLibrary
import app.snapsync.contracts.InAppContract
import app.snapsync.contracts.LinkOpenerContract
import app.snapsync.contracts.LivePhotoImportContract
import app.snapsync.contracts.LivePhotoImportState
import app.snapsync.contracts.LivePhotoLibrary
import app.snapsync.contracts.NetworkMonitorContract
import app.snapsync.contracts.NetworkState
import app.snapsync.contracts.PhotoAccess
import app.snapsync.contracts.PhotoAccessContract
import app.snapsync.contracts.PhotoAccessState
import app.snapsync.contracts.PhotoLibrary
import app.snapsync.contracts.ProcessInfoContract
import app.snapsync.contracts.ProcessInfoState
import app.snapsync.contracts.PushNotificationsContract
import app.snapsync.contracts.SEED_COUNT
import app.snapsync.contracts.SeededLibrary
import app.snapsync.contracts.SharePresenterContract
import app.snapsync.contracts.StagedImport
import app.snapsync.contracts.StagedLiveImport
import app.snapsync.contracts.TransferSessionContract
import app.snapsync.contracts.currentHost
import app.snapsync.contracts.proxy.recorded
import app.snapsync.contracts.simulatorAppContract
import app.snapsync.device.IosDeviceConditions
import app.snapsync.gallery.IosGallery
import app.snapsync.gallery.IosGalleryReader
import app.snapsync.gallery.currentPhotoPermission
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Log
import app.snapsync.network.IosNetworkMonitor
import app.snapsync.permission.PhotoLibraryPermission
import app.snapsync.ports.BackgroundTime
import app.snapsync.ports.BuildInfo
import app.snapsync.ports.DeviceConditions
import app.snapsync.ports.GalleryRead
import app.snapsync.ports.GalleryReader
import app.snapsync.ports.ImportFile
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.NetworkMonitor
import app.snapsync.ports.NewEvents
import app.snapsync.ports.PlatformAlbumId
import app.snapsync.ports.PlatformAssetId
import app.snapsync.ports.ProcessInfo
import app.snapsync.ports.ResourceKind
import app.snapsync.protection.IosProcessInfo
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSISO8601DateFormatter
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.Photos.PHAsset
import platform.Photos.PHAssetCreationRequest
import platform.Photos.PHAssetMediaSubtypePhotoLive
import platform.Photos.PHAssetResource
import platform.Photos.PHAssetResourceTypePairedVideo
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHPhotoLibrary

/**
 * The simulator app's live bindings of the photo-library contracts (`docs/architecture.md`), and the
 * registry the `journeys (ios)` job runs on every push — which also runs the hand-off contracts, whose bindings
 * live in `HandoffContracts.kt` and need no photo grant.
 *
 * This is where PhotoKit runs under a real full grant: the app bundle is the only simulator process
 * `applesimutils` can grant photo access to. Every binding here declares the `GRANTED` states only, and every entry
 * refuses its whole run in any other process or grant (`docs/architecture.md`, "An authorization the process
 * cannot give itself is a precondition of the run"); the job's later launches under the other grants run
 * [otherGrantContracts]. The no-grant states run on the simulator's test executable
 * instead.
 *
 * **Seeding never deletes.** Each clause seeds into its own capture-date window ([PhotoLibrary.window]) through
 * PhotoKit's own creation API. Deleting would raise a system confirmation someone has to tap, and the CI job
 * starts every run from a fresh simulator.
 */
fun simulatorAppContracts(push: AppPush): List<InAppContract> = listOf(
    simulatorAppContract(GalleryReaderContract, SimAppGalleryReaderBinding(), ::refusal),
    simulatorAppContract(GalleryContract, SimAppGalleryBinding(), ::refusal),
    simulatorAppContract(PhotoAccessContract, SimAppPhotoAccessBinding(), ::refusal),
    simulatorAppContract(GalleryImportContract, SimAppImporterBinding(), ::refusal),
    simulatorAppContract(LivePhotoImportContract, SimAppLivePhotoImportBinding(), ::refusal),
    simulatorAppContract(ProcessInfoContract, SimAppProcessInfoBinding(), ::hostRefusal),
    simulatorAppContract(NetworkMonitorContract, SimAppNetworkMonitorBinding(), ::hostRefusal),
    simulatorAppContract(DeviceConditionsContract, SimAppDeviceConditionsBinding(), ::hostRefusal),
    simulatorAppContract(LinkOpenerContract, SimAppLinkOpenerBinding(), ::hostRefusal),
    simulatorAppContract(SharePresenterContract, SimAppSharePresenterBinding(), ::hostRefusal),
    simulatorAppContract(TransferSessionContract, SimAppSessionBinding(), ::refusal),
    simulatorAppContract(DownloadContract, SimAppDownloadBinding(), ::hostRefusal),
    simulatorAppContract(BackgroundTimeContract, SimAppBackgroundTimeBinding(), ::hostRefusal),
    simulatorAppContract(BuildInfoContract, SimAppBuildInfoBinding(), ::hostRefusal),
    simulatorAppContract(PushNotificationsContract, SimAppPushBinding(push), ::hostRefusal),
    simulatorAppContract(DatabasesContract, SimAppDatabasesBinding(), ::hostRefusal),
) + otherGrantContracts()

/** Why this process is not the simulator app, or `null` when it is — for bindings that need no photo grant. */
internal fun hostRefusal(): String? = if (currentHost != Host.IOS_SIM_APP) {
    "this process is $currentHost, not ${Host.IOS_SIM_APP}; the simulator app's bindings run only there"
} else {
    null
}

/** Why this process cannot run the simulator app's bindings, or `null` when it can. */
private fun refusal(): String? = hostRefusal() ?: when {
    currentPhotoPermission() != LibraryGrant.GRANTED ->
        "the simulator app holds ${currentPhotoPermission()}, not GRANTED; grant photo access with applesimutils " +
            "before launch (simctl privacy writes a TCC row PhotoKit does not consult)"
    else -> null
}

private const val UNREACHABLE_NO_GRANT = "the simulator app runs under the full grant; the no-grant state runs on the test executable"

/** Creates [SEED_COUNT] ordinary photos captured at [seedDate]; answers their raw `localIdentifier`s. */
internal fun seedPhotos(seedDate: String): List<String> = memScoped {
    val created = mutableListOf<String>()
    val date = NSISO8601DateFormatter().dateFromString(seedDate) ?: error("unparseable seed date $seedDate")
    val error = alloc<ObjCObjectVar<NSError?>>()
    PHPhotoLibrary.sharedPhotoLibrary().performChangesAndWait(
        changeBlock = {
            repeat(SEED_COUNT) {
                val request = PHAssetCreationRequest.creationRequestForAsset()
                request.addResourceWithType(
                    PHAssetResourceTypePhoto,
                    data = PhotoLibrary.jpeg.toNSData(),
                    options = null,
                )
                request.setCreationDate(date)
                request.placeholderForCreatedAsset?.localIdentifier?.let(created::add)
            }
        },
        error = error.ptr,
    )
    error.value?.let { error("seeding failed: ${it.domain} ${it.code} ${it.localizedDescription}") }
    check(created.size == SEED_COUNT) { "seeding created ${created.size} of $SEED_COUNT photos" }
    created
}

/** The app's real gallery, as a contract run builds it: its own scope, never the app's. */
internal fun contractGallery(): IosGallery =
    IosGallery(
        IosGalleryReader(Log("contract")),
        PhotoLibraryPermission(),
        CoroutineScope(Dispatchers.Default),
    )

private fun ByteArray.toNSData(): NSData = usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

class SimAppGalleryReaderBinding : Binding<GalleryReaderState, SeededLibrary<GalleryReader>> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosGalleryReader::class
    override val reaches = setOf(
        GalleryReaderState.GRANTED_SEEDED,
        GalleryReaderState.GRANTED_EMPTY_WINDOW,
        GalleryReaderState.GRANTED_SEEDED_COLLECTION_ALBUMS,
        GalleryReaderState.GRANTED_SEEDED_EXPORTING,
    )

    override fun create(
        state: GalleryReaderState,
        clauseId: String,
        log: CallLog,
    ): Entered<SeededLibrary<GalleryReader>> {
        val seeded = when (state) {
            GalleryReaderState.NO_GRANT, GalleryReaderState.REFUSING_WRITES -> return Entered.Unreachable(
                UNREACHABLE_NO_GRANT,
            )
            GalleryReaderState.NEVER_ASKED, GalleryReaderState.REFUSED, GalleryReaderState.PARTIAL -> return Entered.Unreachable(
                "PhotoKit keeps the record of having asked; a simulator granted access holds the full grant",
            )
            GalleryReaderState.GRANTED_SEEDED,
            GalleryReaderState.GRANTED_SEEDED_COLLECTION_ALBUMS,
            GalleryReaderState.GRANTED_SEEDED_EXPORTING,
            ->
                seedPhotos(PhotoLibrary.window(GalleryReaderContract.name, clauseId).seedDate)
            GalleryReaderState.GRANTED_EMPTY_WINDOW -> emptyList()
            GalleryReaderState.GRANTED_SEEDED_IN_A_FOLDER, GalleryReaderState.GRANTED_SEEDED_OUTSIDE_THE_DEFAULT_GALLERY ->
                return Entered.Unreachable("iOS has no folders: the library is the member's default gallery")
        }
        // Minted through the adapter's own mapping, so the clauses check that mapping end to end.
        val ids = seeded.mapTo(
            linkedSetOf(),
        ) { PlatformAssetId(it) }
        val scratch = scratch(GalleryReaderContract.name, clauseId)
        val files = ClauseFiles({ "$scratch/$it" }, { path -> NSData.dataWithContentsOfFile(path)?.toByteArray() })
        val rename = { album: PlatformAlbumId, title: String -> renameCollection(album.value, title) }
        return Entered.Ready(
            SeededLibrary(IosGalleryReader(Log("contract")).recorded(log), ids, files, renameAlbum = rename),
        )
    }
}

/**
 * The app's gallery under the full grant — the only grant the walk memo reads a token under. The change a clause
 * makes is one photo created through PhotoKit in its own capture window, which is a change made by this process:
 * the external-change case (a Camera photo) is the device check no host here can reach.
 */
class SimAppGalleryBinding : Binding<GalleryState, GalleryChange> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosGallery::class
    override val reaches = setOf(GalleryState.GRANTED)

    override fun create(state: GalleryState, clauseId: String, log: CallLog): Entered<GalleryChange> {
        if (state !in reaches) return Entered.Unreachable("a simulator holds the full grant, and has no partial one")
        val seedDate = PhotoLibrary.window(GalleryContract.name, clauseId).seedDate
        return Entered.Ready(GalleryChange(contractGallery().recorded(log)) { seedPhotos(seedDate) })
    }
}

class SimAppPhotoAccessBinding : Binding<PhotoAccessState, PhotoAccess> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosGallery::class
    override val reaches = setOf(PhotoAccessState.GRANTED)

    override fun create(state: PhotoAccessState, clauseId: String, log: CallLog): Entered<PhotoAccess> {
        if (state !in reaches) return Entered.Unreachable("a simulator holds the full grant, and has no partial one")
        if (state == PhotoAccessState.NO_GRANT) return Entered.Unreachable(UNREACHABLE_NO_GRANT)
        val adapter = photoAccessGallery().recorded(log)
        return Entered.Ready(PhotoAccess(adapter))
    }
}

class SimAppImporterBinding : Binding<GalleryImportState, StagedImport> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosGallery::class
    override val reaches = setOf(
        GalleryImportState.GRANTED_VALID_STAGED,
        GalleryImportState.GRANTED_INVALID_STAGED,
        GalleryImportState.GRANTED_VALID_STAGED_WITH_AN_ALBUM,
        GalleryImportState.GRANTED_VALID_STAGED_ALBUM_GONE,
    )

    override fun create(state: GalleryImportState, clauseId: String, log: CallLog): Entered<StagedImport> {
        val bytes = when (state) {
            GalleryImportState.GRANTED_INVALID_STAGED -> PhotoLibrary.notAnImage
            else -> PhotoLibrary.jpeg
        }
        val delivered = ImportDeliveries()
        val importer = contractGallery().recorded(log).apply { inbound(delivered.handlers) }
        var staged = 0
        val stage = {
            staged++
            val key = "contract-$clauseId-$staged-primary.jpg"
            val path = NSTemporaryDirectory() + key
            check(bytes.toNSData().writeToFile(path, atomically = true)) { "could not stage $path" }
            listOf(ImportFile(path, "image/jpeg", ResourceKind.PHOTO, "IMG_0001.JPG"))
        }
        val library = object : ImportedLibrary {
            override suspend fun captureDate(id: PlatformAssetId): String? {
                val asset = PHAsset.fetchAssetsWithLocalIdentifiers(listOf(id.value), null)
                    .firstObject() as? PHAsset ?: return null
                return asset.creationDate?.let { NSISO8601DateFormatter().stringFromDate(it) }
            }

            override val deliveries = delivered

            // Through the reader's resource read — the same read a later install's join makes.
            override suspend fun primaryFilename(id: PlatformAssetId): String? =
                (IosGalleryReader(Log("contract")).resources(setOf(id)) as? GalleryRead.Read)
                    ?.value?.firstOrNull()?.resources?.firstOrNull { it.kind == ResourceKind.PHOTO }?.originalFilename
        }
        // An album made as Photos makes one, its members read through the reader's own album read.
        val album = if (state == GalleryImportState.GRANTED_VALID_STAGED_WITH_AN_ALBUM) {
            val id = PlatformAlbumId(createCollection("contract $clauseId"))
            ImportAlbum(id) { asset ->
                (IosGalleryReader(Log("contract")).albumMembers(id, null) as? GalleryRead.Read)
                    ?.value?.contains(asset) == true
            }
        } else {
            null
        }
        return Entered.Ready(StagedImport(importer, stage, library, album))
    }
}

/**
 * The motion-photo import in a running app under the full grant (`LivePhotoImportContract`): the one host where
 * Photos itself judges the Live Photo the importer builds.
 */
class SimAppLivePhotoImportBinding : Binding<LivePhotoImportState, StagedLiveImport> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosGallery::class
    override val reaches = setOf(
        LivePhotoImportState.GRANTED_MOTION_PHOTO_STAGED,
        LivePhotoImportState.GRANTED_BROKEN_MOTION_PHOTO_STAGED,
    )

    override fun create(state: LivePhotoImportState, clauseId: String, log: CallLog): Entered<StagedLiveImport> {
        val bytes = when (state) {
            LivePhotoImportState.GRANTED_MOTION_PHOTO_STAGED -> PhotoLibrary.motionPhoto
            LivePhotoImportState.GRANTED_BROKEN_MOTION_PHOTO_STAGED -> PhotoLibrary.brokenMotionPhoto
        }
        val delivered = ImportDeliveries()
        val importer = contractGallery().recorded(log).apply { inbound(delivered.handlers) }
        val stage = {
            val key = "contract-$clauseId-primary.jpg"
            val path = NSTemporaryDirectory() + key
            check(bytes.toNSData().writeToFile(path, atomically = true)) { "could not stage $path" }
            listOf(ImportFile(path, "image/jpeg", ResourceKind.PHOTO, "PXL_0001.MP.jpg"))
        }
        val library = object : LivePhotoLibrary {
            override suspend fun captureDate(id: PlatformAssetId): String? =
                asset(id)?.creationDate?.let { NSISO8601DateFormatter().stringFromDate(it) }

            override val deliveries = delivered

            // Through the reader's resource read — the same read a later install's join makes.
            override suspend fun primaryFilename(id: PlatformAssetId): String? =
                (IosGalleryReader(Log("contract")).resources(setOf(id)) as? GalleryRead.Read)
                    ?.value?.firstOrNull()?.resources?.firstOrNull { it.kind == ResourceKind.PHOTO }?.originalFilename

            override suspend fun isLivePhoto(id: PlatformAssetId): Boolean? =
                asset(id)?.let { (it.mediaSubtypes and PHAssetMediaSubtypePhotoLive) != 0UL }

            override suspend fun resourceKinds(id: PlatformAssetId): List<String> {
                val asset = asset(id) ?: return emptyList()
                return PHAssetResource.assetResourcesForAsset(asset).filterIsInstance<PHAssetResource>().map {
                    when (it.type) {
                        PHAssetResourceTypePhoto -> "photo"
                        PHAssetResourceTypePairedVideo -> "pairedVideo"
                        else -> "type ${it.type}"
                    }
                }
            }

            private fun asset(id: PlatformAssetId): PHAsset? =
                PHAsset.fetchAssetsWithLocalIdentifiers(
                    listOf(id.value),
                    null,
                ).firstObject() as? PHAsset
        }
        return Entered.Ready(StagedLiveImport(importer, stage, library))
    }
}

/** The real [IosBuildInfo] in the simulator app: a bundle of its own, on iOS. */
class SimAppBuildInfoBinding : Binding<BuildInfoState, BuildInfo> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosBuildInfo::class
    override val reaches = setOf(BuildInfoState.BUNDLED, BuildInfoState.ON_IOS, BuildInfoState.CREATES_PLAIN_EVENTS)

    override fun create(state: BuildInfoState, clauseId: String, log: CallLog): Entered<BuildInfo> =
        if (state in reaches) {
            Entered.Ready(IosBuildInfo(NewEvents.PLAIN).recorded(log))
        } else {
            Entered.Unreachable("a rig build on a simulator is neither distributed nor bundle-less")
        }
}

/** The real [IosProcessInfo] in a running app: the simulator's kernel accounts the app's memory as a device's does. */
class SimAppProcessInfoBinding : Binding<ProcessInfoState, ProcessInfo> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosProcessInfo::class
    override val reaches = setOf(ProcessInfoState.MEMORY_ACCOUNTED)

    override fun create(state: ProcessInfoState, clauseId: String, log: CallLog): Entered<ProcessInfo> =
        if (state in reaches) {
            Entered.Ready(IosProcessInfo().recorded(log))
        } else {
            Entered.Unreachable("$state: iOS accounts the footprint")
        }
}

/**
 * The real `nw_path_monitor` in the simulator app — the one CI host whose process runs Network.framework against a real
 * network. The simulator shares its Mac's network, which no binding can take down, so this host presents only `ONLINE`.
 */
class SimAppNetworkMonitorBinding : Binding<NetworkState, NetworkMonitor> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosNetworkMonitor::class
    override val reaches = setOf(NetworkState.ONLINE)

    override fun create(state: NetworkState, clauseId: String, log: CallLog): Entered<NetworkMonitor> =
        if (state == NetworkState.ONLINE) {
            Entered.Ready(IosNetworkMonitor().recorded(log))
        } else {
            Entered.Unreachable("the simulator shares its Mac's network, which no binding can take down")
        }
}

/**
 * The real [IosDeviceConditions] in the simulator app — the one CI host with a `UIApplication` and a `UIDevice` a
 * binding may read (a test executable has neither). An iPhone, so it presents `IPHONE` and never `ANDROID`. The
 * simulator has no battery, so its level and state answer failed — which the contract allows for exactly this host.
 */
class SimAppDeviceConditionsBinding : Binding<DeviceConditionsState, DeviceConditions> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosDeviceConditions::class
    override val reaches = setOf(DeviceConditionsState.IPHONE)

    override fun create(state: DeviceConditionsState, clauseId: String, log: CallLog): Entered<DeviceConditions> =
        when (state) {
            DeviceConditionsState.IPHONE -> Entered.Ready(IosDeviceConditions().recorded(log))
            DeviceConditionsState.ANDROID -> Entered.Unreachable("an iPhone is not Android")
            DeviceConditionsState.IPHONE_PROCESS ->
                Entered.Unreachable(
                    "an app links UIKit; the process without it is the test executable (IosProcessConditions)",
                )
        }
}

/**
 * The real [IosBackgroundTime] in the simulator app — the one CI host with a `UIApplication` (a test executable has
 * none). The rig drives the app in the foreground, so its time is not up and every hold is granted; "time is up" is
 * recorded on a device (`BackgroundTime@IOS_DEVICE_APP.rec`).
 */
class SimAppBackgroundTimeBinding : Binding<BackgroundTimeState, BackgroundTime> {
    override val host = Host.IOS_SIM_APP
    override val kind = BindingKind.Live
    override val adapter = IosBackgroundTime::class
    override val reaches = setOf(BackgroundTimeState.TIME_REMAINS)

    override fun create(state: BackgroundTimeState, clauseId: String, log: CallLog): Entered<BackgroundTime> =
        if (state in reaches) {
            Entered.Ready(IosBackgroundTime(Log("contract")).recorded(log))
        } else {
            Entered.Unreachable("the rig drives the simulator app in the foreground, where its time does not run out")
        }
}
