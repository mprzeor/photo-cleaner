package pl.przeor.photocleaner.timeline.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.timeline.model.CameraInfo
import pl.przeor.photocleaner.timeline.model.CameraVerdict
import pl.przeor.photocleaner.timeline.model.DateSource
import pl.przeor.photocleaner.timeline.model.MediaItem
import pl.przeor.photocleaner.timeline.model.ZoneInfo
import java.time.ZoneId

/** Shown after a tap on a thumbnail: a larger preview with the file's dates, zone, camera and name. */
@Composable
fun MediaDetailsDialog(
    item: MediaItem,
    zone: ZoneInfo,
    onOpen: () -> Unit,
    onSetNameDate: (() -> Unit)?,
    onRename: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val deviceZone = remember { ZoneId.systemDefault() }
    val shape = RoundedCornerShape(8.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(220.dp).clip(shape)) {
                    Thumbnail(item, Modifier.fillMaxSize(), sizePx = 1024, contentScale = ContentScale.Fit)
                    MarkFrames(item, shape)
                }

                DetailRow(
                    label = stringResource(R.string.details_taken),
                    value = item.takenAt?.let { Formats.dateTime(it, zone.zone) } ?: stringResource(R.string.dialog_no_date),
                    valueColor = when {
                        item.takenAt == null -> UndatedRed
                        item.dateDiffersFromName -> OtherDateOrangeText
                        else -> Color.Unspecified
                    },
                    detail = if (item.takenAt == null) {
                        when (item.timelineSource) {
                            DateSource.FILE_NAME -> stringResource(R.string.dialog_position_from_name, Formats.dateTime(item.timelineTime, deviceZone))
                            else -> stringResource(R.string.dialog_position_from_modified, Formats.dateTime(item.timelineTime, deviceZone))
                        }
                    } else {
                        null
                    },
                )
                DetailRow(
                    label = stringResource(R.string.details_zone),
                    value = Formats.zoneLabel(zone.zone, item.takenAt ?: item.timelineTime),
                    detail = zoneSourceText(zone.source),
                )
                val camera = item.camera
                DetailRow(
                    label = stringResource(R.string.details_camera),
                    value = camera.displayName ?: stringResource(
                        if (camera.isSamsungGalaxy) R.string.details_camera_samsung_unnamed else R.string.details_camera_unknown,
                    ),
                    detail = cameraVerdictText(camera),
                    detailColor = if (camera.isSamsungGalaxy) MaterialTheme.colorScheme.onSurfaceVariant else ForeignBlue,
                )
                DetailRow(
                    label = stringResource(R.string.details_file),
                    value = if (item.folder.isEmpty()) item.name else "${item.folder}/${item.name}",
                    detail = stringResource(
                        R.string.details_file_info,
                        Formats.fileSize(item.size),
                        Formats.dateTime(item.lastModified, deviceZone),
                    ),
                )
                val newName = item.cameraName(zone.zone)
                if (newName != null) {
                    TextButton(onClick = { onRename(newName) }) { Text(stringResource(R.string.details_rename, newName)) }
                } else if (!item.hasCameraName) {
                    Text(
                        text = stringResource(R.string.details_rename_no_date),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onSetNameDate != null) {
                    TextButton(onClick = onSetNameDate) { Text(stringResource(R.string.details_set_name_date)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpen) { Text(stringResource(R.string.details_open)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.details_close)) }
        },
    )
}

/** Why the file is (not) counted as a Samsung Galaxy recording, plus what else the metadata says, one line each. */
@Composable
private fun cameraVerdictText(camera: CameraInfo): String {
    val lines = ArrayList<String>()
    val cameraTags = camera.samsungMarkers.filter { it.fromCamera }.joinToString(", ") { it.tag }
    val editTags = camera.samsungMarkers.filterNot { it.fromCamera }.joinToString(", ") { it.tag }
    when (camera.verdict) {
        CameraVerdict.SAMSUNG -> lines += if (camera.namedSamsung) {
            stringResource(R.string.details_samsung_named)
        } else {
            stringResource(R.string.details_samsung_camera_data, cameraTags)
        }
        CameraVerdict.OTHER -> lines += stringResource(R.string.details_not_samsung)
        CameraVerdict.UNKNOWN -> {
            lines += stringResource(R.string.details_unknown_maker)
            lines += when {
                camera.hasOnlySamsungEditData -> stringResource(R.string.details_unknown_sef, editTags)
                camera.androidVersion != null -> stringResource(R.string.details_unknown_android, camera.androidVersion)
                else -> stringResource(R.string.details_unknown_none)
            }
        }
    }
    if (camera.verdict != CameraVerdict.UNKNOWN) {
        if (camera.hasOnlySamsungEditData) lines += stringResource(R.string.details_sef_data, editTags)
        camera.androidVersion?.let { lines += stringResource(R.string.details_android_version, it) }
    }
    camera.software?.let { lines += stringResource(R.string.details_software, it) }
    return lines.joinToString("\n")
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    valueColor: Color = Color.Unspecified,
    detail: String? = null,
    detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = detailColor)
    }
}
