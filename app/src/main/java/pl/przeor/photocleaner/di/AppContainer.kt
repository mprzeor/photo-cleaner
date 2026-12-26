package pl.przeor.photocleaner.di

import android.content.ContentResolver
import android.content.Context
import pl.przeor.photocleaner.data.prefs.SettingsStore
import pl.przeor.photocleaner.files.SafeWriter
import pl.przeor.photocleaner.processing.ScanEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Hand-rolled dependency container; small enough that a DI framework isn't worth it. */
class AppContainer(context: Context) {
    private val appContext: Context = context.applicationContext
    val contentResolver: ContentResolver get() = appContext.contentResolver

    /** For Geo and Timeline: every change to a photo or a video goes through it. */
    val safeWriter = SafeWriter(appContext)

    // Duplicates
    val settingsStore = SettingsStore(appContext)
    val scanEngine = ScanEngine(CoroutineScope(SupervisorJob() + Dispatchers.Default))
}
