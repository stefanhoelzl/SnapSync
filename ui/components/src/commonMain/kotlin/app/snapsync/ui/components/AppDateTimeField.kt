package app.snapsync.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.snapsync.ui.components.resources.Res
import app.snapsync.ui.components.resources.picker_cancel
import app.snapsync.ui.components.resources.picker_save
import app.snapsync.ui.state.PickerView
import kotlinx.datetime.plus
import org.jetbrains.compose.resources.stringResource

/**
 * A calendar week is seven columns wide. Named because `row * 7 + col` and `(cells + 6) / 7` read as
 * arithmetic noise otherwise: the first is "which cell of the grid", the second is the ceiling division
 * that asks how many rows a month needs — and `6` there is only ever `DAYS_PER_WEEK - 1`, the round-up
 * addend, not a day of the week.
 */
internal const val DAYS_PER_WEEK = 7
internal const val ROUND_UP_TO_WHOLE_WEEK = DAYS_PER_WEEK - 1

/**
 * How visible a wheel item is by its distance from the selection: the centre is solid, its immediate
 * neighbours are half-lit, and everything beyond fades to a quarter. The gradient is what makes the
 * column read as a wheel rather than a list.
 */
internal const val WHEEL_SELECTED_ALPHA = 1f
internal const val WHEEL_NEIGHBOUR_ALPHA = 0.5f
internal const val WHEEL_DISTANT_ALPHA = 0.25f

/**
 * The range picker as a dialog: the same [RangeEditor] the
 * create screen shows inline — calendar, gestures, wheels — inside a pane-centred card with a [title] and Cancel /
 * Save, and nothing else: the quick choices are on the screen beside it ([AppShareRangeRow]). It draws [picker],
 * which the app opens on the range already chosen and holds to the member's range rule, and reports each gesture to
 * [gestures].
 *
 * Save is offered only while the picker is complete; Cancel changes nothing.
 */
@Composable
internal fun RangePickerDialog(
    picker: PickerView,
    title: String,
    gestures: RangeGestures,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    PickerDialogShell(
        title = title,
        onDismiss = onDismiss,
        onConfirm = onConfirm.takeIf { picker.complete },
    ) {
        RangeEditor(picker, gestures)
    }
}

/**
 * The dialog's frame: the pane-centred popup card, its heading, the caller's content, then Cancel / Save.
 *
 * **Why a `Popup`, not an `AlertDialog`.** An M3 dialog is a *window-centered* overlay: on a real phone the
 * window IS the 390pt screen, so it centers fine, but the multi-pane desktop harness embeds the phone pane
 * in a much wider host window, and a window-centered dialog then overflows the pane's right edge (an M3 `DatePicker`
 * clips there for exactly that reason). This renders in-tree as a `Popup` positioned centred **within the pane** —
 * the enclosing full-width anchor gives [PaneCenteredProvider] the pane's own bounds — so the full picker is visible
 * at 390pt on device and in the harness alike.
 */
@Composable
private fun PickerDialogShell(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    // The full-width anchor: its bounds ARE the pane content width, so the position provider can centre the
    // card within the pane rather than within the (wider, in the harness) host window.
    Box(modifier = Modifier.fillMaxWidth()) {
        Popup(
            popupPositionProvider = remember { PaneCenteredProvider() },
            onDismissRequest = onDismiss,
            properties = PopupProperties(focusable = true),
        ) {
            Surface(
                modifier = Modifier.width(340.dp),
                shape = RoundedCornerShape(24.dp),
                color = scheme.surface,
                border = BorderStroke(1.dp, scheme.outlineVariant),
                shadowElevation = 16.dp,
            ) {
                Column(
                    modifier = Modifier
                        .padding(20.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = scheme.onSurface,
                        // Announce the dialog's title as a heading so VoiceOver states what opened.
                        modifier = Modifier.semantics { heading() },
                    )
                    content()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.weight(1f)) {
                            SecondaryButton(label = stringResource(Res.string.picker_cancel), onClick = onDismiss)
                        }
                        Box(Modifier.weight(1f)) {
                            PrimaryButton(
                                label = stringResource(Res.string.picker_save),
                                onClick = onConfirm,
                            )
                        }
                    }
                }
            }
        }
    }
}
