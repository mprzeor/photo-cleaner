package pl.przeor.photocleaner.geo.meta

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.atom
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.child
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.co64
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.ftyp
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.mdat
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.payload
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.stco
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.topLevel
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.trak
import pl.przeor.photocleaner.geo.meta.Mp4TestSupport.xyz
import pl.przeor.photocleaner.geo.model.GpsData
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

class Mp4GpsWriterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun writeFile(bytes: ByteArray): File = temp.newFile().also { it.writeBytes(bytes) }

    private fun run(file: File, lat: Double = 52.2297, lon: Double = 21.0122) =
        Mp4TestSupport.withTarget(file) { Mp4GpsWriter.writeLocation(it, lat, lon) }

    private fun locationString(bytes: ByteArray): String? {
        val moov = topLevel(bytes).first { it.type == "moov" }
        val udta = child(bytes, moov, "udta") ?: return null
        val xyz = child(bytes, udta, Mp4GpsWriter.XYZ) ?: return null
        val bb = ByteBuffer.wrap(bytes)
        val len = bb.getShort(xyz.bodyOffset.toInt()).toInt()
        assertEquals(0x15C7, bb.getShort(xyz.bodyOffset.toInt() + 2).toInt() and 0xFFFF)
        return String(bytes, xyz.bodyOffset.toInt() + 4, len, Charsets.US_ASCII)
    }

    private fun chunkOffsets(bytes: ByteArray): List<Long> {
        val moov = topLevel(bytes).first { it.type == "moov" }
        val trak = child(bytes, moov, "trak")!!
        val stbl = child(bytes, child(bytes, child(bytes, trak, "mdia")!!, "minf")!!, "stbl")!!
        val table = Mp4Atoms.parseChildren(bytes, stbl.bodyOffset.toInt(), stbl.end.toInt()).first { it.type == "stco" || it.type == "co64" }
        val bb = ByteBuffer.wrap(bytes)
        val base = table.bodyOffset.toInt()
        val count = bb.getInt(base + 4)
        return (0 until count).map { i ->
            if (table.type == "stco") bb.getInt(base + 8 + i * 4).toLong() and 0xFFFFFFFFL else bb.getLong(base + 8 + i * 8)
        }
    }

    private fun mdatPayload(bytes: ByteArray): ByteArray {
        val mdat = topLevel(bytes).first { it.type == "mdat" }
        return bytes.copyOfRange(mdat.bodyOffset.toInt(), mdat.end.toInt())
    }

    @Test
    fun `a video holds the position to four decimal places and without the altitude`() {
        // A photo taken on the roof of a building, copied to a video: the video says less.
        val stored = Mp4GpsWriter.stored(GpsData(52.229676, 21.012229, altitude = 113.5))

        assertEquals(GpsData(52.2297, 21.0122), stored)
        assertEquals(stored, Parsers.parseIso6709(Mp4GpsWriter.iso6709(52.229676, 21.012229)))
        // What is already as coarse as a video keeps it stays as it is.
        assertEquals(GpsData(-33.8688, 151.2093), Mp4GpsWriter.stored(GpsData(-33.8688, 151.2093)))
    }

    @Test
    fun `a position that a video would hold as zero is refused`() {
        // Five metres from where the equator meets the prime meridian: not zero, but stored as zero.
        for (gps in listOf(GpsData(0.00004, 0.00004), GpsData(-0.00004, 0.00003), GpsData(0.0, 0.0))) {
            try {
                Mp4GpsWriter.stored(gps)
                fail("$gps passed")
            } catch (e: IOException) {
                assertEquals(
                    "A video stores a position to four decimal places, and this one would be stored as 0, 0, which means \"no position\"",
                    e.message,
                )
            }
        }
        // On the equator alone, or next to that point, is a position like any other.
        assertEquals(GpsData(0.0, 21.0122), Mp4GpsWriter.stored(GpsData(0.00001, 21.0122)))
        assertEquals(GpsData(0.0001, 0.0), Mp4GpsWriter.stored(GpsData(0.00006, 0.0)))
    }

    @Test
    fun `iso6709 formatting matches android`() {
        assertEquals("+52.2297+021.0122/", Mp4GpsWriter.iso6709(52.2297, 21.0122))
        assertEquals("-33.8688+151.2093/", Mp4GpsWriter.iso6709(-33.8688, 151.2093))
        assertEquals("+00.0000-000.5000/", Mp4GpsWriter.iso6709(0.0, -0.5))
    }

    @Test
    fun `moov after mdat - tail rewrite keeps offsets`() {
        val mdatStart = ftyp.size.toLong()
        val chunk1 = mdatStart + 8
        val chunk2 = mdatStart + 8 + 1000
        val moov = atom("moov", atom("mvhd", ByteArray(100)), trak(stco(chunk1, chunk2)))
        val file = writeFile(ftyp + mdat + moov)

        run(file)

        val out = file.readBytes()
        assertEquals(listOf("ftyp", "mdat", "moov"), topLevel(out).map { it.type })
        assertEquals("+52.2297+021.0122/", locationString(out))
        assertEquals(listOf(chunk1, chunk2), chunkOffsets(out))
        assertArrayEquals(payload, mdatPayload(out))
    }

    /** A file with `moov` first and no spare room behind it; [after] follows the media data. */
    private fun moovFirst(after: ByteArray = ByteArray(0), vararg extraMoovChildren: ByteArray): Pair<ByteArray, LongArray> {
        val probe = atom("moov", atom("mvhd", ByteArray(100)), trak(stco(0, 0)), *extraMoovChildren)
        val mdatStart = (ftyp.size + probe.size).toLong()
        val chunks = longArrayOf(mdatStart + 8, mdatStart + 8 + 2500)
        val moov = atom("moov", atom("mvhd", ByteArray(100)), trak(stco(*chunks)), *extraMoovChildren)
        assertEquals(probe.size, moov.size)
        return (ftyp + moov + mdat + after) to chunks
    }

    @Test
    fun `moov before mdat without free - new moov goes behind the media, which stays put`() {
        val (bytes, chunks) = moovFirst()
        val oldMoov = topLevel(bytes).first { it.type == "moov" }
        val file = writeFile(bytes)

        run(file)

        val out = file.readBytes()
        val atoms = topLevel(out)
        assertEquals(listOf("ftyp", "free", "mdat", "moov"), atoms.map { it.type })
        assertEquals(oldMoov.size, atoms.first { it.type == "free" }.size)
        assertEquals(bytes.size.toLong() + atoms.last().size, out.size.toLong())
        assertEquals("+52.2297+021.0122/", locationString(out))
        // Nothing before the new moov has moved, so the old chunk offsets still point at the media.
        assertEquals(chunks.toList(), chunkOffsets(out))
        assertEquals(atoms.first { it.type == "mdat" }.bodyOffset, chunkOffsets(out)[0])
        assertArrayEquals(payload, mdatPayload(out))
        assertArrayEquals(bytes.copyOfRange(oldMoov.offset.toInt() + 8, bytes.size), out.copyOfRange(oldMoov.offset.toInt() + 8, bytes.size))
    }

    @Test
    fun `the header left behind is written whole, so that an undo saves all of it`() {
        val (bytes, _) = moovFirst()
        val oldMoov = topLevel(bytes).first { it.type == "moov" }
        val header = bytes.copyOfRange(oldMoov.offset.toInt(), oldMoov.end.toInt())
        val file = writeFile(bytes)

        Mp4TestSupport.withTarget(file) { target ->
            val patch = Mp4GpsWriter.plan(target, 52.2297, 21.0122)

            val left = patch.writes.single { it.offset == oldMoov.offset }
            assertArrayEquals(header.copyOf().also { "free".toByteArray(Charsets.ISO_8859_1).copyInto(it, 4) }, left.bytes)
            val saved = patch.inverse(target).writes.single { it.offset == oldMoov.offset }
            assertArrayEquals(header, saved.bytes)
        }
        assertArrayEquals("planning must not write", bytes, file.readBytes())
    }

    @Test
    fun `what follows the media stays at the very end of the file`() {
        val trailer = atom("uuid", ByteArray(40) { (it + 1).toByte() })
        val (bytes, chunks) = moovFirst(after = trailer)
        val file = writeFile(bytes)

        run(file)

        val out = file.readBytes()
        assertEquals(listOf("ftyp", "free", "mdat", "moov", "uuid"), topLevel(out).map { it.type })
        assertArrayEquals(trailer, out.copyOfRange(out.size - trailer.size, out.size))
        assertEquals(chunks.toList(), chunkOffsets(out))
        assertEquals("+52.2297+021.0122/", locationString(out))
    }

    @Test
    fun `a fragmented file that would need its moov moved is refused untouched`() {
        val fragment = atom("moof", ByteArray(60)) + atom("mdat", ByteArray(300))
        val withFragments = moovFirst(after = fragment).first
        val withMvex = moovFirst(after = ByteArray(0), atom("mvex", ByteArray(24))).first
        for (bytes in listOf(withFragments, withMvex)) {
            val file = writeFile(bytes)
            try {
                run(file)
                throw AssertionError("expected failure")
            } catch (e: java.io.IOException) {
                assertTrue(e.message, e.message!!.contains("Fragmented"))
            }
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test
    fun `every kind of write can be undone byte for byte`() {
        val mdatStart = ftyp.size.toLong()
        val moovLast = ftyp + mdat + atom("moov", atom("mvhd", ByteArray(100)), trak(stco(mdatStart + 8)))
        val moovLastWithTail = moovLast + atom("free", ByteArray(33))
        val withFree = ftyp + atom("moov", atom("mvhd", ByteArray(100)), trak(co64(0))) + atom("free", ByteArray(500)) + mdat
        val sameSize = ftyp + mdat + atom("moov", atom("mvhd", ByteArray(100)), atom("udta", xyz("+10.0000+010.0000/")), trak(stco(mdatStart + 8)))
        val layouts = listOf(moovLast, moovLastWithTail, withFree, sameSize, moovFirst().first, moovFirst(after = atom("uuid", ByteArray(40))).first)

        for (bytes in layouts) {
            val file = writeFile(bytes)
            Mp4TestSupport.withTarget(file) { target ->
                val patch = Mp4GpsWriter.plan(target, 52.2297, 21.0122)
                val undo = patch.inverse(target)
                assertArrayEquals("planning must not write", bytes, file.readBytes())

                patch.applyTo(target)
                assertTrue(patch.isAppliedTo(target))
                assertEquals("+52.2297+021.0122/", Mp4GpsWriter.readLocation(target))

                undo.applyTo(target)
            }
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test
    fun `readLocation tells what is in the file`() {
        val file = writeFile(ftyp + mdat + atom("moov", atom("mvhd", ByteArray(100)), trak(stco(ftyp.size + 8L))))
        assertEquals(null, Mp4TestSupport.withTarget(file, Mp4GpsWriter::readLocation))

        run(file, -33.8688, 151.2093)

        assertEquals("-33.8688+151.2093/", Mp4TestSupport.withTarget(file, Mp4GpsWriter::readLocation))
    }

    @Test
    fun `moov before mdat with free atom - free absorbs growth`() {
        val free = atom("free", ByteArray(500))
        val moovProbe = atom("moov", atom("mvhd", ByteArray(100)), trak(co64(0)))
        val mdatStart = (ftyp.size + moovProbe.size + free.size).toLong()
        val moov = atom("moov", atom("mvhd", ByteArray(100)), trak(co64(mdatStart + 8)))
        val file = writeFile(ftyp + moov + free + mdat)
        val originalSize = file.length()

        run(file)

        val out = file.readBytes()
        assertEquals(originalSize, out.size.toLong())
        val atoms = topLevel(out)
        assertEquals(listOf("ftyp", "moov", "free", "mdat"), atoms.map { it.type })
        assertEquals(mdatStart, atoms.first { it.type == "mdat" }.offset)
        assertEquals(listOf(mdatStart + 8), chunkOffsets(out))
        assertEquals("+52.2297+021.0122/", locationString(out))
        assertArrayEquals(payload, mdatPayload(out))
    }

    @Test
    fun `existing location is replaced not duplicated`() {
        val udta = atom("udta", xyz("+10.0000+010.0000/"), atom("meta", ByteArray(20)))
        val moov = atom("moov", atom("mvhd", ByteArray(100)), udta, trak(stco(ftyp.size + 8L)))
        val file = writeFile(ftyp + mdat + moov)

        run(file, -33.8688, 151.2093)

        val out = file.readBytes()
        val newMoov = topLevel(out).first { it.type == "moov" }
        val newUdta = child(out, newMoov, "udta")!!
        val udtaChildren = Mp4Atoms.parseChildren(out, newUdta.bodyOffset.toInt(), newUdta.end.toInt())
        assertEquals(1, udtaChildren.count { it.type == Mp4GpsWriter.XYZ })
        assertNotNull(udtaChildren.firstOrNull { it.type == "meta" })
        assertEquals("-33.8688+151.2093/", locationString(out))
    }

    /** [bytes] with the size in the header of the last top-level atom set to 0: "up to the end of the file". */
    private fun openEnded(bytes: ByteArray): ByteArray {
        val last = topLevel(bytes).last()
        return bytes.copyOf().also { ByteBuffer.wrap(it).putInt(last.offset.toInt(), 0) }
    }

    @Test
    fun `a video whose media runs to the end of the file by its header gets no moov behind it`() {
        val bytes = openEnded(moovFirst().first)
        assertEquals("mdat", topLevel(bytes).last().type)
        val file = writeFile(bytes)

        try {
            run(file)
            throw AssertionError("expected failure")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("running to the end of the file"))
        }

        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun `with an open-ended atom behind the media the new moov goes in front of it`() {
        val trailer = atom("uuid", ByteArray(40) { (it + 1).toByte() })
        val (plain, chunks) = moovFirst(after = trailer)
        val bytes = openEnded(plain)
        val file = writeFile(bytes)

        run(file)

        val out = file.readBytes()
        assertEquals(listOf("ftyp", "free", "mdat", "moov", "uuid"), topLevel(out).map { it.type })
        assertArrayEquals(bytes.copyOfRange(bytes.size - trailer.size, bytes.size), out.copyOfRange(out.size - trailer.size, out.size))
        assertEquals(chunks.toList(), chunkOffsets(out))
        assertEquals("+52.2297+021.0122/", locationString(out))
    }

    @Test
    fun `open-ended media is no obstacle where nothing is added behind it`() {
        val free = atom("free", ByteArray(500))
        val moovProbe = atom("moov", atom("mvhd", ByteArray(100)), trak(co64(0)))
        val mdatStart = (ftyp.size + moovProbe.size + free.size).toLong()
        val moov = atom("moov", atom("mvhd", ByteArray(100)), trak(co64(mdatStart + 8)))
        val bytes = openEnded(ftyp + moov + free + mdat)
        val file = writeFile(bytes)

        run(file)

        val out = file.readBytes()
        assertEquals(bytes.size, out.size)
        assertEquals(0, ByteBuffer.wrap(out).getInt(mdatStart.toInt()))
        assertEquals("+52.2297+021.0122/", locationString(out))
        assertArrayEquals(payload, mdatPayload(out))
    }

    private fun withPositions(vararg texts: String): File {
        val udta = atom("udta", *texts.map { xyz(it) }.toTypedArray(), atom("meta", ByteArray(20)))
        return writeFile(ftyp + mdat + atom("moov", atom("mvhd", ByteArray(100)), udta, trak(stco(ftyp.size + 8L))))
    }

    @Test
    fun `every position atom is read, and the position held is the first real one`() {
        val file = withPositions("", "+00.0000+000.0000/", "no position", "+10.0000+010.5000/", "+20.0000+020.0000/")

        assertEquals(
            listOf("", "+00.0000+000.0000/", "no position", "+10.0000+010.5000/", "+20.0000+020.0000/"),
            Mp4TestSupport.withTarget(file, Mp4GpsWriter::readLocations),
        )
        assertEquals("", Mp4TestSupport.withTarget(file, Mp4GpsWriter::readLocation))
        assertEquals(GpsData(10.0, 10.5), Mp4TestSupport.withTarget(file, Mp4GpsWriter::positionHeld))
    }

    @Test
    fun `a video with no real position in any atom holds none`() {
        val empty = withPositions("", "+00.0000+000.0000/", "no position")
        val none = writeFile(ftyp + mdat + atom("moov", atom("mvhd", ByteArray(100)), trak(stco(ftyp.size + 8L))))

        assertNull(Mp4TestSupport.withTarget(empty, Mp4GpsWriter::positionHeld))
        assertNull(Mp4TestSupport.withTarget(none, Mp4GpsWriter::positionHeld))
        assertEquals(emptyList<String>(), Mp4TestSupport.withTarget(none, Mp4GpsWriter::readLocations))
    }

    @Test
    fun `a write takes every position atom out and leaves its own`() {
        val file = withPositions("", "+10.0000+010.5000/", "+20.0000+020.0000/")

        run(file, -33.8688, 151.2093)

        assertEquals(listOf("-33.8688+151.2093/"), Mp4TestSupport.withTarget(file, Mp4GpsWriter::readLocations))
    }

    @Test
    fun `file without moov is rejected`() {
        val file = writeFile(ftyp + mdat)
        try {
            run(file)
            throw AssertionError("expected failure")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.contains("moov"))
        }
    }
}
