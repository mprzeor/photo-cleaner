package pl.przeor.photocleaner.timeline.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import pl.przeor.photocleaner.R
import pl.przeor.photocleaner.timeline.model.ZoneSource

/** Human-readable origin of a time zone shown next to a date. */
@Composable
fun zoneSourceText(source: ZoneSource): String = when (source) {
    ZoneSource.FILE -> stringResource(R.string.zone_from_file)
    ZoneSource.NEIGHBOUR -> stringResource(R.string.zone_from_neighbour)
    ZoneSource.INFERRED -> stringResource(R.string.zone_inferred)
    ZoneSource.DEVICE -> stringResource(R.string.zone_from_device)
}
