package pl.przeor.photocleaner.di

import android.content.ContentResolver
import android.content.Context
import android.util.Log
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import pl.przeor.photocleaner.data.db.AppDatabase
import pl.przeor.photocleaner.data.prefs.SettingsStore
import pl.przeor.photocleaner.geo.FixOperations
import pl.przeor.photocleaner.processing.ScanEngine
import pl.przeor.photocleaner.timeline.PendingWrites
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Hand-rolled dependency container; small enough that a DI framework isn't worth it. */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val contentResolver: ContentResolver get() = appContext.contentResolver

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Started with the app, before any screen: see [StartupRecovery]. */
    val startupRecovery = StartupRecovery(
        scope = appScope,
        geo = {
            // First, and before anything new is rescued: the copies an earlier run could only
            // keep inside the app get another go at the shared storage.
            runCatching { RecoveredFiles.publishWaiting(appContext) }
                .onFailure { Log.w(TAG, "Moving rescued copies to the shared storage failed", it) }
            runCatching { FixOperations(appContext).recover() }
                .getOrElse { listOf("Checking for interrupted writes failed: ${it.message ?: it.javaClass.simpleName}") }
        },
        timeline = {
            runCatching { PendingWrites.recover(appContext) }
                .onFailure { Log.e(TAG, "Recovery of interrupted saves failed", it) }
                .getOrDefault(emptyList())
        },
    )

    // Duplicates
    val database: AppDatabase = Room.databaseBuilder(appContext, AppDatabase::class.java, "photocleaner.db")
        // The SQLite that comes with Android, as before Room 3 made the choice explicit.
        .setDriver(AndroidSQLiteDriver())
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()

    val settingsStore = SettingsStore(appContext)

    // A file whose interrupted write is still being repaired must not be fingerprinted half-written.
    val scanEngine = ScanEngine(appContext, database.imageFeatureDao(), appScope, beforeScan = { startupRecovery.await() })

    private companion object {
        const val TAG = "AppContainer"
    }
}
