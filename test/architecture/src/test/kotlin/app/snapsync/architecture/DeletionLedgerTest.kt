package app.snapsync.architecture

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * **The retired dead weight stays dead** (promoted from the migration beacon's deletion-ledger
 * row at the finale, per the beacon's own contract). Each entry below was deliberately deleted
 * during the migration, with its rationale in the corresponding decision record — and each is the
 * kind of thing that grows back innocently (a convenience interface here, a second uploader
 * there). Resurrection is not forbidden forever; it is forbidden *silently*: bringing one back
 * means deleting its row here in the same commit, with the argument in the PR.
 *
 * Patterns quote the retired names, so this guard excludes its own source from the scan (the same
 * self-exclusion the beacon applied).
 */
class DeletionLedgerTest {

    private val repoRoot: File = generateSequence(File(".").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").isFile }
        ?: fail("could not locate the repository root")

    private fun sources(): List<File> = listOf("adapter", "core", "app", "test", "ui").flatMap { root ->
        File(repoRoot, root).walkTopDown()
            .filter { it.isFile && it.extension == "kt" && "/build/" !in it.path && "/src/" in it.path }
            .filterNot { it.name == "DeletionLedgerTest.kt" }
            .toList()
    }

    private fun declared(files: List<File>, pattern: String): List<String> = files
        .filter { Regex(pattern).containsMatchIn(it.readText()) }
        .map { it.toRelativeString(repoRoot) }

    @Test
    fun `the deletion ledger's retired items stay dead`() {
        val files = sources()
        assertTrue(files.isNotEmpty(), "deletion-ledger gate scanned zero sources — the roots moved")
        val toml = File(repoRoot, "gradle/libs.versions.toml").readText()

        val resurrections = buildList {
            if ("zxing" in toml) add("zxing catalog entries (QR is the OS camera's job — delete-dead-weight)")
            if ("kotlincrypto" in toml) add("kotlincrypto catalog entries (no client-side crypto — delete-dead-weight)")
            if (File(
                    repoRoot,
                    "capability",
                ).exists()
            ) {
                add("a capability/ tree (the zone died with the migration — features are :domain packages)")
            }
            // RETIRED ROWS — `LedgerReader`, `LoggingPushReceiver`, `EventMetadataSource`.
            //
            // All three retired a declaration for being **single-implementation interface ceremony**.
            // That judgement did not survive: `enforce-port-boundary` brought `LeaveNotifier` back under
            // this ledger's own reversal clause, because a **port** is not an interface justified by a
            // second implementation — it is the declared boundary where the core stops and an external
            // system begins, and deleting the interface made the composition carry the crossing as an
            // opaque closure instead, invisible to every gate that reads types.
            //
            // `EventMetadataSource` is an HTTP client interface, which is that same boundary by that same
            // definition. Keeping its row would have this guard block a CORRECT change, and a ledger row
            // that argues against the law is worse than no row. The rows are retired rather than left to
            // be discovered one reversal at a time.
            // RETIRED ROW — `interface LeaveNotifier` ("the class is the seam", delete-dead-weight).
            // Deliberately resurrected by `enforce-port-boundary`, per this gate's own contract: the
            // 2026-07-17 judgement was that a single-implementation interface is ceremony, and that
            // reasoning does not survive the law it collides with. A port is not justified by a second
            // implementation — it is the declared boundary where the core stops and an external system
            // begins (`docs/architecture.md`, "Ports are the I/O boundary named for the need"). With the
            // interface gone, the composition handed the core a `suspend (eventId) -> Unit` closure over
            // the adapter instead, which is the same crossing made invisible to every gate that reads
            // types. The row is deleted rather than narrowed because there is nothing left to keep dead.
            if (declared(files, "enum class Arrow" + "Level").isNotEmpty() &&
                declared(files, "enum class Arrow" + """\b""").isNotEmpty()
            ) {
                add("Arrow/ArrowLevel duplicate enum (unified at migration step 9)")
            }
            // The device-manifest accumulator: a second durable structure tracking the same
            // deletion-aware asset set as the upload ledger, with different columns and the same
            // pruning signals. The ledger already had to be right about all of it — a wrong row
            // re-uploads a library or hides a photo forever — so the accumulator could only ever
            // disagree. The manifest is a projection of the ledger now (capability `photo-sharing`).
            declared(files, "fun load" + "Accumulator").forEach {
                add("the device-manifest accumulator in $it (the manifest projects from the ledger)")
            }
            // The world (`:test:world`) and its mini-edge: a second composition of the app, beside the JVM root, and a
            // second backend, beside the real `api/` and the backend mock — each one more answer to keep in step with
            // the first, and the world's operator faces reached past the protocol into the composed core. The JVM root
            // (`:app:jvm`) over the mocks is the one off-device composition; its tests are rig tests (11g2b).
            if (File(
                    repoRoot,
                    "test/world/build.gradle.kts",
                ).exists()
            ) {
                add("a :test:world module (the JVM root over the mocks replaced it — 11g2b)")
            }
            declared(files, """(class|object) (MiniEdge|BackendStore)\b""").forEach {
                add("the mini-edge in $it (the backend mock and the real api/ are the two backends — 11g2b)")
            }
            // The forge: a status screen over canned inputs, as a binary for the marketing screenshots and a desktop
            // harness for review. It could show a frame the app never reached, and it rotted between dispatches. The
            // raws come from the real app over launch adapters, and review is the world harness's (12).
            if (File(
                    repoRoot,
                    "app/ios/forge",
                ).exists()
            ) {
                add("an :app:ios:forge module (the raws come from the real app — 12)")
            }
            if (File(
                    repoRoot,
                    "iosApp/SnapSyncForge",
                ).exists()
            ) {
                add("a SnapSyncForge Xcode target (the raws come from the real app — 12)")
            }
            declared(files, """fun (forgeStatusHost|ForgeHarnessRoot)\b""").forEach {
                add("a forged status host in $it (every UI state is reached through the world harness's levers — 12)")
            }
            // PRODUCTION uploaders only. The retired item was a second *uploader*; the repo names a
            // test after its subject (`HttpEnrollmentTest`), so `class \w*Enrollment` matches the test
            // of the surviving uploader as surely as a resurrected one. Narrowed rather than the row
            // deleted: a real second uploader in production source still trips this.
            val enrollments =
                declared(files.filterNot { it.name.endsWith("Test.kt") }, """class \w*""" + "Enrollment")
            if (enrollments.size > 1) {
                add("Enrollment ×${enrollments.size} (exactly one uploader serves all): ${enrollments.sorted()}")
            }
            // The pre-v0.1 Keychain relics: the unscoped device-id slot the app adopted from before minting, the
            // pre-App-Group album-map slot, and the in-place protection upgrade. Every device has run a build that
            // writes the shared slot background-readable, so each was a branch no installed device can reach.
            declared(files, """\bDEVICE_ID_""" + "LEGACY\\b").forEach {
                add("the legacy device-id slot in $it (every device holds its id in the shared slot)")
            }
            declared(files, """\bALBUM_MAP_""" + "LEGACY\\b").forEach {
                add("the legacy album-map slot in $it (its one-shot migration is retired)")
            }
            declared(files, """\bmigrate""" + "Protection\\b").forEach {
                add("the in-place Keychain protection upgrade in $it (every item is written background-readable)")
            }
            // The other shims for state no ≥0.4 device holds: the start-up removal of the join marker a ≤0.3 build
            // wrote, the album map's Keychain-to-App-Group migration, and the millisecond-tolerant bound parse.
            declared(files, """fun remove""" + "OrphanedJoinMarker\\b").forEach {
                add("the orphaned join-marker removal in $it (no ≥0.4 device holds the key)")
            }
            declared(files, """\b(fun album""" + "MapSource|AlbumMap" + "Source)\\b").forEach {
                add("the album map's Keychain migration in $it (no ≥0.4 device holds a Keychain map)")
            }
            declared(files, """fun parse""" + "Tolerant\\b").forEach {
                add("the millisecond-tolerant bound parse in $it (every stored bound is second precision)")
            }
        }
        assertTrue(
            resurrections.isEmpty(),
            "retired dead weight resurrected — delete it again, or delete its ledger row here in " +
                "the same commit with the argument in the PR:\n  " + resurrections.joinToString("\n  "),
        )
    }

    /**
     * The open-cells list: the port-grid cells no clause covered yet, scaffolding while the gap clauses were written.
     * Emptied and deleted; every grid cell is covered with no exception (`ClauseCoversTest`, which also refuses any
     * other file beside the contracts module's sources and recordings). Same reversal clause as the ledger above.
     */
    @Test
    fun `the open-cells list stays dead`() {
        val resurrections = buildList {
            if (File(repoRoot, "test/contracts/open-" + "cells.txt").exists()) add("test/contracts/open-cells.txt")
            declared(sources(), """\b(open""" + "Cells|OPEN_" + "CELLS)" + "\\w*\\b").forEach {
                add("an open-cells exemption in $it")
            }
        }
        assertTrue(
            resurrections.isEmpty(),
            "every grid cell is covered, with no list of exceptions — write the clause instead:\n  " +
                resurrections.joinToString("\n  "),
        )
    }

    /**
     * Trust before its layers (phase 4.1): one identity class with a role flag, where two types now say which process
     * may mint; a throwing token store and an attestation service that decided inside the data it kept; the extension's
     * credential under its old name; a gateway flag where a method now says a request must not go out without a token;
     * a second, non-publishing refresh; and the dev backends' fallback bearer — a token attached to any request that
     * carried none — where every caller now attests and both backends refuse a gated request without one, as deployed.
     */
    @Test
    fun `trust's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            declared(files, """enum class DeviceIdentity""" + "Role\\b").forEach {
                add("the identity role flag in $it (two identity types say which may mint — 4.1)")
            }
            val pre = """(class|interface) (DeviceAttestation|ExtensionCredential|AttestStore|PersistedDevice""" +
                "Identity)\\b"
            declared(files, pre).forEach { add("trust's pre-layer types in $it (AttestingCredential & co — 4.1)") }
            val calls = """\bobtain""" + "First\\b|fun ensure" + "Fresh\\b|fun tokenExpiry" + "Seconds\\b"
            declared(files, calls).forEach {
                add("a retired trust call in $it (sendObtainingFirst; one refresh; TokenText reads the expiry — 4.1)")
            }
            declared(files, """\bfallback""" + "Bearer\\b").forEach {
                add("a fallback bearer in $it (every test host attests — 4.1)")
            }
            if (File(repoRoot, "api/src/dev/fallback.ts").exists()) {
                add("api/src/dev/fallback.ts (the dev server attaches no token — 4.1)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The upload extension's composition before the composition layer (4.11): `compose/`'s `snapSyncExtension` and the
     * `ComposedExtension` it returned, its `extensionBackend`, the process setup as one function (`snapSyncProcess`)
     * and the `ProcessServices` it handed out, and the upload's lazily built layers over a bag of services
     * (`UploadLayers`, `UploadServices`). The extension is `ExtensionGraph` over `composeExtension` now, the process's
     * start `StartProcess` minting a `StartedProcess`, and the upload's layers one `UploadGraph` both processes build.
     */
    @Test
    fun `the extension's old composition stays dead`() {
        val files = sources()
        val retired = """\b(fun snapSync""" + "Extension|class Composed" + "Extension|fun extension" + "Backend|" +
            "fun snapSync" + "Process|class Process" + "Services|class Upload" + "Layers|class Upload" + "Services)\\b"
        val resurrections = declared(files, retired).map { "the extension's old composition in $it (the layer — 4.11)" }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The control protocol's string commands (3g-a): the `/os/<root>/<member>` entry routes and their trigger groups, the
     * `/device` verbs and their lever table, the operating system's record as one untyped grab-bag, and the client's
     * calls of them. Each became a typed service — `os`, `played-os`, `extension-host`, and a value read on the service
     * owning each fact — so a string route back is a second, untyped way to drive the same delivery, which no service's
     * refusals classify and no compiler checks.
     */
    @Test
    fun `the control protocol's string commands stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val plumbing = """(class|interface) (Trigger""" + "Group|RigTrig" + "ger|RigCom" + "mand|CommandRe" + "sult)\\b"
            declared(files, plumbing).forEach {
                add("the string routes' plumbing in $it (the typed services replaced it — 3g-a)")
            }
            val tables = """\b(trigger""" + "Groups|device" + "Commands|honoured" + "Levers|lever" + "Refusals)\\b"
            declared(files, tables).forEach {
                add("a string-route table in $it (each host serves its typed services — 3g-a)")
            }
            val calls = """\bfun (device""" + "Verb|os" + "Record|os" + "AtRelease)\\b|\\bclass Os" + "Record\\b"
            declared(files, calls).forEach {
                add("a string verb's call or the untyped OS record in $it (typed reads on the owning service — 3g-a)")
            }
            declared(files, """/os/(app|photo""" + "kit-ext)/|device/os-" + "record").forEach {
                add("a string route in $it (`os`, `played-os`, `extension-host` and the typed reads — 3g-a)")
            }
            if (File(repoRoot, "test/rig/src/commonMain/kotlin/app/snapsync/rig/Mock" + "Levers.kt").exists()) {
                add("MockLevers.kt (the levers are the typed services' — 3g-a)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The polling waits (3g-b): the integration suite's legacy harness — `rigTest` and its `Rig`, read through
     * `awaitState`, `eventually`, `neverWithin` and `holdsWithin` — and the client's own `awaitState`. Each read until a
     * condition held or a bound ran out; every test now waits on the host's events (`behaviour { … }`,
     * `RigClient.awaitScreen`), so a poll back is a wait that passes early on a state the app only passes through.
     * Scanned where the harness lived — the suite, the client and the control layer: contracts' `RealTime.eventually`
     * observes real platforms, which emit no events to wait on, and the screens' Compose tests wait on their own frames.
     */
    @Test
    fun `the polling waits stay dead`() {
        val files = sources().filter { file -> HARNESS_MODULES.any { "/$it/src/" in file.path } }
        assertTrue(files.isNotEmpty(), "the polling ledger scanned zero sources — the harness modules moved")
        val resurrections = buildList {
            val waits = """\bfun (\w+\.)?(rig""" + "Test|await" + "State|event" + "ually|never" + "Within|holds" +
                "Within)\\b"
            declared(files, waits).forEach { add("a polling wait in $it (wait on the host's events — 3g-b)") }
            declared(files, """\bclass Rig""" + "\\(").forEach {
                add("the legacy integration harness in $it (`behaviour { … }` drives the JVM host — 3g-b)")
            }
            val legacy = listOf("Rig", "RigEvents", "RigOs", "RigTraffic", "RigUploaders")
                .map { "test/integration/src/test/kotlin/app/snapsync/integration/$it.kt" }
                .filter { File(repoRoot, it).exists() }
            addAll(legacy.map { "$it (the legacy harness's helpers — 3g-b)" })
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The membership before its layers (phase 4.2): a service that read and wrote the membership as one `EventConfig`
     * and a refresh that decided inside it; the old zones' join, leave, settings and switch rules, where use cases and
     * entry points now run them; an event that could close, where nothing closes; an invite link's hints that could
     * join headlessly; and the screen's join-details read, switch question and rename reset, where requests answer on
     * their statuses.
     */
    @Test
    fun `the membership's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object) (Config""" + "Service|Membership" + "Entry|Membership" +
                "Refresh|Quiet" + "Switch|Event" + "Completion|ResetDevice" + "State|DeviceEn" + "roller)\b"
            declared(files, pre).forEach { add("the membership's pre-layer types in $it (the layers' — 4.2)") }
            declared(files, """val closed""" + ": Boolean\b").forEach {
                add("a closed membership in $it (nothing closes; EventOver is the join's refusal — 4.2)")
            }
            declared(files, """auto""" + "Join\b|\binviteLink" + "Hints\b").forEach {
                add("an invite link's hints in $it (joining happens only on confirmation — 4.2)")
            }
            declared(files, """fun (loadJoin""" + "Details|switchLoses" + "Nothing|reset" + "Rename)\b").forEach {
                add("a door the requests replaced in $it (answered on their statuses — 4.2)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * Encryption before its layers (phase 4.3): a services zone of its own (`services/crypto`) holding the key, its mint,
     * the cipher, the sealing and the opening over raw bytes and a throwing secure-store read; an invite key that was a
     * bare string, checked by a seam the composition implemented; a screen-side reader of the key re-read by hand; and a
     * restore that was a suspending command answering a boolean, where a request now answers on its status.
     */
    @Test
    fun `encryption's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object) (Event""" + "Keys|EventKey" + "Minting|Minted" + "Key|InviteKey" +
                "Check|InviteKey|EventKey" + "Reads|Secure" + "Slots|ElsewhereSeal|OnKey" + "Restored)\\b"
            declared(files, pre).forEach { add("encryption's pre-layer types in $it (the layers' — 4.3)") }
            declared(files, """package app\.snapsync\.services\.crypto\b""").forEach {
                add("a services/crypto file in $it (encryption is the layers' — 4.3)")
            }
            declared(files, """fun (read""" + "Existing|restore" + "EventKey|opening" + "FilesOf)\\b").forEach {
                add("a door the layers replaced in $it (EventKeyStore, UserCommands.restoreKey, SealedLanding — 4.3)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The selection before its layers (phase 4.4a): a policy in `model` built from suspending readers and completed by
     * scope (`over`), consumers handed a candidate seam or an admitted-set object to apply it through, a grant switch in
     * a decorator, a walk-vs-snapshot scope beside it, a discovery port carrying an authority flag, a denylist lookup
     * with a failure mode the non-throwing ports had already retired, and a walk memo that could be told only to shadow.
     * The policy is the domain's (`SelectionPolicy`), the read and its admission data's (`OwnPhotos`).
     */
    @Test
    fun `the selection's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object) (EventPhoto""" + "Set|Candidate" + "Source|GalleryCandidate" +
                "Source|PermissionAwareCandidate" + "Source|CandidateRead|Candidate" + "Scope|Selection" + "Scope|" +
                "GalleryDiscovery|Upload" + "Discovery|SelectionScoped" + "Discovery|WalkMemo" + "Use|Latest" +
                "Selection|ShareableCount" + "Source|AlbumLookup" + "Failure|ResourceBatch)\\b"
            declared(files, pre).forEach { add("the selection's pre-layer types in $it (the layers' — 4.4a)") }
            declared(
                files,
                """fun (selection""" + "PolicyFor|selection" + "RulesFor|no" + "Contribution|received" +
                    "Window|denylistedAlbum" + "Members|appUpload" + "Discovery|assetIds" + "InAlbums)\\b",
            ).forEach {
                add("a derivation the layers replaced in $it (SelectionPolicy.of, OwnPhotos — 4.4a)")
            }
            declared(files, """val SELECTION""" + "_CALIBRATION\\b").forEach {
                add("a top-level calibration in $it (SelectionCalibration.STANDARD — 4.4a)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The small concepts before their layers (phase 4.8). Push: a registration that collected a merged flow of token
     * deliveries and credential changes for the life of the process — launched by the composition, deciding inside its
     * collector which trigger publishes — over a replaying token relay, a `fun interface` publisher answering `Result`, and a
     * guard answering a `Boolean` an entry point branched on. The triggers are entry points (`OnPushToken`,
     * `OnCredentialChanged`, the join's step), the decision the domain's (`PushRegistrationVerdict`, `PushTailVerdict`).
     * Network: a feature class that launched its own collection, held the grace rule inside it and was the screen's read
     * model too, bundled with the counts poller. The rule is the domain's (`NetworkNotice`), the watch scheduling's
     * (`SettledWatch`), what is told data's (`NetworkStatus`), the screen's read a query (`NetworkStatusQuery`).
     * Mobile data: a service holding a `StateFlow` seeded at composition, set from a lambda in the command door and
     * handed to the transfers as function references. The choice is the domain's (`MobileDataChoice`), its store data's
     * (`MobileDataStore`), a change a request (`OnMobileDataChanged`, `SetMobileData`) answered on a status.
     * Wake: a heartbeat service handed a function for its network, a cadence rule as top-level functions over booleans
     * whose facts the composition supplied as a lambda, and the extension's registrability as one more composition
     * lambda. The rule is the domain's (`CadenceFacts`, `OsUploaderAdmission`), the wakes data's (`WakeArming`), the
     * re-arm a use case (`RearmHeartbeat`).
     */
    @Test
    fun `the small concepts' retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object) (Push""" + "TokenSource|PushToken" + "Request|PushToken" +
                "Publisher|BackendPushToken" + "Publisher|PushTail" + "Guard|Network" + "Watch|Foreground" +
                "Watches|NetworkStatus" + "Source|MobileData" + "Setting|Wake" + "Rearm)\\b"
            declared(files, pre).forEach { add("the small concepts' pre-layer types in $it (the layers' — 4.8)") }
            declared(files, """class Push""" + "Registration\\(\\s*private val publisher").forEach {
                add("a collecting push registration in $it (RegisterPush, run by its entry points — 4.8)")
            }
            declared(files, """fun (push""" + "RegistrationFor|registration" + "Key)\\b").forEach {
                add("a push derivation the layers replaced in $it (PushLayers, PushEndpoint.keyFor — 4.8)")
            }
            declared(files, """fun (heartbeat""" + "Cadence|cadence" + "Facts|extension" + "Registrable)\\b").forEach {
                add("a wake rule the domain holds now in $it (CadenceFacts.cadence, OsUploaderAdmission — 4.8)")
            }
            declared(
                files,
                """val extension""" + "RegistrableNow\\b|class Heart" + "beat\\(\\s*private val wake",
            ).forEach {
                add(
                    "the heartbeat's old service or the composition's registrable lambda in $it (WakeArming, OsUploader — 4.8)",
                )
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * Receiving before its layers (phase 4.5): a feature controller that held the download store's lock, the union read,
     * the staging, the import and the adoption at once (`DownloadController`, `ReceivedPhotoAdoption`, `JoinUnion`), over
     * a services zone of its own (`services/downloads`: the store, its transfer jobs, the extension's suppression view) and
     * gallery services that decided presence and imported (`GalleryImporter`, `GalleryAssetPresence`). The typestate is
     * the domain's (`StagedDownload`, `ImportedAsset`), the store and its reads data's (`DownloadStore`, `ReceivedPhotos`,
     * the extension's read-only `ReceivedPhotosReader`), each operation a use case. And the rig's reset in production:
     * an entry point (`OnDevReset`) and a use case (`ForgetMembership`) only the control channel reached, with an
     * evidence type (`DevReset`) and the stores' clears (`MembershipRepository.forget`, `MobileDataStore.clear`) for it —
     * a reset is a reinstall now.
     */
    @Test
    fun `receiving's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object) (Download""" + "Controller|ReceivedPhoto" + "Adoption|Join" +
                "Union|Download" + "Service|Suppression" + "Service|Download" + "Jobs|Staging" + "Service|Gallery" +
                "Importer|GalleryAsset" + "Presence|OthersDeclared" + "Union|EventUnion" + "Source)\\b"
            declared(files, pre).forEach { add("receiving's pre-layer types in $it (the layers' — 4.5)") }
            if (File(repoRoot, "core/services/src/commonMain/kotlin/app/snapsync/services/downloads").exists()) {
                add("a services/downloads package (the download store is the data layer's — 4.5)")
            }
            val reset = """class (OnDev""" + "Reset|ForgetMem" + "bership|Dev" + "Reset|Dev" + "Handlers)\\b"
            declared(files, reset).forEach {
                add("the rig's reset in production, in $it (a reset is a reinstall — 4.5)")
            }
            // The event album's pre-layer types: a coordinator that both decided the album's rules and did its library
            // and map I/O, the gather it launched on the composition scope, and their store and gallery services.
            val album = """class (Album""" + "Coordinator|Album" + "Gather|AlbumMap" + "Service|Gallery" + "Albums)\\b"
            declared(files, album).forEach {
                add("the album's pre-layer types in $it (verdicts, data, use cases and a gather pass — 4.7)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The device manifest before its layers (phase 4.4c): a feature step and a producer that stamped "settled" from a
     * range check alone (`ManifestPublish`, `DeviceManifestProducer`), the end of a wake's own check of it
     * (`ShareSettlement`), a services store of the record that caught every failure (`DeviceManifestService`), a
     * `fun interface` publisher answering a Boolean nobody read and a callback into the old zones' membership
     * (`ManifestPublisher`, `BackendManifestPublisher`, `eventOver`), the throwing device-id read
     * (`requireDeviceId`, `SecureStoreUnavailable`, `DeviceIdentityAbsent`) and the old zones' manifest and ledger row
     * (`model`'s `DeviceManifest`, `UploadedManifest`, `LedgerEntry`). Settling is the domain's evidence
     * (`SettledShare`), the record and the gateway data's (`ManifestRecord`, `ManifestPublication`), the publish one use
     * case (`PublishManifest`).
     */
    @Test
    fun `the manifest's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object) (Manifest""" + "Publish|DeviceManifest" + "Producer|Share" +
                "Settlement|DeviceManifest" + "Service|Manifest" + "Publisher|BackendManifest" + "Publisher|Secure" +
                "StoreUnavailable|DeviceIdentity" + "Absent|Uploaded" + "Manifest|Ledger" + "Entry|Own" +
                "Declarations)\\b"
            declared(files, pre).forEach { add("the manifest's pre-layer types in $it (the layers' — 4.4c)") }
            declared(files, """fun DeviceIdentity\.require""" + "DeviceId\\b").forEach {
                add("the throwing device-id read in $it (the gate carries the id it read — 4.4c)")
            }
            declared(files, """\bevent""" + "Over\\s*[:=]").forEach {
                add("a publish callback into the membership in $it (the publish marks it itself — 4.4c)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The status before its layers (phase 4.9): a foreground-gated poll that re-read the counts on a cadence
     * (`StatusCountsPoller`), the refresh calls the screen's counts waited on (`StatusRefresh`, `ForegroundCounts`), and
     * the old zones' sources of them (`LedgerBackedSyncStatusSource`, `LedgerCountsSource`, `OwnDeviceGallery-
     * StatusSource`). The screen's counts follow the stores' change feed (`StoreChanges`, read by the queries); only the
     * total, which no store holds, is counted by a step (`CountOwnPhotos`).
     */
    @Test
    fun `the status's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object|fun) (StatusCounts""" + "Poller|Status" + "Refresh|Foreground" +
                "Counts|LedgerBackedSync" + "StatusSource|LedgerCounts" + "Source|ReadingLedger" + "CountsSource|" +
                "MutableLedger" + "CountsSource|OwnDeviceGallery" + "StatusSource)\\b"
            declared(files, pre).forEach { add("the status's pre-layer types in $it (the change feed's — 4.9)") }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The doors before the command door and the lookups (phase 4.9): an interface the composition implemented with every
     * command and query lane-decorated in one file (`UserCommands` as an interface, `UserQueries`, `JoinDetailsQuery`),
     * and the decorators themselves, which a gate held that file to. A command is an entry point the screen fires
     * (presentation's `UserCommand`), and a one-off read a `ScreenLookup`, each on the composition lane by construction.
     */
    @Test
    fun `the command door's retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """interface (User""" + "Commands|User" + "Queries|JoinDetails" + "Query)\\b"
            declared(
                files,
                pre,
            ).forEach { add("a lane-decorated door in $it (the command door's and the lookups' — 4.9)") }
            val decorators = """fun (<T> )?(AppGraph\.)?(awaitingOn""" + "CoreLane|detachedOn" + "CoreLane|handed" +
                "Off|userCommands" + "For|userQueries" + "For|joinDetails" + "For)\\b"
            declared(
                files,
                decorators,
            ).forEach { add("a lane decorator in $it (an entry point runs on the lane — 4.9)") }
            declared(files, """class ShareableCount""" + "Query\\b").forEach {
                add("the shareable count as a query in $it (a lookup — 4.9)")
            }
            val creation = """(class|interface|enum class|data class) (Creation""" + "Status|CreationFailure" + "Reason|Minted" +
                "Event|Event" + "Creator|BackendEvent" + "Creation|ShareSet" + "Load|Opened" + "Links|Link" + "Opening|On" +
                "Tap|Tap" + "Run|Tapping|Tapped" + "ContainerHost|OnPhotoGrant" + "Usable|OnInherited" + "Imports)\\b"
            declared(files, creation).forEach {
                add("the create before its request in $it (a create is answered on its status — 4.9)")
            }
            declared(files, """fun AppGraph\.on""" + "GrantChanged\\b").forEach {
                add("a launched grant follower in $it (an entry point — 4.9)")
            }
            declared(files, """fun on""" + "OpenUrl\\b").forEach {
                add("a raw link handed to the screen in $it (read at the boundary — 4.9)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The diagnostics before their layers (phase 4.10): a crash channel, log writers and a process account in the
     * services, a bug report assembled in the last feature over facts the composition handed it as lambdas, and the
     * scrubs that ran over every captured event and logged link — where the layers now carry the channel, the reads and
     * the account, the report is a use case over typed reads, and a secret leaves no line by type (`InviteText`). The
     * `:core:feature` module went with its last feature, and the zone with it.
     */
    @Test
    fun `the diagnostics' retired items stay dead`() {
        val files = sources()
        val resurrections = buildList {
            val pre = """(class|interface|object) (Collect""" + "DiagnosticDump|LogTail" + "Service|DeviceConditions" +
                "Readings|Diagnostic" + "Environment|App" + "Facts|Crash" + "Reporting|Sink" + "LogWriter|Crash" +
                "LogWriter|ProcessLog" + "Writers|Process" + "Account|Crash" + "Handlers)\\b"
            declared(files, pre).forEach { add("the diagnostics' pre-layer types in $it (the layers' — 4.10)") }
            declared(
                files,
                """fun (redact""" + "EventKeys|redact" + "Uuids|scrubbed" + "Crumb|scrubbed" + "Event)\\b",
            ).forEach {
                add("a scrub in $it (ids ride in full; a key leaves no line by type — 4.10)")
            }
            if (File(repoRoot, "core/" + "feature").exists()) {
                add("core/feature (the last feature became a use case; the zone went with it — 4.10)")
            }
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The old zones (phase 5): `model/`, `services/`, `compose/` and `host/` are gone, and with them the app's lazily built
     * composition — `AppCore` and its `*Layers`, `snapSyncApp`, `snapSyncHost`, `ComposedApp`'s lambda — whose `by lazy`
     * cells decided, member by member, what a launch built. The app is `AppGraph` over `composeApp` now, eager and inert,
     * and the status host is assembled by `AssembleHost` when a person reaches the app. `JvmRootBootsColdTest` retired
     * with the lazy graph: it held a warm JVM root apart from a cold phone, and an eager graph has no warm or cold.
     */
    @Test
    fun `the old zones and the lazy app composition stay dead`() {
        val files = sources()
        val resurrections = buildList {
            listOf("model", "services", "compose", "host").filter { File(repoRoot, "core/" + it).exists() }
                .forEach { add("core/$it (the layers' — phase 5)") }
            val retired = """\b(class App""" + "Core|fun snapSync" + "App|fun snapSync" + "Host|class App" + "Services|" +
                "class App" + "Work|class App" + "Uploader|class Receiving" + "Layers|class Album" + "Layers)\\b"
            declared(files, retired).forEach { add("the lazy app composition in $it (`AppGraph` — phase 5)") }
            val coldBoot = "test/architecture/src/test/kotlin/app/snapsync/architecture/JvmRoot" + "BootsColdTest.kt"
            if (File(repoRoot, coldBoot).exists()) {
                add("JvmRoot" + "BootsColdTest (an eager graph has no warm or cold — phase 5)")
            }
            // The composition seam gate pinned every function-typed field of the bundles and every function-typed constructor
            // parameter the composition built; detekt's NoFunctionTypes refuses both in every core module now.
            val seam = "test/architecture/src/test/kotlin/app/snapsync/architecture/Composition" + "SeamTest.kt"
            if (File(repoRoot, seam).exists()) add("Composition" + "SeamTest (NoFunctionTypes holds it — phase 5)")
        }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * The device runs' shell scripts (phase 13): the `journeys (ios|android)` jobs run the `journeys` program
     * (`:test:journeys`) over the typed client, waiting on the device's events — so a script back is a second way to
     * run them, with waits of its own and no tests. The shell left is the builds and the daemon stop
     * (`scripts/journeys-build`).
     */
    @Test
    fun `Kermit stays gone - every line goes through Log`() {
        val kermit = "co.touchlab." + "kermit"
        val users = sources().filter { kermit in it.readText() }.map { it.path.substringAfter(repoRoot.path) }
        val catalog = File(repoRoot, "gradle/libs.versions.toml").readText()
        assertEquals(
            emptyList(),
            users + listOfNotNull("gradle/libs.versions.toml".takeIf { kermit in catalog }),
            "Kermit is back (`Log` is the one logging API; its writers are the sinks — phase 5): delete its row here, " +
                "with the argument in the PR",
        )
    }

    @Test
    fun `the device runs' shell scripts stay dead`() {
        val retired = listOf(
            "scripts/android" + "-journeys" to "the Android run is `journeys run --platform android`",
            "scripts/android" + "-force-stop-check" to "the force-stop check is `ForceStopJourney`, run on every push",
            "scripts/sim" + "-contracts" to "the iOS run is `journeys run --platform ios`",
            "scripts/sim" + "-settle" to "the settle is `journeys settle`, its daemons in `device/Settle.kt`",
            "scripts/lib/sim" + ".sh" to "`journeys find-device` and `Settle.kt`'s daemon list",
            "scripts/lib/journeys" + ".sh" to "the program keeps the stages and runs the journeys",
            "scripts/await" + "-photo-migration.py" to "`PhotoMigrations`, tested in `build`",
            "scripts/await_photo" + "_migration_test.py" to "`PhotoMigrationsTest`",
        )
        val resurrections = retired.filter { (path, _) -> File(repoRoot, path).exists() }
            .map { (path, now) -> "$path ($now — phase 13)" }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    @Test
    fun `the build's retired tools and diagrams stay dead`() {
        val retired = listOf(
            "tools" to "the detekt rules are build-logic's `:detekt-rules`, the diagrams build-logic's `snapsync.diagrams`",
            "architecture/zones" + ".md" to "the layer graph is `modules.md`, grouped by top-level directory",
            "architecture/di" + ".md" to "the composition's graph classes read plainly (`docs/architecture.md`)",
            "architecture/.modules" + "-inputs.txt" to "the module graph renders from the project model, during `build`",
        )
        val resurrections = retired.filter { (path, _) -> File(repoRoot, path).exists() }
            .map { (path, now) -> "$path ($now — phase 6)" }
        assertTrue(resurrections.isEmpty(), "retired items came back: $resurrections")
    }

    /**
     * Build logic lives in `build-logic/` (AGENTS.md), so the root build file holds only the dependency-analysis
     * classpath force (`buildscript`) and the `plugins` block. A top-level statement of any other kind is logic grown
     * back where it may not live — the root once held the coverage description, the module-graph renderer and every
     * convention (phase 6).
     */
    @Test
    fun `the root build file holds only its buildscript and plugins blocks`() {
        val script = File(repoRoot, "build.gradle.kts").readLines()
        val topLevel = script.filter { it.isNotBlank() && !it.first().isWhitespace() && !it.startsWith("//") }
        val foreign = topLevel.filterNot { it == "}" || it == "buildscript {" || it == "plugins {" }
        assertEquals(
            emptyList(),
            foreign,
            "the root build file grew build logic: move it into a build-logic plugin (`snapsync.conventions` applies " +
                "every convention), or delete this row with the argument in the PR",
        )
    }

    private companion object {
        /** Where the integration suite's polling harness lived: the suite, the typed client and the control layer. */
        val HARNESS_MODULES = listOf("test/integration", "test/client", "test/control")
    }
}
