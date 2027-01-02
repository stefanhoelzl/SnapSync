package app.snapsync.desktop

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.snapsync.domain.trust.DeviceRefusal
import app.snapsync.ports.EncryptionSlots
import app.snapsync.ports.LibraryGrant
import app.snapsync.ports.NetworkAccess
import app.snapsync.ports.TransferFailure
import kotlin.time.Instant

/** The failures a live job can be given, by the label its button shows. */
private val JOB_FAILURES = listOf(
    "Net" to TransferFailure("network"),
    "Http" to TransferFailure("http:500"),
    "Cxl" to TransferFailure("cancelled"),
    "Unk" to TransferFailure("forced"),
)

/**
 * The world-inspector control panel (`docs/testing.md`, "The desktop harness (`:app:desktop`)"): raw Material 3,
 * **never** App* (test equipment). Every control routes through the single
 * [WorldInspectorController]; no composable mutates the app or its mocks inline. Two-column paired sections fill
 * the width and cut scroll. The panel reads the controller's recomputed [InspectorSnapshot].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorldInspector(
    controller: WorldInspectorController,
    dark: Boolean,
    onDarkChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val snap = controller.snapshot
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // ---- Phone-pane theme (test-only view control; no world state) --------------------------
        Header("Theme (phone pane)")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(checked = dark, onCheckedChange = onDarkChange, modifier = Modifier.testTag("theme-dark"))
            Text(if (dark) "Dark" else "Light")
        }

        // ---- Presets + the OS invocation --------------------------------------------------------
        Header("Presets")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { controller.presetClean() }) { Text("Clean") }
            Button(onClick = { controller.presetEnrolled() }) { Text("Enrolled") }
            Button(onClick = { controller.presetFreshJoin() }) { Text("Fresh join") }
            Button(onClick = { controller.presetReprovisionDedup() }) { Text("Re-provision (dedup)") }
            Button(onClick = { controller.presetForeignDownload() }) { Text("Foreign download") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { controller.invokeExtension() }) { Text("▶ Invoke extension") }
            OutlinedButton(onClick = { controller.fireHeartbeat() }) { Text("Heartbeat") }
        }

        // ---- Membership -------------------------------------------------------------------------
        Header("Membership")
        Text("Permission")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { controller.setPermission(LibraryGrant.NOT_DETERMINED) },
            ) { Text("Not determined") }
            OutlinedButton(onClick = { controller.setPermission(LibraryGrant.DENIED) }) { Text("Denied") }
            OutlinedButton(onClick = { controller.setPermission(LibraryGrant.LIMITED) }) { Text("Limited") }
            OutlinedButton(onClick = { controller.setPermission(LibraryGrant.GRANTED) }) { Text("Granted") }
        }
        NetworkLevers(controller)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Next request → ")
            RadioButton(selected = controller.armedGrants, onClick = { controller.armNextRequest(true) })
            Text("grants")
            RadioButton(selected = !controller.armedGrants, onClick = { controller.armNextRequest(false) })
            Text("denies")
        }
        Text("Joined event: ${snap.joinedEventId ?: "— none —"}", maxLines = 1, overflow = TextOverflow.Ellipsis)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Both sides of the event's START, drivable through the real stack. "started" is
            // the ordinary case. "not started" is the interesting one:
            // the event's start is in the future, so the membership shares NO photo yet — invoking the
            // extension must leave the backend column empty while the phone frame reads the clock line.
            OutlinedButton(onClick = { controller.createEvent("Harness event", PAST_START, PAST_END) }) {
                Text("Create event (started)")
            }
            OutlinedButton(onClick = { controller.createEvent("Future event", FUTURE_START, FUTURE_END) }) {
                Text("Create event (not started)")
            }
            LifeLevers(controller, snap.joinedEventId)
        }

        // ---- Gallery | Backend ------------------------------------------------------------------
        Header("Gallery  ▏  Backend")
        TwoUp(
            left = {
                Button(onClick = { controller.addAsset() }) { Text("+ Add asset") }
                // Selection policy: each of these adds a real asset to
                // the gallery that the policy EXCLUDES — it must appear here and then never upload, never
                // enter the union, and never inflate N. "+ 1080p video" is the control: it is BELOW the
                // image floor but above the video floor, so it must still upload.
                Faint("selection policy — these must NOT upload (except the video):")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PolicyAsset.entries.forEach { kind ->
                        OutlinedButton(onClick = { controller.addPolicyAsset(kind) }) { Text(kind.label) }
                    }
                    OutlinedButton(onClick = { controller.addWhatsAppAlbumPhoto() }) { Text("+ WhatsApp album") }
                }
                if (snap.galleryRows.isEmpty()) Faint("(empty gallery)")
                snap.galleryRows.forEach { row ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { controller.removeAsset(row.assetId) }) { Text("✕") }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            buildString {
                                append(row.assetId)
                                if (row.imported) append("  ⬇ imported (never uploads)")
                                if (row.policyExcluded) append("  🚫 policy-excluded")
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            right = {
                OutlinedButton(
                    enabled = snap.joinedEventId != null,
                    onClick = { controller.injectForeignDevice() },
                ) { Text("+ Inject device") }
                snap.backend.forEach { dev ->
                    Text((if (dev.own) "own · " else "") + dev.deviceId, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (dev.objects.isEmpty()) Faint("   (no objects)")
                    dev.objects.forEach { obj -> Faint("   $obj") }
                }
            },
        )

        // ---- Upload jobs | Downloads ------------------------------------------------------------
        Header("Upload jobs  ▏  Downloads")
        TwoUp(
            left = {
                Faint("job limit: " + if (snap.jobLimit == Int.MAX_VALUE) "∞" else snap.jobLimit.toString())
                if (snap.jobs.isEmpty()) Faint("(no live jobs)")
                snap.jobs.forEach { job ->
                    Text(job.key + "  ·  attempt ${job.attempts}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = { controller.completeJob(job.key) }) { Text("✓") }
                        JOB_FAILURES.forEach { (label, error) ->
                            OutlinedButton(onClick = { controller.failJob(job.key, error) }) { Text(label) }
                        }
                    }
                }
                AppUploads(controller, snap)
            },
            right = { Downloads(controller, snap) },
        )

        // ---- Failure levers ---------------------------------------------------------------------
        Header("Failure levers")
        TwoUp(
            left = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = snap.backendOffline, onCheckedChange = { controller.setBackendOffline(it) })
                    Text(if (snap.backendOffline) "backend OFFLINE (502)" else "backend online")
                }
                RefuseAttestationLever(controller, snap)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // The membership read's THIRD state. Not a mood: an
                    // unreadable read must skip — touching no ledger, no manifest, no job — where an
                    // absent one reads as not joined. It is a switch because it is otherwise unreachable by a
                    // reviewer: the other controls reach only joined and absent, and the dev SE2 has no passcode, so
                    // no data protection, so it cannot enter this state at all. Tagged so `:test:harness-driver` can
                    // drive it headlessly: a Switch carries no text, and its label is a sibling node, so `text=`
                    // cannot reach it.
                    Switch(
                        modifier = Modifier.testTag("membership-unreadable"),
                        checked = snap.membershipUnreadable,
                        onCheckedChange = { controller.setMembershipUnreadable(it) },
                    )
                    Text(
                        if (snap.membershipUnreadable) {
                            "membership UNREADABLE (databases locked → cycle skips, ledger untouched)"
                        } else {
                            "membership readable"
                        },
                    )
                }
                OneShotLevers(controller)
            },
            right = {
                Text("Job limit")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { controller.setJobLimit(0) }) { Text("0") }
                    OutlinedButton(onClick = { controller.setJobLimit(1) }) { Text("1") }
                    OutlinedButton(onClick = { controller.setJobLimit(2) }) { Text("2") }
                    OutlinedButton(onClick = { controller.setJobLimit(Int.MAX_VALUE) }) { Text("∞") }
                }
                Holds(snap.held, controller::setHeld)
            },
        )

        // ---- Engine console footer --------------------------------------------------------------
        Header("Engine console")
        val consoleScroll = rememberScrollState()
        val lines = controller.console
        LaunchedEffect(lines.size) { consoleScroll.scrollTo(consoleScroll.maxValue) }
        Column(
            modifier = Modifier.fillMaxWidth().height(140.dp)
                .border(1.dp, Color.Gray).padding(6.dp).verticalScroll(consoleScroll),
        ) {
            if (lines.isEmpty()) Faint("(empty)")
            lines.forEach { Faint(it) }
        }
        OutlinedButton(onClick = { controller.clearConsole() }) { Text("Clear console") }
        Spacer(Modifier.height(8.dp))
    }
}

/** The app's own uploader, which runs too, over its background session: its transfers wait for the OS to land them. */
@Composable
private fun AppUploads(controller: WorldInspectorController, snap: InspectorSnapshot) {
    Faint("app uploads")
    if (snap.appUploads.isEmpty()) Faint("(no live transfers)")
    snap.appUploads.forEach { upload ->
        Text(upload.key + "  ·  attempt ${upload.attempts}", maxLines = 1, overflow = TextOverflow.Ellipsis)
        Button(onClick = { controller.completeAppUpload(upload.key) }) { Text("✓") }
    }
}

/** The download session's in-flight transfers, and the three ways the operator lets them finish. */
@Composable
private fun Downloads(controller: WorldInspectorController, snap: InspectorSnapshot) {
    Button(enabled = snap.downloads.isNotEmpty(), onClick = {
        controller.stageAllDownloads()
    }) { Text("Stage all pending") }
    Button(
        enabled = snap.downloads.isNotEmpty(),
        onClick = { controller.stageAllDownloads(WorldInspectorController.BAD_GATEWAY) },
    ) { Text("Stage as 502") }
    Button(
        enabled = snap.downloads.isNotEmpty(),
        onClick = { controller.stageAllDownloads(WorldInspectorController.SHORT_READ) },
    ) { Text("Stage short read") }
    if (snap.downloads.isEmpty()) Faint("(no pending downloads)")
    snap.downloads.forEach { dl -> Faint(dl.url) }
}

@Composable
private fun Header(text: String) {
    HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
    Text(text, modifier = Modifier.padding(top = 2.dp))
}

@Composable
private fun Faint(text: String) {
    Text(text, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Two equal-width columns for the paired sections. */
@Composable
private fun TwoUp(left: @Composable () -> Unit, right: @Composable () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { left() }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { right() }
    }
}

/**
 * The membership's Leave, and the event's life past its range: the phone's clock (and the backend's, which reads
 * the same one) set past "started"'s range — that event has ended, and a new one with the same range is created after
 * its end, the back-dated create — and the nightly sweep deleting the joined event's photos, which the phone learns on
 * its next event read.
 */
@Composable
private fun LifeLevers(controller: WorldInspectorController, joinedEventId: String?) {
    OutlinedButton(enabled = joinedEventId != null, onClick = { controller.leaveEvent() }) { Text("Leave") }
    OutlinedButton(onClick = {
        controller.lever("clock → $AFTER_PAST_END") { clock.now = Instant.parse(AFTER_PAST_END) }
    }) { Text("Clock: after the range") }
    OutlinedButton(enabled = joinedEventId != null, onClick = {
        controller.lever(
            "sweep: $joinedEventId's photos deleted",
        ) { joinedEventId?.let { backend.operator.complete(it) } }
    }) { Text("Sweep: delete photos") }
}

/**
 * Event windows for the inspector's Create controls and presets (`docs/testing.md`, "The desktop harness
 * (`:app:desktop`)"), as the create form takes them: local date-times.
 *
 * [PAST_START]..[PAST_END] is a 30-day window around `LibraryAssets.DEFAULT_DATE`, so a default-dated photo is in scope
 * and uploads. [FUTURE_START] is far enough out that it stays in the future for the life of the project — the event
 * that has not begun, which shares no photo yet.
 */
internal const val PAST_START = "2026-05-15T00:00:00"
internal const val PAST_END = "2026-06-14T00:00:00"
internal const val AFTER_PAST_END = "2026-06-20T12:00:00Z"
internal const val FUTURE_START = "2099-12-01T00:00:00"
internal const val FUTURE_END = "2099-12-31T00:00:00"

/**
 * The screens the app shows only while it waits: hold what it waits on, release to move on. Each switch is tagged
 * `hold-<name>` so `:test:harness-driver` can reach it (a Switch carries no text of its own).
 */
@Composable
private fun Holds(held: Set<String>, onChange: (String, Boolean) -> Unit) {
    Text("Hold (the app waits)")
    HOLDS.forEach { hold ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Switch(
                modifier = Modifier.testTag("hold-$hold"),
                checked = hold in held,
                onCheckedChange = { onChange(hold, it) },
            )
            Text(if (hold in held) "$hold HELD" else hold)
        }
    }
}

/** The device's network, as the operating system reports it to the app. */
@Composable
private fun NetworkLevers(controller: WorldInspectorController) {
    Text("Network")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { controller.setNetwork(NetworkAccess.Online(restricted = false)) }) { Text("Wi-Fi") }
        // Mobile data, a hotspot or Low Data Mode — where photos kept off mobile data wait.
        OutlinedButton(
            onClick = { controller.setNetwork(NetworkAccess.Online(restricted = true)) },
        ) { Text("Mobile data") }
        OutlinedButton(onClick = { controller.setNetwork(NetworkAccess.Offline) }) { Text("Offline") }
        OutlinedButton(onClick = { controller.setNetwork(NetworkAccess.Blocked) }) { Text("Blocked") }
    }
}

/**
 * The backend refusing this phone as not genuine — one button per reason the app tells. Wrapping, so no button is laid
 * out past the column's edge, where a click would land on nothing.
 */
@Composable
private fun RefuseAttestationLever(controller: WorldInspectorController, snap: InspectorSnapshot) {
    Text("refuse attestation: ${snap.refusedAttestation?.wireName ?: "off"}")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { controller.setRefusedAttestation(null) }) { Text("off") }
        DeviceRefusal.entries.forEach { reason ->
            OutlinedButton(onClick = { controller.setRefusedAttestation(reason) }) { Text(reason.wireName) }
        }
    }
}

/** The failure levers that act once: each changes the device's mocks and says so in the console. */
@Composable
private fun OneShotLevers(controller: WorldInspectorController) {
    OutlinedButton(
        onClick = {
            controller.lever("armed: next foreign import will fail (non-terminal)") {
                library.operator.failNextImport()
            }
        },
    ) { Text("Arm import failure") }
    // The joined event's key gone while the membership stays — what a restore onto a new
    // phone leaves. The status line follows at the next foreground; reopening the event's invite restores it.
    OutlinedButton(
        onClick = {
            controller.lever("the event key is lost — reopen the event's invite to restore it") {
                keychain.forget(EncryptionSlots.EVENT_KEY)
            }
        },
    ) { Text("Lose the event key") }
}
