package pl.przeor.photocleaner.geo

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.files.FileTimes
import pl.przeor.photocleaner.files.SafeWriter
import pl.przeor.photocleaner.geo.meta.Mp4GpsWriter
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.atom
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.ftyp
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.mdat
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.stco
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.trak
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.xyz
import pl.przeor.photocleaner.geo.meta.withTarget
import pl.przeor.photocleaner.geo.model.DateSource
import pl.przeor.photocleaner.geo.model.GpsData
import pl.przeor.photocleaner.geo.model.MediaFile
import java.io.File
import java.io.IOException

/** A position written to a file on disk, and taken back. */
class FixOperationsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val warsaw = GpsData(52.2297, 21.0122)
    private val shot = 1_714_557_600_000L // 2024-05-01T10:00:00Z
    private val operations by lazy { FixOperations(SafeWriter(File(temp.root, "undo")) { _, _ -> FileTimes.Result.UPDATED }) }

    private fun media(name: String, mime: String, bytes: ByteArray): MediaFile {
        val file = temp.newFile(name).also { it.writeBytes(bytes); it.setLastModified(shot) }
        return MediaFile(
            file = file, folder = "", mime = mime, size = file.length(), isVideo = mime.startsWith("video/"),
            gps = null, gpsZero = false, takenAt = null, takenAtSource = DateSource.NONE,
        )
    }

    private fun photo() = media("photo.jpg", "image/jpeg", javaClass.getResourceAsStream("/exif/photo.jpg")!!.use { it.readBytes() })

    private fun video(vararg more: ByteArray) =
        media("clip.mp4", "video/mp4", ftyp + mdat + atom("moov", atom("mvhd", ByteArray(100)), trak(stco(ftyp.size + 8L)), *more))

    @Test
    fun `a photo gets the position, keeps its time and is put back`() {
        val photo = photo()
        val before = photo.file.readBytes()

        val written = operations.setLocation(photo, warsaw)

        val latLong = ExifInterface(photo.file).latLong!!
        assertEquals(warsaw.latitude, latLong[0], 1e-6)
        assertEquals(warsaw.longitude, latLong[1], 1e-6)
        assertEquals(shot, photo.file.lastModified())

        operations.undo(written)
        assertArrayEquals(before, photo.file.readBytes())
        assertEquals(shot, photo.file.lastModified())
    }

    @Test
    fun `a video gets the position, keeps its time and is put back`() {
        val video = video()
        val before = video.file.readBytes()

        val written = operations.copyFrom(video, photo().copy(gps = GpsData(52.22971234, 21.01224321, 110.0)))

        assertEquals("+52.2297+021.0122/", withTarget(video.file, block = Mp4GpsWriter::readLocation))
        assertEquals("what is shown is what the video holds", warsaw, written.gps)
        assertEquals(shot, video.file.lastModified())

        operations.undo(written)
        assertArrayEquals(before, video.file.readBytes())
        assertEquals(shot, video.file.lastModified())
    }

    @Test
    fun `a position the scan did not find is not written over`() {
        val photo = photo().also { ExifInterface(it.file).apply { setLatLong(-33.8688, 151.2093); saveAttributes() } }
        val video = video(atom("udta", xyz("-33.8688+151.2093/")))
        for (target in listOf(photo, video)) {
            val before = target.file.readBytes()

            assertThrows(IOException::class.java) { operations.setLocation(target, warsaw) }

            assertArrayEquals(before, target.file.readBytes())
        }
    }
}
