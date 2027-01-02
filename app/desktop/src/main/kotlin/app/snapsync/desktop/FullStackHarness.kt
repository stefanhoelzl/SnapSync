@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package app.snapsync.desktop

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import app.snapsync.dates.JvmDateFormatting
import app.snapsync.inbound.CompositionOnly
import app.snapsync.inbound.Log
import app.snapsync.inbound.LogLine
import app.snapsync.inbound.LogWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.newSingleThreadContext

/**
 * The **full-stack world harness** (`:app:desktop:run`, `docs/testing.md`, "The desktop harness (`:app:desktop`)"): the
 * real `StatusScreen` in a phone frame on the left — rendering exactly what the app the JVM root composed showed on its
 * screen, never forged — and a **world inspector** on the right that plays the device's mocks through a single
 * [WorldInspectorController]. The operator plays the OS: **Invoke extension** runs one `process()`-shaped cycle by
 * hand, and the app's own uploader — which runs as on a phone — waits for the operator to land its transfers.
 *
 * It is where every UI state is reviewed without a device: each is reachable through the inspector's levers — the
 * screens the app shows only while it waits by holding what it waits on — and none is forged. Thin wiring + Compose
 * only; the app is `:app:jvm`'s, the levers are the mocks' operator faces.
 */
fun main() = application {
    // `-Psnapsync.attach=<url>` mirrors a remote control-channel host instead of composing a world (see
    // [MirrorHarnessRoot]); the run task forwards it as this system property.
    val attach = System.getProperty("snapsync.attach")?.takeIf { it.isNotBlank() }
    Window(
        onCloseRequest = ::exitApplication,
        title = if (attach == null) "SnapSync — full-stack world" else "SnapSync — mirror of $attach",
        state = WindowState(size = DpSize(WORLD_WIDTH.dp, WORLD_HEIGHT.dp)),
    ) {
        if (attach == null) WorldHarnessRoot() else MirrorHarnessRoot(attach)
    }
}

/** The world harness window's size — shared with the headless driver, which sizes its scene to match. */
const val WORLD_WIDTH: Int = 1240
const val WORLD_HEIGHT: Int = 950

/**
 * The harness's whole content, lifted out of the `Window` lambda so it can also be composed **without**
 * a window — `:test:harness-driver` renders exactly this into an offscreen scene, where the real stack
 * turns identically: the app's `scope.launch` work runs, and **Invoke extension** completes a real
 * upload cycle. Keeping it one composable is what makes the driver drive the *shipped* harness rather
 * than a copy of it.
 */
@OptIn(DelicateCoroutinesApi::class)
@Composable
fun WorldHarnessRoot() {
    // NOT `rememberCoroutineScope()` (`docs/testing.md`, "The desktop harness (`:app:desktop`)"). That scope is bound
    // to the AWT event thread, which would compose the real core on the UI thread — the one shape the dispatcher-lane
    // law forbids, and one no mechanical gate can see here because a UI-bound scope names no main-thread dispatcher. A
    // serial, non-UI lane mirrors the device shell, so this harness exercises the threading it claims to reproduce: it
    // is the only place presentation state produced off the UI thread meets the real graph without a device.
    val lane = remember { newSingleThreadContext("harness-composition") }
    val scope = remember { CoroutineScope(SupervisorJob() + lane) }
    val controller = remember { WorldInspectorController(scope, lane) }
    // Phone-pane theme override (test equipment): default Light, and held OUTSIDE the
    // `key(generation)` block below so a preset (fresh app) does not reset it.
    var dark by remember { mutableStateOf(false) }

    // Engine console tap: funnel the real stack's log into the inspector footer. Installed once; a pure read of
    // existing log output (no change to the app).
    remember {
        @OptIn(CompositionOnly::class)
        Log.install(listOf(ConsoleLogWriter(controller::appendConsole)))
        Unit
    }

    val dateFormatting = remember { JvmDateFormatting() }
    MaterialTheme {
        Surface {
            Row(modifier = Modifier.padding(16.dp)) {
                // The phone: what the app showed on its screen, and the taps it gets back. Keyed on the
                // generation so a preset (fresh app) re-binds the pane to the new app's screen.
                key(controller.generation) {
                    ScreenPane(
                        shown = controller.shown,
                        dateFormatting = dateFormatting,
                        onIntent = controller::tap,
                        darkThemeOverride = dark,
                    )
                }
                WorldInspector(
                    controller,
                    dark = dark,
                    onDarkChange = { dark = it },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        }
    }
}

/** A [LogWriter] that forwards each formatted line to the engine console. */
private class ConsoleLogWriter(private val onLine: (String) -> Unit) : LogWriter {
    override fun write(line: LogLine) {
        val text = buildString {
            append('[').append(line.level.name.first()).append('/').append(line.tag).append("] ").append(line.text())
            line.cause?.message?.let { append(" | ").append(it) }
        }
        onLine(text)
    }
}
