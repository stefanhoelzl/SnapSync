package app.snapsync.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * One of a row of mutually exclusive choices — the share range's presets, how long guests can join: a selected chip is
 * filled in the brand's container tone, the rest are outlined. Each is one click target with the radio-button role and
 * its selection stated. [hint] is what the tap does, read out where the label alone does not say it (Custom opens the
 * calendar).
 */
@Composable
fun AppChoiceChip(label: String, selected: Boolean, hint: String? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = CircleShape // 50% corners: a pill on a wider-than-tall chip
    Box(
        modifier = Modifier
            .border(1.dp, if (selected) scheme.primary else scheme.outlineVariant, shape)
            .background(if (selected) scheme.primaryContainer else scheme.surface, shape)
            .clickable(onClickLabel = hint, role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 11.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            ),
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
        )
    }
}
