package app.snapsync.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The screen's one glanceable fact: indicator inline to the left of the headline, with an
 * optional muted detail line beneath. Owns the hero's internal arrangement and typographic
 * hierarchy.
 */
@Composable
fun StatusHero(indicator: StatusIndicator, headline: String, detail: String? = null) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IndicatorIcon(indicator)
            Text(text = headline, style = MaterialTheme.typography.titleLarge)
        }
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private val IndicatorSize = 28.dp

@Composable
internal fun IndicatorIcon(indicator: StatusIndicator) {
    // No `else`: the `when` is exhaustive over the enum, so a case added later fails to compile here
    // rather than falling through to nothing.
    when (indicator) {
        StatusIndicator.Loading -> CircularProgressIndicator(modifier = Modifier.size(IndicatorSize))
        StatusIndicator.Error -> Glyph(Icons.Outlined.Cancel, MaterialTheme.colorScheme.error)
    }
}

// The glyphs come from the Material icon artifact (`compose.materialIconsExtended`, declared by this
// module) rather than being hand-drawn on a Canvas.
//
// The artifact is published for current Compose versions, so no component has a reason to draw its own.
//
// The glyph with its own circle is the one to pick: it reads as a badge beside the headline.

@Composable
private fun Glyph(icon: ImageVector, color: Color) {
    // No content description: the hero's headline and detail carry the meaning in text, and an icon
    // that restated them would be announced twice.
    Icon(icon, contentDescription = null, modifier = Modifier.size(IndicatorSize), tint = color)
}
