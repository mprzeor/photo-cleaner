package pl.przeor.photocleaner.thumbnails

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32

class ThumbnailMetadataTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun sample(format: String): File = temp.newFile("photo.$format").also { file ->
        file.writeBytes(javaClass.getResourceAsStream("/exif/photo.$format")!!.use { it.readBytes() })
    }

    private fun segment(marker: Int, content: ByteArray): ByteArray {
        val length = content.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + content
    }

    private fun jpeg(vararg segments: ByteArray): ByteArray =
        bytes(0xFF, 0xD8) + segments.fold(ByteArray(0)) { all, next -> all + next } + bytes(0xFF, 0xDA, 0, 2, 1, 2, 3, 0xFF, 0xD9)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val xmpHeader = "http://ns.adobe.com/xap/1.0/\u0000"

    @Test
    fun `EXIF, IPTC and comments are kept byte for byte, the rest is not`() {
        val exif = segment(0xE1, "Exif\u0000\u0000".toByteArray() + ByteArray(300) { it.toByte() })
        val iptc = segment(0xED, "Photoshop 3.0\u0000 caption".toByteArray())
        val comment = segment(0xFE, "comment".toByteArray())
        val original = jpeg(
            segment(0xE0, "JFIF\u0000".toByteArray()), exif, segment(0xE2, "ICC_PROFILE\u0000 P3".toByteArray()),
            segment(0xE2, "MPF\u0000".toByteArray()), iptc, comment, segment(0xDB, ByteArray(65)),
        )
        val kept = JpegMetadata.read(original.inputStream())
        assertArrayEquals(exif + iptc + comment, kept)

        val small = jpeg(segment(0xDB, ByteArray(65)))
        val thumb = ByteArrayOutputStream().also { JpegMetadata.write(kept, small, it) }.toByteArray()
        assertArrayEquals(bytes(0xFF, 0xD8) + kept + small.drop(2), thumb)
    }

    @Test
    fun `XMP loses only the marks of the gain map and of the motion photo`() {
        val xmp = """<x:xmpmeta><rdf:Description xmp:Rating="5" hdrgm:Version="1.0" GCamera:MotionPhoto="1"
            | GCamera:MotionPhotoPresentationTimestampUs="12" dc:title="Zażółć"><Container:Directory><rdf:Seq><rdf:li/></rdf:Seq>
            |</Container:Directory><dc:subject>Dubai</dc:subject></rdf:Description></x:xmpmeta>""".trimMargin()
        val kept = JpegMetadata.read(jpeg(segment(0xE1, (xmpHeader + xmp).toByteArray())).inputStream())
        val expected = """<x:xmpmeta><rdf:Description xmp:Rating="5" dc:title="Zażółć"><dc:subject>Dubai</dc:subject></rdf:Description></x:xmpmeta>"""
        assertArrayEquals(segment(0xE1, (xmpHeader + expected).toByteArray()), kept)
    }

    @Test
    fun `the marks are known under both prefixes and as elements`() {
        val xmp = """<a xmlns:hdrgm="x" hdrgm:Gamma="1.0" Camera:MotionPhoto="1" Camera:MicroVideoOffset="9" GCamera:Other="2"><GCamera:MotionPhoto>1</GCamera:MotionPhoto>""" +
            """<GContainer:Directory><b/></GContainer:Directory><hdrgm:Version>1.0</hdrgm:Version>""" +
            """<hdrgm:GainMapMax><rdf:Seq><rdf:li>2.1</rdf:li></rdf:Seq></hdrgm:GainMapMax></a>"""
        assertArrayEquals(segment(0xE1, (xmpHeader + """<a xmlns:hdrgm="x" GCamera:Other="2"></a>""").toByteArray()), JpegMetadata.ofXmp(xmp.toByteArray()))
    }

    @Test
    fun `a file that is not a whole JPEG is refused`() {
        assertThrows(IOException::class.java) { JpegMetadata.read(sample("png").inputStream()) }
        assertThrows(IOException::class.java) { JpegMetadata.read(jpeg(segment(0xE1, ByteArray(50))).copyOf(20).inputStream()) }
    }

    @Test
    fun `a real JPEG gives its EXIF with the location to the thumbnail`() {
        val original = sample("jpg")
        ExifInterface(original).apply { setLatLong(25.1972, 55.2744); saveAttributes() }
        val thumb = temp.newFile("thumb.jpg")
        val small = javaClass.getResourceAsStream("/exif/photo.jpg")!!.use { it.readBytes() }
        thumb.outputStream().use { JpegMetadata.write(original.inputStream().use(JpegMetadata::read), small, it) }
        assertArrayEquals(ExifInterface(original).latLong, ExifInterface(thumb).latLong, 0.0)
    }

    @Test
    fun `the EXIF fields of another format are carried over`() {
        val values = mapOf(
            ExifInterface.TAG_DATETIME_ORIGINAL to "2026:12:24 10:11:12",
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL to "+04:00",
            ExifInterface.TAG_MODEL to "Galaxy S26 Ultra",
            ExifInterface.TAG_EXPOSURE_TIME to "0.008",
            ExifInterface.TAG_F_NUMBER to "1.7",
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY to "50",
            ExifInterface.TAG_FOCAL_LENGTH to "63/10",
            ExifInterface.TAG_GPS_ALTITUDE to "8280/10",
            ExifInterface.TAG_GPS_TIMESTAMP to "06:11:12",
        )
        val original = sample("png").also { withXmp(it, """<a GCamera:MotionPhoto="1">Łódź</a>""") }
        ExifInterface(original).apply {
            values.forEach { (tag, value) -> setAttribute(tag, value) }
            setLatLong(25.1972, 55.2744)
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val thumb = temp.newFile("thumb.jpg")
        ThumbnailMaker.writeWithExif(original, sample("jpg").readBytes(), thumb)

        val from = ExifInterface(original)
        val to = ExifInterface(thumb)
        assertEquals(values, values.keys.associateWith { to.getAttribute(it) })
        for (tag in ThumbnailMaker.EXIF_TAGS) from.getAttribute(tag)?.let { assertEquals(tag, it, to.getAttribute(tag)) }
        assertArrayEquals(doubleArrayOf(25.1972, 55.2744), to.latLong, 0.00001)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, to.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals("<a>Łódź</a>", to.getAttributeBytes(ExifInterface.TAG_XMP)!!.decodeToString())
    }

    /** Puts [xmp] into the PNG [file], in a chunk right after the header. */
    private fun withXmp(file: File, xmp: String) {
        val png = file.readBytes()
        val chunk = "iTXtXML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000$xmp".toByteArray()
        val header = 33
        file.outputStream().use {
            it.write(png, 0, header)
            it.write(ByteBuffer.allocate(4).putInt(chunk.size - 4).array())
            it.write(chunk)
            it.write(ByteBuffer.allocate(4).putInt(CRC32().apply { update(chunk) }.value.toInt()).array())
            it.write(png, header, png.size - header)
        }
    }
}
