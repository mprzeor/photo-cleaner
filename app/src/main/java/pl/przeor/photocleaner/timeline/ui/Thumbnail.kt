package pl.przeor.photocleaner.timeline.ui

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import pl.przeor.photocleaner.timeline.model.MediaItem

/** Preview of a photo or the first frame of a video; cropped to a square by default. */
@Composable
fun Thumbnail(
    item: MediaItem,
    modifier: Modifier = Modifier,
    sizePx: Int = 320,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val context = LocalContext.current
    val request = remember(item.uri, item.lastModified, sizePx) {
        val cacheKey = "${item.key}@${item.lastModified}@$sizePx"
        ImageRequest.Builder(context)
            .data(item.uri)
            .size(sizePx)
            .memoryCacheKey(cacheKey)
            .crossfade(true)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = item.name,
        contentScale = contentScale,
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant),
    )
}
