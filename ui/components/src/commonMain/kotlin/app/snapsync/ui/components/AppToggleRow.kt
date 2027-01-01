package app.snapsync.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * How faint an OFF switch track is. Dark needs the lower value: the same alpha over a near-black
 * surface reads as a brighter track than it does over near-white, so matching the numbers would make
 * the two themes disagree about how "off" looks.
 */
private const val OFF_TRACK_ALPHA_LIGHT = 0.65f
private const val OFF_TRACK_ALPHA_DARK = 0.30f

/**
 * The card frame of the switch sections — the join and settings surfaces' Share and Receive, which are two consent
 * decisions about one membership and read as one card (decision record `simplify-join-screen`, D4). Its content is a
 * sequence of [AppToggleRow]s, each followed by its consequence lines in words, separated by [AppToggleDivider]: a
 * guest reads a section as a single sentence — *this is on, and here is what that does to my phone*.
 */
@Composable
fun AppToggleCard(content: @Composable ColumnScope.() -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, scheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * A switch section's header: the [title] and its switch as ONE toggleable row ([Role.Switch]).
 *
 * The whole row is the tap target; the switch itself is drawing only ([SectionSwitch]). Two live targets in one row
 * double-fire the toggle — it flips and flips back, reading as a dead control — so there is exactly one node, and
 * assistive tech announces one on/off switch for the section.
 */
@Composable
fun AppToggleRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .heightIn(min = 56.dp)
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = scheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        // The row owns the gesture and the semantics; the switch is drawing only.
        SectionSwitch(checked = checked)
    }
}

/** The full-width seam between two switch sections sharing an [AppToggleCard]. */
@Composable
fun AppToggleDivider() {
    HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * The section switch, hand-drawn to iOS metrics: a 51×31 capsule track, a 27dp white thumb with a soft
 * shadow, no border. Material 3's `Switch` is visually Android — a thicker track and an *outlined,
 * undersized* thumb when off — and these two switches are the most prominent controls on the join
 * surface, so they are the worst possible place for the app to read as a port. The white thumb is
 * deliberate in both themes (it is the iOS look), and the off-track is derived from an existing token,
 * so the frozen palette stays frozen.
 *
 * Drawing only: the enclosing row carries the `toggleable`/`Role.Switch` semantics and the gesture.
 * The thumb slide honours reduce-motion by snapping ([LocalReduceMotion]).
 */
@Composable
internal fun SectionSwitch(checked: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val target = if (checked) 22.dp else 2.dp
    val thumbOffset by animateDpAsState(target)
    val offset = if (LocalReduceMotion.current) target else thumbOffset
    // Off-track: onSurfaceVariant@30% measured only ~1.5:1 on the light surface — a track that barely
    // registers. Light is raised to 65% (~2.8:1 non-text) so the off state reads as a control; it stays a
    // muted neutral, never the brand green, so it cannot be mistaken for "on". Dark already read (the thumb
    // slide plus the green on-fill carry the state) and is left at 30%.
    val offAlpha = if (appIsDark()) OFF_TRACK_ALPHA_DARK else OFF_TRACK_ALPHA_LIGHT
    Box(
        modifier = Modifier
            .size(width = 51.dp, height = 31.dp)
            .background(
                color = if (checked) scheme.primary else scheme.onSurfaceVariant.copy(alpha = offAlpha),
                shape = RoundedCornerShape(percent = 50),
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .offset(x = offset)
                .size(27.dp)
                .shadow(elevation = 2.dp, shape = CircleShape)
                .background(color = Color.White, shape = CircleShape),
        )
    }
}

/**
 * A plain consequence sentence under an [AppToggleRow] — muted, small, the surface's quiet voice.
 * Used for "nothing of yours leaves this phone", the origin-exclusions note, and where arriving photos
 * land. Owns its own left/right padding so it aligns with the section header above it.
 */
@Composable
fun AppSectionNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 10.dp),
    )
}
