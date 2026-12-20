package pl.przeor.photocleaner.timeline.io

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 of file content: tells whether a document still holds exactly what a write left in it. */
object ContentDigest {
    fun of(file: File): ByteArray = file.inputStream().use { of(it) }

    fun of(input: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest()
    }
}
