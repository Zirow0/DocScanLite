package com.docscanlite.data.platform

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.docscanlite.data.datastore.PreferencesManager
import com.docscanlite.data.datastore.createPreferencesDataStore
import com.docscanlite.data.local.database.AppDatabase
import kotlinx.coroutines.Dispatchers
import java.io.File

fun createDesktopDatabase(
    dataDir: File,
    inMemory: Boolean = false
): AppDatabase {
    val builder = if (inMemory) {
        Room.inMemoryDatabaseBuilder<AppDatabase>()
    } else {
        dataDir.mkdirs()
        val dbFile = File(dataDir, AppDatabase.DATABASE_NAME)
        Room.databaseBuilder<AppDatabase>(name = dbFile.absolutePath)
    }
    return builder
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
        .fallbackToDestructiveMigration(true)
        .build()
}

fun createDesktopPreferencesManager(dataDir: File): PreferencesManager {
    val file = File(dataDir, "datastore/app_preferences.preferences_pb")
    file.parentFile?.mkdirs()
    return PreferencesManager(createPreferencesDataStore(file.absolutePath))
}
