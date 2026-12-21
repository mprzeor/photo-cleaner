package pl.przeor.photocleaner.geo.io

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.przeor.photocleaner.geo.io.MediaAccess.Route

class MediaAccessTest {
    private val phone = "com.android.externalstorage.documents"
    private val onThePhone = listOf(
        phone,
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents",
        "media",
        "10@$phone", // the same provider, for another user of the phone
    )

    @Test
    fun `a read-only open of a file on the phone does not show its position from Android 10 on`() {
        for (authority in onThePhone) {
            assertFalse(authority, MediaAccess.showsPosition(Route.SAF_R, authority, sdk = 29))
            assertFalse(authority, MediaAccess.showsPosition(Route.SAF_R, authority, sdk = 36))
        }
    }

    @Test
    fun `before Android 10 nothing was taken out of a file on the way`() {
        for (authority in onThePhone) assertTrue(authority, MediaAccess.showsPosition(Route.SAF_R, authority, sdk = 28))
    }

    @Test
    fun `the original from the media store and a read-write open show the file as it is stored`() {
        for (authority in onThePhone) {
            assertTrue(authority, MediaAccess.showsPosition(Route.MEDIA_STORE_ORIGINAL, authority, sdk = 36))
            assertTrue(authority, MediaAccess.showsPosition(Route.SAF_RW, authority, sdk = 36))
        }
    }

    @Test
    fun `a provider elsewhere has only read-only to offer, and that shows what it has`() {
        assertTrue(MediaAccess.showsPosition(Route.SAF_R, "com.google.android.apps.docs.storage", sdk = 36))
        assertTrue(MediaAccess.showsPosition(Route.SAF_R, "com.example.media", sdk = 36))
    }
}
