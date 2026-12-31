package pl.przeor.photocleaner.analysis

import pl.przeor.photocleaner.vision.SignatureExtractor
import pl.przeor.photocleaner.vision.SyntheticImages
import pl.przeor.photocleaner.vision.VisualSignature
import java.io.File

/** A photo as the matcher sees it; every test names only what it is about. */
internal fun photo(
    key: String,
    pHash: Long = 0L,
    dHash: Long = 0L,
    aHash: Long = 0L,
    histogram: FloatArray = floatArrayOf(1f),
    look: VisualSignature = ROOM,
    width: Int = 4000,
    height: Int = 3000,
    size: Long = 1_000_000L,
    lastModified: Long = 0L,
    takenAt: Long? = null,
    latitude: Double? = null,
    longitude: Double? = null,
) = ImageFeatures(
    file = File(key),
    size = size,
    lastModified = lastModified,
    width = width,
    height = height,
    aHash = aHash,
    dHash = dHash,
    pHash = pHash,
    histogram = histogram,
    look = look,
    latitude = latitude,
    longitude = longitude,
    takenAt = takenAt,
)

private val ROOM = SignatureExtractor.extract(SyntheticImages.room())

/** A hash that differs from 0 in exactly [count] bits. */
internal fun bits(count: Int): Long = if (count >= 64) -1L else (1L shl count) - 1

internal const val MINUTE = 60_000L
