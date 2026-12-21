package pl.przeor.photocleaner.analysis

import android.net.Uri

/** A photo as the matcher sees it; every test names only what it is about. */
internal fun photo(
    key: String,
    pHash: Long = 0L,
    dHash: Long = 0L,
    aHash: Long = 0L,
    histogram: FloatArray = floatArrayOf(1f),
    width: Int = 4000,
    height: Int = 3000,
    size: Long = 1_000_000L,
    lastModified: Long = 0L,
    takenAt: Long? = null,
    latitude: Double? = null,
    longitude: Double? = null,
) = ImageFeatures(
    key = key,
    uri = Uri.parse("content://test/$key"),
    name = "$key.jpg",
    size = size,
    lastModified = lastModified,
    width = width,
    height = height,
    aHash = aHash,
    dHash = dHash,
    pHash = pHash,
    histogram = histogram,
    latitude = latitude,
    longitude = longitude,
    takenAt = takenAt,
)

/** A hash that differs from 0 in exactly [count] bits. */
internal fun bits(count: Int): Long = if (count >= 64) -1L else (1L shl count) - 1

internal const val MINUTE = 60_000L
