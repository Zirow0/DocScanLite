package com.docscanlite.data.platform

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.docscanlite.data.datastore.PreferencesManager
import com.docscanlite.data.datastore.createPreferencesDataStore
import com.docscanlite.data.local.database.AppDatabase
import kotlinx.coroutines.Dispatchers
import java.io.File

fun createAndroidDatabase(context: Context): AppDatabase {
    val dbFile = context.getDatabasePath(AppDatabase.DATABASE_NAME)
    return Room.databaseBuilder<AppDatabase>(
        context = context.applicationContext,
        name = dbFile.absolutePath
    )
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.IO)
        .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
        .fallbackToDestructiveMigration(true)
        .build()
}

fun createAndroidPreferencesManager(context: Context): PreferencesManager {
    val file = File(context.filesDir, "datastore/app_preferences.preferences_pb")
    file.parentFile?.mkdirs()
    return PreferencesManager(createPreferencesDataStore(file.absolutePath))
}
