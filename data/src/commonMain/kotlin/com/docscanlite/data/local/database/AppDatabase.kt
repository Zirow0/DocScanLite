package com.docscanlite.data.local.database

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.docscanlite.data.local.converter.FloatListConverter
import com.docscanlite.data.local.converter.StringListConverter
import com.docscanlite.data.local.dao.DocumentDao
import com.docscanlite.data.local.entity.DocumentEntity

/**
 * Main Room KMP database for DocScan Lite
 */
@Database(
    entities = [DocumentEntity::class],
    version = 3,
    exportSchema = false
)
@TypeConverters(StringListConverter::class, FloatListConverter::class)
@ConstructedBy(AppDatabaseConstructor::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun documentDao(): DocumentDao

    companion object {
        const val DATABASE_NAME = "docscan_lite.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE documents ADD COLUMN bounds TEXT DEFAULT NULL")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE documents ADD COLUMN filterName TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE documents ADD COLUMN brightness REAL NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE documents ADD COLUMN contrast REAL NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE documents ADD COLUMN saturation REAL NOT NULL DEFAULT 1")
                connection.execSQL("ALTER TABLE documents ADD COLUMN cropBounds TEXT DEFAULT NULL")
                connection.execSQL("ALTER TABLE documents ADD COLUMN rotationAngle REAL NOT NULL DEFAULT 0")
            }
        }
    }
}

@Suppress("NO_ACTUAL_FOR_EXPECT")
expect object AppDatabaseConstructor : RoomDatabaseConstructor<AppDatabase> {
    override fun initialize(): AppDatabase
}
