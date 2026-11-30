package app.snapsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import app.snapsync.ui.components.AppChoiceChip
import app.snapsync.ui.components.AppChoiceSheet
import app.snapsync.ui.components.AppFooterTextActions
import app.snapsync.ui.components.KeepOpenTextAction
import app.snapsync.ui.components.LocalDateFormats
import app.snapsync.ui.components.StatusHint
import app.snapsync.ui.resources.Res
import app.snapsync.ui.resources.cancel
import app.snapsync.ui.resources.duration_days
import app.snapsync.ui.resources.keep_open_body
import app.snapsync.ui.resources.keep_open_chip
import app.snapsync.ui.resources.keep_open_choice
import app.snapsync.ui.resources.keep_open_hint
import app.snapsync.ui.resources.keep_open_hint_undated
import app.snapsync.ui.resources.keep_open_title
import app.snapsync.ui.resources.keep_open_when_it_ends
import app.snapsync.ui.state.KeepOpenChoice
import app.snapsync.ui.state.KeepOpenRow
import app.snapsync.ui.state.KeepOpenSheet
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// How long others may still join an event being created: the form's row, and the sheet Create opens for a range already
// over left at "until it ends" (decision record `changes/open-until-for-every-event`).

/**
 * Until when others can join: "until it ends", the preset, or a number of days — each beside the day it leads to once
 * the end time is set — and, while a number is chosen, what that means: others still join and share until then, and
 * the photos are held only for a limited time. It never promises they are deleted on that day.
 */
@Composable
internal fun KeepOpenChoices(row: KeepOpenRow, onChoose: (days: Int?) -> Unit) {
    val dates = LocalDateFormats.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            AppChoiceChip(
                label = stringResource(Res.string.keep_open_when_it_ends),
                selected = row.chosen == null,
            ) { onChoose(null) }
            for (choice in row.choices) {
                AppChoiceChip(
                    label = choice.label(Res.string.keep_open_chip) { dates.format(it.atMidnight(), "MMMd") },
                    selected = row.chosen == choice.days,
                ) { onChoose(choice.days) }
            }
        }
        row.choices.firstOrNull { it.days == row.chosen }?.let { chosen ->
            val until = chosen.until
            StatusHint(
                if (until == null) {
                    stringResource(Res.string.keep_open_hint_undated)
                } else {
                    stringResource(Res.string.keep_open_hint, dates.format(until.atMidnight(), "MMMEd"))
                },
            )
        }
    }
}

/**
 * The question Create asks first for a range that is already over, its row left at "until it ends": how long others
 * may still join — a choice each, beside the day it leads to, every one creating at once — or Cancel, which keeps the
 * form.
 */
@Composable
internal fun KeepOpenQuestion(sheet: KeepOpenSheet, actions: CreateActions) {
    val dates = LocalDateFormats.current
    AppChoiceSheet(
        title = stringResource(Res.string.keep_open_title),
        body = stringResource(Res.string.keep_open_body),
        cancelLabel = stringResource(Res.string.cancel),
        onDismiss = actions.onKeepOpenDismiss,
    ) {
        for (choice in sheet.choices) {
            val label = choice.label(Res.string.keep_open_choice) { dates.format(it.atMidnight(), "MMMEd") }
            AppFooterTextActions { KeepOpenTextAction(label = label, onClick = { actions.onKeepOpenFor(choice.days) }) }
        }
    }
}

/**
 * A choice of days as [withDay] words it beside its day, [formatted] as the surface has room for — or the number of
 * days alone while there is no day yet (the form's end time not set; the sheet always has one).
 */
@Composable
private fun KeepOpenChoice.label(withDay: StringResource, formatted: (LocalDate) -> String): String {
    val count = pluralStringResource(Res.plurals.duration_days, days, days)
    val day = until ?: return count
    return stringResource(withDay, count, formatted(day))
}

private fun LocalDate.atMidnight() = LocalDateTime(this, LocalTime(0, 0))
