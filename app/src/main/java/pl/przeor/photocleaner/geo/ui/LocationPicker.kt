package pl.przeor.photocleaner.geo.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.ImageLoader
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import pl.przeor.photocleaner.geo.meta.Parsers
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.model.MediaFile
import java.io.File
import kotlin.math.max

/**
 * Full-screen picker for setting a file's position by hand: tap the OpenStreetMap map to drop the
 * pin, or type the coordinates. The text field is the single source of truth: a tap fills it in
 * and typing moves the pin, so what gets written is always what the field shows.
 *
 * The map tiles are the only thing this app ever loads from the network.
 */
@Composable
fun LocationPicker(
    file: MediaFile,
    /** Where the map opens (a proposal's position, or the last one set by hand); null shows the world. */
    start: GpsData?,
    imageLoader: ImageLoader,
    onPick: (latitude: Double, longitude: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    // `0, 0` means "no position" everywhere in this app, so it cannot be chosen either.
    val picked = remember(text) { Parsers.parseLatLon(text)?.takeUnless { it.isZero } }
    // True when the text was typed rather than produced by a tap: only then does the map move to the pin.
    var typed by remember { mutableStateOf(false) }

    val map = remember { createMap(context, start) }
    val pin = remember(map) {
        Marker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            setInfoWindow(null) // no bubble when the pin itself is tapped
        }
    }

    DisposableEffect(map) {
        // Added below every other overlay, so a tap on the pin is not also a tap on the map.
        val taps = MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                typed = false
                text = Parsers.formatLatLon(p.latitude, p.longitude)
                return true
            }

            override fun longPressHelper(p: GeoPoint): Boolean = false
        })
        map.overlays.add(0, taps)
        onDispose { map.overlays.remove(taps) }
    }

    LaunchedEffect(picked) {
        map.overlays.remove(pin)
        if (picked != null) {
            val point = GeoPoint(picked.latitude, picked.longitude)
            pin.position = point
            map.overlays.add(pin)
            if (typed) map.controller.animateTo(point, max(map.zoomLevelDouble, TYPED_ZOOM), null)
        }
        map.invalidate()
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(map, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            map.onPause()
            map.onDetach()
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Thumbnail(file, imageLoader, Modifier.size(44.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Set location on the map", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (file.folder.isEmpty()) file.name else "${file.folder}/${file.name}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(factory = { map }, modifier = Modifier.fillMaxSize())
            // Attribution required by the OpenStreetMap licence.
            Text(
                "© OpenStreetMap contributors",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Black,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(Color.White.copy(alpha = 0.7f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }

        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            val invalid = text.isNotBlank() && picked == null
            OutlinedTextField(
                value = text,
                onValueChange = {
                    typed = true
                    text = it
                },
                label = { Text("Latitude, longitude") },
                singleLine = true,
                isError = invalid,
                supportingText = {
                    Text(
                        if (invalid) "Not a valid position – use decimal degrees, e.g. 52.2297, 21.0122"
                        else "Tap the map to drop the pin, or type the coordinates",
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = { picked?.let { onPick(it.latitude, it.longitude) } },
                enabled = picked != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Use this location")
            }
        }
    }
}

private fun createMap(context: Context, start: GpsData?): MapView {
    // osmdroid keeps its settings in a process-wide singleton. Tiles are cached in the app's own
    // cache folder, and the tile servers require a user agent that identifies the app.
    val base = File(context.cacheDir, "osmdroid")
    val tiles = File(base, "tiles").apply { mkdirs() }
    Configuration.getInstance().apply {
        setUserAgentValue(context.packageName)
        setOsmdroidBasePath(base)
        setOsmdroidTileCache(tiles)
    }
    return MapView(context).apply {
        setTileSource(TileSourceFactory.MAPNIK)
        setMultiTouchControls(true)
        setTilesScaledToDpi(true) // keeps the street names readable on dense screens
        setHorizontalMapRepetitionEnabled(false)
        setVerticalMapRepetitionEnabled(false)
        setScrollableAreaLimitLatitude(MapView.getTileSystem().maxLatitude, MapView.getTileSystem().minLatitude, 0)
        setMinZoomLevel(MIN_ZOOM)
        controller.setZoom(if (start != null) START_ZOOM else WORLD_ZOOM)
        controller.setCenter(if (start != null) GeoPoint(start.latitude, start.longitude) else GeoPoint(WORLD_LATITUDE, WORLD_LONGITUDE))
    }
}

private const val MIN_ZOOM = 2.0
private const val WORLD_ZOOM = 2.5
private const val WORLD_LATITUDE = 30.0
private const val WORLD_LONGITUDE = 10.0
/** Street level: a proposal or the previous manual pick is usually within walking distance. */
private const val START_ZOOM = 16.0
/** The least zoom the map jumps to when coordinates are typed in. */
private const val TYPED_ZOOM = 15.0
