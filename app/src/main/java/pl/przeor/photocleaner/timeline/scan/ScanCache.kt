package pl.przeor.photocleaner.timeline.scan

import pl.przeor.photocleaner.timeline.model.CameraInfo
import pl.przeor.photocleaner.timeline.model.SamsungMarker
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.time.ZoneId
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/**
 * What a scan learned about one file, kept between runs of the app so that the file does not have
 * to be opened and parsed again while it stays the same.
 */
data class CachedFile(
    val documentId: String,
    val name: String,
    val folder: String,
    val mime: String,
    val size: Long,
    val lastModified: Long,
    val isVideo: Boolean,
    val takenAt: Long?,
    val zoneOffsetSeconds: Int?,
    val camera: CameraInfo,
) {
    /**
     * True when a file listed with this [size] and [lastModified] is still the one that was read.
     * Every write that changes what is kept here changes the modification time, so the pair is
     * enough: the one write that gives a file its time back, a position written by the Geo part,
     * changes nothing that is read for the timeline. A provider that reports no time (0) gives
     * nothing to compare, and such files are always read again.
     */
    fun stillDescribes(size: Long, lastModified: Long, isVideo: Boolean): Boolean =
        lastModified > 0L && this.lastModified == lastModified && this.size == size && this.isVideo == isVideo

    /**
     * True when [takenAt] may have been worked out with the time zone the device was set to when
     * the file was read. A file that gives its date without a zone (EXIF of most cameras: "10:00",
     * nothing more) is read as local time of the device, so the same file is another moment once
     * the device is somewhere else. Such a date holds only in the zone it was read in. A date with
     * its own zone holds everywhere; so does a video's UTC time, but that cannot be told apart
     * here, and reading a video again costs only time.
     */
    val dateReadInDeviceZone: Boolean get() = takenAt != null && zoneOffsetSeconds == null
}

/** Binary form of a folder's cached files: header, entries, CRC-32 of everything before it. */
object ScanCacheCodec {
    private const val MAGIC = 0x50545343 // "PTSC"
    private const val FORMAT = 2
    private const val MAX_TEXT = 1 shl 20
    private const val MAX_FILES = 5_000_000
    private const val MAX_OFFSET_SECONDS = 18 * 3600

    /**
     * [stamp] identifies the installed build of the app: what the metadata readers extract changes
     * between builds, so a cache written by another build is not trusted. [folder] is the tree URI,
     * [zone] the id of the time zone the device was set to when the files were read.
     */
    fun write(out: OutputStream, stamp: Long, folder: String, zone: String, files: List<CachedFile>) {
        val checked = CheckedOutputStream(out, CRC32())
        val data = DataOutputStream(BufferedOutputStream(checked, 64 * 1024))
        data.writeInt(MAGIC)
        data.writeInt(FORMAT)
        data.writeLong(stamp)
        data.writeText(folder)
        data.writeText(zone)
        data.writeInt(files.size)
        for (file in files) {
            data.writeText(file.documentId)
            data.writeText(file.name)
            data.writeText(file.folder)
            data.writeText(file.mime)
            data.writeLong(file.size)
            data.writeLong(file.lastModified)
            data.writeBoolean(file.isVideo)
            data.writeBoolean(file.takenAt != null)
            data.writeLong(file.takenAt ?: 0L)
            data.writeBoolean(file.zoneOffsetSeconds != null)
            data.writeInt(file.zoneOffsetSeconds ?: 0)
            data.writeText(file.camera.make)
            data.writeText(file.camera.model)
            data.writeText(file.camera.marketingName)
            data.writeText(file.camera.software)
            data.writeText(file.camera.androidVersion)
            data.writeInt(file.camera.samsungMarkers.fold(0) { mask, marker -> mask or (1 shl marker.ordinal) })
        }
        data.flush()
        DataOutputStream(out).apply { writeLong(checked.checksum.value) }.flush()
    }

    /**
     * The cached files, or null when the data is for another build or folder, cut short or damaged.
     * When the device was in another zone than [zone] at the time, the files whose date depended
     * on that ([CachedFile.dateReadInDeviceZone]) are left out, so that they are read again.
     */
    fun read(input: InputStream, stamp: Long, folder: String, zone: String): List<CachedFile>? = try {
        val checked = CheckedInputStream(BufferedInputStream(input, 64 * 1024), CRC32())
        val data = DataInputStream(checked)
        if (data.readInt() != MAGIC || data.readInt() != FORMAT || data.readLong() != stamp || data.readText() != folder) {
            null
        } else {
            val sameZone = data.readText() == zone
            val count = data.readInt()
            if (count < 0 || count > MAX_FILES) throw IOException("Implausible file count")
            val files = ArrayList<CachedFile>(minOf(count, 4096)) // the count is not trusted before the checksum has been
            repeat(count) {
                val documentId = data.readText() ?: throw IOException("Entry without an id")
                val name = data.readText() ?: throw IOException("Entry without a name")
                val path = data.readText().orEmpty()
                val mime = data.readText().orEmpty()
                val size = data.readLong()
                val lastModified = data.readLong()
                val isVideo = data.readBoolean()
                val takenAt = data.readBoolean().let { present -> data.readLong().takeIf { present } }
                val offset = data.readBoolean().let { present -> data.readInt().takeIf { present } }
                if (offset != null && (offset < -MAX_OFFSET_SECONDS || offset > MAX_OFFSET_SECONDS)) throw IOException("Implausible zone offset")
                val camera = CameraInfo(
                    make = data.readText(),
                    model = data.readText(),
                    marketingName = data.readText(),
                    software = data.readText(),
                    androidVersion = data.readText(),
                    samsungMarkers = data.readInt().let { mask -> SamsungMarker.entries.filterTo(HashSet()) { mask and (1 shl it.ordinal) != 0 } },
                )
                files += CachedFile(documentId, name, path, mime, size, lastModified, isVideo, takenAt, offset, camera)
            }
            val computed = checked.checksum.value
            if (data.readLong() != computed) null else if (sameZone) files else files.filterNot { it.dateReadInDeviceZone }
        }
    } catch (e: IOException) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private fun DataOutputStream.writeText(text: String?) {
        if (text == null) {
            writeInt(-1)
            return
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readText(): String? {
        val length = readInt()
        if (length == -1) return null
        if (length < 0 || length > MAX_TEXT) throw IOException("Implausible text length")
        return ByteArray(length).also { readFully(it) }.toString(Charsets.UTF_8)
    }
}

/**
 * One cache file per picked folder in [dir]. A file is replaced as a whole (written next to it and
 * renamed), so a save cut short leaves the previous cache in place. Only the [maxFolders] most
 * recently saved folders are kept.
 */
class ScanCacheStore(private val dir: File, private val stamp: Long, private val maxFolders: Int = 12) {
    private val lock = Any()

    /**
     * The files remembered for [folder] that still hold with the device in [zone] (see
     * [ScanCacheCodec.read]); null when there is no usable cache.
     */
    fun load(folder: String, zone: String = ZoneId.systemDefault().id): List<CachedFile>? = synchronized(lock) {
        val file = fileFor(folder)
        if (!file.isFile) return null
        val files = try {
            file.inputStream().use { ScanCacheCodec.read(it, stamp, folder, zone) }
        } catch (e: IOException) {
            null
        }
        if (files == null) file.delete() // written by another build, or damaged: of no further use
        files
    }

    /** Remembers [files] of [folder], read while the device was set to [zone]. */
    fun save(folder: String, files: List<CachedFile>, zone: String = ZoneId.systemDefault().id) = synchronized(lock) {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("Cannot create the cache folder")
        val target = fileFor(folder)
        val temp = File(dir, target.name + TEMP)
        try {
            FileOutputStream(temp).use { out ->
                ScanCacheCodec.write(out, stamp, folder, zone, files)
                out.fd.sync()
            }
            if (!temp.renameTo(target)) throw IOException("Cannot store the scan cache")
        } finally {
            temp.delete()
        }
        prune(target)
    }

    fun clear(folder: String) = synchronized(lock) {
        fileFor(folder).delete()
        Unit
    }

    /** Drops the caches of the folders that were saved longest ago, and leftovers of interrupted saves. */
    private fun prune(justSaved: File) {
        val all = dir.listFiles().orEmpty()
        all.filter { it.name.endsWith(TEMP) }.forEach { it.delete() }
        all.filter { it.name.endsWith(SUFFIX) && it != justSaved }
            .sortedByDescending { it.lastModified() }
            .drop(maxFolders - 1)
            .forEach { it.delete() }
    }

    private fun fileFor(folder: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(folder.toByteArray(Charsets.UTF_8))
        return File(dir, hash.take(16).joinToString("") { "%02x".format(it) } + SUFFIX)
    }

    private companion object {
        const val SUFFIX = ".scan"
        const val TEMP = ".tmp"
    }
}
