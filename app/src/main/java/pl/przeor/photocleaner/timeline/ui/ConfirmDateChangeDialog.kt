package pl.przeor.photocleaner.timeline.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.przeor.photocleaner.timeline.PendingChange
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.timeline.meta.DateWriter
import pl.przeor.photocleaner.timeline.model.DateSource
import pl.przeor.photocleaner.timeline.model.ZoneInfo
import pl.przeor.photocleaner.timeline.model.ZoneResolver
import pl.przeor.photocleaner.timeline.model.ZoneSource
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * "Are you sure?" dialog shown after a drop, with the current and the new capture date, the time
 * zone the new date will be written in, and a slider to fine-tune the minutes.
 */
@Composable
fun ConfirmDateChangeDialog(
    pending: PendingChange,
    /** The zones of the files on the timeline: a video without a zone of its own borrows one of them at its new date. */
    zones: ZoneResolver,
    saving: Boolean,
    /** Whether the file's modification time can be set too (needs "all files access"). */
    fileTimeAllowed: Boolean,
    onRequestFileTimeAccess: () -> Unit,
    /** The instant to write and the zone it is shown in; the zone can differ from the one proposed for a file that borrows it. */
    onConfirm: (finalTime: Long, zone: ZoneId) -> Unit,
    onDismiss: () -> Unit,
) {
    val item = pending.item
    val supported = pending.support != DateWriter.Support.NONE
    val deviceZone = remember { ZoneId.systemDefault() }
    val proposed = remember(pending.newTime, pending.zone) { Instant.ofEpochMilli(pending.newTime).atZone(pending.zone) }
    var hour by remember(pending.newTime, pending.zone) { mutableIntStateOf(proposed.hour) }
    var minute by remember(pending.newTime, pending.zone) { mutableIntStateOf(proposed.minute) }
    val proposal = remember(pending.newTime, pending.zone, pending.zoneSource, pending.borrowsZone, zones, hour, minute) {
        proposalAt(pending.newTime, ZoneInfo(pending.zone, pending.zoneSource), hour, minute, zones.takeIf { pending.borrowsZone })
    }
    val adjustedTime = proposal.first
    val shown = proposal.second
    // Between files of two time zones a borrowed zone may not let the time of day be what was set.
    val shownAsSet = remember(adjustedTime, shown.zone, hour, minute) {
        Instant.ofEpochMilli(adjustedTime).atZone(shown.zone).let { it.hour == hour && it.minute == minute }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(if (pending.fromFileName) R.string.dialog_title_name_date else R.string.dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(64.dp).clip(RoundedCornerShape(6.dp))) {
                        Thumbnail(item, Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.folder.isNotEmpty()) {
                            Text(
                                text = item.folder,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                val oldZone = pending.currentZone
                DateRow(
                    label = stringResource(R.string.dialog_old_date),
                    value = item.takenAt?.let { Formats.dateTime(it, oldZone.zone) } ?: stringResource(R.string.dialog_no_date),
                    valueColor = if (item.takenAt == null) UndatedRed else Color.Unspecified,
                    detail = item.takenAt?.takeIf { oldZone.source != ZoneSource.DEVICE }?.let {
                        stringResource(R.string.dialog_timezone, Formats.zoneLabel(oldZone.zone, it)) + " · " + zoneSourceText(oldZone.source)
                    },
                )
                if (item.takenAt == null) {
                    val note = when (item.timelineSource) {
                        DateSource.FILE_NAME -> stringResource(R.string.dialog_position_from_name, Formats.dateTime(item.timelineTime, deviceZone))
                        else -> stringResource(R.string.dialog_position_from_modified, Formats.dateTime(item.timelineTime, deviceZone))
                    }
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                DateRow(
                    label = stringResource(if (pending.fromFileName) R.string.dialog_new_date_from_name else R.string.dialog_new_date),
                    value = Formats.dateTime(adjustedTime, shown.zone),
                    valueColor = MaterialTheme.colorScheme.primary,
                    detail = stringResource(R.string.dialog_timezone, Formats.zoneLabel(shown.zone, adjustedTime)) + " · " + zoneSourceText(shown.source),
                )

                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.dialog_time_of_day),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = String.format(Locale.ROOT, "%02d:%02d", hour, minute),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    TimeSlider(
                        label = stringResource(R.string.dialog_hours),
                        value = hour,
                        max = 23,
                        enabled = !saving,
                        onValueChange = { hour = it },
                    )
                    TimeSlider(
                        label = stringResource(R.string.dialog_minutes),
                        value = minute,
                        max = 59,
                        enabled = !saving,
                        onValueChange = { minute = it },
                    )
                    if (!shownAsSet) {
                        Text(
                            text = stringResource(R.string.dialog_time_between_zones),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                item.takenAt?.let {
                    Text(
                        text = Formats.timeDelta(adjustedTime - it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (!supported) {
                    Text(
                        text = stringResource(R.string.dialog_unsupported, item.mime),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (supported) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Text(
                                text = stringResource(if (fileTimeAllowed) R.string.file_time_allowed else R.string.file_time_denied),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!fileTimeAllowed) {
                                TextButton(onClick = onRequestFileTimeAccess, enabled = !saving) {
                                    Text(stringResource(R.string.file_time_grant))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(adjustedTime, shown.zone) }, enabled = supported && !saving) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(R.string.dialog_confirm))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(stringResource(R.string.dialog_cancel))
            }
        },
    )
}

/** One labelled slider over whole units (hours or minutes). */
@Composable
private fun TimeSlider(label: String, value: Int, max: Int, enabled: Boolean, onValueChange: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(56.dp),
        )
        // The value belongs to the caller: a drag only reports where the thumb would go, and the
        // thumb moves when that comes back as [value].
        val state = remember(max) { SliderState(value.toFloat(), 0, 0f..max.toFloat()) }
        state.value = value.toFloat()
        Slider(
            state = state,
            onValueChange = { onValueChange(it.roundToInt().coerceIn(0, max)) },
            enabled = enabled,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DateRow(label: String, value: String, valueColor: Color, detail: String? = null) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor)
        if (detail != null) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
