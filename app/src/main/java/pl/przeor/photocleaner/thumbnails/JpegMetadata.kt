package pl.przeor.photocleaner.thumbnails

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Carries the metadata of a JPEG over to a smaller version of it, byte for byte: EXIF with the
 * position, the date and the maker's own data, XMP, IPTC and comments.
 *
 * Left out is what belongs to the original's pixels or to parts the smaller file does not have:
 * the colour profile (the encoder writes the one that fits), the index of further images, and in
 * XMP the marks of an HDR gain map and of a motion photo.
 */
object JpegMetadata {
    private const val START = 0xFFD8
    private const val IMAGE_DATA = 0xFFDA
    private const val APP1 = 0xFFE1
    private val KEPT = setOf(APP1, 0xFFED, 0xFFFE) // EXIF and XMP, IPTC, comment
    private val XMP = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
    private val OTHER_PARTS = Regex(
        """\s+(?:hdrgm:Version|G?Camera:(?:Motion|Micro)\w+)="[^"]*"""" +
            """|<(hdrgm:Version|G?Camera:(?:Motion|Micro)\w+)>[^<]*</\1>""" +
            """|<(G?Container:Directory)[\s\S]*?</\2>""",
    )

    /** The segments of [jpeg] to keep, ready to be written. */
    fun read(jpeg: InputStream): ByteArray {
        val input = DataInputStream(jpeg.buffered())
        if (input.readUnsignedShort() != START) throw IOException("Not a JPEG")
        var kept = ByteArray(0)
        while (true) {
            var marker = input.readUnsignedShort()
            while (marker == 0xFFFF) marker = 0xFF00 or input.readUnsignedByte() // fill bytes
            if (marker == IMAGE_DATA) return kept
            if (marker < 0xFF01) throw IOException("The JPEG is damaged")
            val content = ByteArray(input.readUnsignedShort() - 2)
            input.readFully(content)
            if (marker in KEPT) kept += segment(marker, if (isXmp(marker, content)) withoutOtherParts(content) else content)
        }
    }

    /** The segment for the [xmp] of a photo of another format. */
    fun ofXmp(xmp: ByteArray): ByteArray = segment(APP1, XMP + withoutOtherParts(xmp))

    /** Writes [jpeg], as the encoder made it, with the segments [metadata] of another one. */
    fun write(metadata: ByteArray, jpeg: ByteArray, output: OutputStream) {
        output.write(jpeg, 0, 2)
        output.write(metadata)
        output.write(jpeg, 2, jpeg.size - 2)
    }

    private fun isXmp(marker: Int, content: ByteArray) = marker == APP1 && content.size > XMP.size && content.copyOf(XMP.size).contentEquals(XMP)

    private fun withoutOtherParts(xmp: ByteArray): ByteArray = xmp.decodeToString().replace(OTHER_PARTS, "").encodeToByteArray()

    private fun segment(marker: Int, content: ByteArray): ByteArray {
        val length = content.size + 2
        if (length > 0xFFFF) throw IOException("The metadata is too large for a JPEG")
        return byteArrayOf((marker shr 8).toByte(), marker.toByte(), (length shr 8).toByte(), length.toByte()) + content
    }
}
