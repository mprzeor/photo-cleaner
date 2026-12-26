package pl.przeor.photocleaner.timeline.io

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class ExactReadTest {

    @Test
    fun `the file is opened read-write first and read-only only as a fallback`() {
        // A read-only open may hand out the photo with its GPS position blanked.
        assertEquals(listOf("rw", "r"), ExactRead.MODES)
    }

    @Test
    fun `the first mode that opens is used and no other is tried`() {
        val tried = ArrayList<String>()

        val opened = ExactRead.open { mode -> tried += mode; "opened $mode" }

        assertEquals("opened rw", opened)
        assertEquals(listOf("rw"), tried)
    }

    @Test
    fun `a mode the provider refuses falls back to the next one`() {
        val refusing = ExactRead.open { mode -> if (mode == "rw") throw SecurityException("read-only volume") else "opened $mode" }
        val absent = ExactRead.open { mode -> if (mode == "rw") null else "opened $mode" }

        assertEquals("opened r", refusing)
        assertEquals("opened r", absent)
    }

    @Test
    fun `when no mode opens the last failure is reported`() {
        val gone = FileNotFoundException("no such document")
        try {
            ExactRead.open<String> { mode -> if (mode == "rw") throw SecurityException("refused") else throw gone }
            fail("expected a failure")
        } catch (e: Exception) {
            assertSame(gone, e)
        }

        try {
            ExactRead.open<String> { null }
            fail("expected a failure")
        } catch (e: IOException) {
            assertEquals("Cannot open the file for reading", e.message)
        }
    }

    @Test
    fun `the phone's own storage is read read-write or not at all`() {
        // Its providers hand a read-only caller the photo with the position blanked.
        for (authority in listOf(
            "com.android.externalstorage.documents",
            "com.android.providers.media.documents",
            "com.android.providers.downloads.documents",
            "media",
        )) {
            assertEquals(authority, listOf("rw"), ExactRead.modesFor(authority))
        }
        // A file:// address names no provider.
        assertEquals(listOf("rw"), ExactRead.modesFor(""))
        assertEquals(listOf("rw"), ExactRead.modesFor(null))
    }

    @Test
    fun `a provider elsewhere may still be read read-only`() {
        assertEquals(listOf("rw", "r"), ExactRead.modesFor("com.example.cloud.documents"))
    }

    @Test
    fun `a passing failure on the phone's own storage does not fall back to the blanked view`() {
        val tried = ArrayList<String>()
        val busy = IOException("the storage is busy")
        try {
            ExactRead.open<String>(ExactRead.modesFor("com.android.externalstorage.documents")) { mode ->
                tried += mode
                if (mode == "rw") throw busy else "opened $mode"
            }
            fail("a read-only view was accepted")
        } catch (e: IOException) {
            assertSame(busy, e)
        }
        assertEquals(listOf("rw"), tried)
    }

    @Test
    fun `a document of another user of the phone is still the phone's own storage`() {
        assertEquals(listOf("rw"), ExactRead.modesFor("10@com.android.externalstorage.documents"))
        assertEquals(listOf("rw"), ExactRead.modesFor("0@media"))
        assertEquals(listOf("rw", "r"), ExactRead.modesFor("10@com.example.cloud.documents"))
        assertEquals("com.android.externalstorage.documents", ExactRead.providerOf("10@com.android.externalstorage.documents"))
        assertEquals("com.example.cloud.documents", ExactRead.providerOf("com.example.cloud.documents"))
        assertEquals(null, ExactRead.providerOf(null))
    }

    @Test
    fun `a document is replaced only through a mode that cuts it off first`() {
        // Plain "w" may leave the end of the old content behind a write that stopped half-way.
        assertEquals(listOf("rwt", "wt"), ExactRead.REPLACING_MODES)
    }

    @Test
    fun `two streams with the same bytes are the same however the bytes arrive`() {
        val content = ByteArray(200_000) { (it * 31).toByte() }

        assertTrue(ExactRead.sameBytes(content.inputStream(), content.copyOf().inputStream()))
        assertTrue(ExactRead.sameBytes(ByteArray(0).inputStream(), ByteArray(0).inputStream()))
        // A pipe hands them out in pieces.
        assertTrue(ExactRead.sameBytes(content.inputStream(), Trickle(content)))
        assertTrue(ExactRead.sameBytes(Trickle(content), content.inputStream()))
    }

    @Test
    fun `streams that differ in length or in a byte are not the same`() {
        val content = ByteArray(200_000) { (it * 31).toByte() }
        val cutShort = content.copyOf(150_000)
        val longer = content + 1
        val changed = content.copyOf().also { it[199_999] = (it[199_999] + 1).toByte() }

        for ((what, other) in listOf("shorter" to cutShort, "longer" to longer, "different" to changed)) {
            assertFalse(what, ExactRead.sameBytes(content.inputStream(), other.inputStream()))
            assertFalse(what, ExactRead.sameBytes(other.inputStream(), content.inputStream()))
        }
    }

    // ---- reading a document to judge it -------------------------------------------------------------

    private val document = ByteArray(100_000) { (it * 17).toByte() }

    private fun refusal(block: () -> Unit): String = try {
        block()
        fail("expected a refusal")
        ""
    } catch (e: IOException) {
        e.message!!
    }

    @Test
    fun `what was made of a document is passed on when all of it was read`() {
        val read = ExactRead.readWhole(Trickle(document), document.size.toLong()) { it.readBytes() }

        assertArrayEquals(document, read)
    }

    @Test
    fun `nothing is concluded from a stream that broke off or came empty`() {
        // The provider failed, and the reader sees an ordinary end of the stream – after a part of
        // the document, or right away.
        for (arrived in listOf(0, 1, 60_000, 99_999)) {
            var concluded = false
            val message = refusal {
                ExactRead.readWhole(document.copyOf(arrived).inputStream(), document.size.toLong()) { concluded = true }
            }
            assertTrue("$arrived bytes: the reader was asked", concluded)
            assertEquals("Only $arrived of 100000 bytes of the file could be read, so nothing was written to it", message)
        }
    }

    @Test
    fun `a reader that stops early does not hide a stream that broke off`() {
        // It looked at the first bytes only; the rest still has to be there.
        val message = refusal {
            ExactRead.readWhole(document.copyOf(60_000).inputStream(), document.size.toLong()) { it.read() }
        }
        assertEquals("Only 60000 of 100000 bytes of the file could be read, so nothing was written to it", message)

        assertEquals(document[0].toInt() and 0xFF, ExactRead.readWhole(document.inputStream(), document.size.toLong()) { it.read() })
    }

    @Test
    fun `a stream longer than the document is refused as well`() {
        val message = refusal { ExactRead.readWhole((document + 1).inputStream(), document.size.toLong()) { it.read() } }

        assertEquals("Only 100001 of 100000 bytes of the file could be read, so nothing was written to it", message)
    }

    @Test
    fun `a document whose size nobody knows is not read to be judged`() {
        var asked = false
        val message = refusal { ExactRead.readWhole(document.inputStream(), expected = -1L) { asked = true } }

        assertFalse(asked)
        assertTrue(message, message.startsWith("The provider does not say how large this file is"))
    }

    /** Hands its bytes out a few at a time, as a pipe may. */
    private class Trickle(private val bytes: ByteArray) : java.io.InputStream() {
        private var position = 0

        override fun read(): Int = if (position < bytes.size) bytes[position++].toInt() and 0xFF else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(length, 7, bytes.size - position)
            System.arraycopy(bytes, position, buffer, offset, n)
            position += n
            return n
        }
    }

    // ---- the comparison after a write ---------------------------------------------------------

    private fun expected(bytes: ByteArray): File = File.createTempFile("expected", ".bin").also {
        it.deleteOnExit()
        it.writeBytes(bytes)
    }

    private val content = ByteArray(200_000) { (it * 31 % 251).toByte() }

    @Test
    fun `a document holds the expected content when all of it was read and every byte is the same`() {
        assertTrue(ExactRead.holdsExactly(content.inputStream(), content.size.toLong(), expected(content)))

        val oneByteOff = content.copyOf().also { it[150_000]++ }
        assertFalse(ExactRead.holdsExactly(oneByteOff.inputStream(), content.size.toLong(), expected(content)))
    }

    @Test
    fun `a stream that ends where the expected content does proves nothing while the document goes on`() {
        // The provider left something behind the new content and then served only the beginning.
        assertFalse(ExactRead.holdsExactly(content.inputStream(), content.size + 10L, expected(content)))
        assertFalse(ExactRead.holdsExactly(content.inputStream(), content.size - 10L, expected(content)))
    }

    @Test
    fun `a document that cannot be read to its end is not compared at all`() {
        val cutShort = content.copyOf(120_000)
        try {
            ExactRead.holdsExactly(cutShort.inputStream(), content.size.toLong(), expected(content))
            fail("a stream that broke off was compared")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.isNotBlank())
        }
    }

    @Test
    fun `a document whose size nobody knows is not compared either`() {
        try {
            ExactRead.holdsExactly(content.inputStream(), -1, expected(content))
            fail("compared without knowing where the document ends")
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("does not say"))
        }
    }

    @Test
    fun `a copy that is shorter or longer than the file is refused`() {
        // A stream that stopped half-way looks like the end of the file to the reader.
        for (copied in listOf(0L, 4_095L, 4_097L)) {
            try {
                ExactRead.requireComplete(copied, expected = 4_096L)
                fail("a copy of $copied bytes of 4096 passed")
            } catch (e: IOException) {
                assertEquals("Only $copied of 4096 bytes of the file could be read, so nothing was written to it", e.message)
            }
        }
    }

    @Test
    fun `a whole copy passes`() {
        ExactRead.requireComplete(4_096L, expected = 4_096L)
        ExactRead.requireComplete(0L, expected = 0L)
    }

    @Test
    fun `a copy whose size nobody knows is refused, whatever was read`() {
        // Two reads that agree would not do: a provider that serves the part of a file it has at
        // hand serves the same part twice.
        for (copied in listOf(0L, 4_096L)) {
            val message = refusal { ExactRead.requireComplete(copied, expected = -1L) }
            assertEquals(
                "The provider does not say how large this file is, so the app cannot tell whether it read all of it, and nothing was written to it",
                message,
            )
        }
        assertTrue(refusal { ExactRead.requireKnownSize(-1L) }.startsWith("The provider does not say"))
        ExactRead.requireKnownSize(0L)
    }
}
