package app.snapsync.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable

/**
 * The state every sheet of this design system opens with: hidden or at its full height, never resting half-way.
 * [confirmValueChange] may refuse a move — a sheet whose request is in flight refuses to hide.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberFullHeightSheetState(confirmValueChange: (SheetValue) -> Boolean = { true }): SheetState =
    rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = confirmValueChange,
    )
