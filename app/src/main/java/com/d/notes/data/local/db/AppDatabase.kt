package com.d.notes.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [RecordingEntity::class, CallEntryEntity::class, SyncCursorEntity::class, NoteEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao
    abstract fun callEntryDao(): CallEntryDao
    abstract fun syncCursorDao(): SyncCursorDao
    abstract fun noteDao(): NoteDao

    /**
     * Wipes every local sync queue and cursor; remote Drive/Sheets data is untouched.
     * User notes are intentionally preserved — they are personal content, not sync state.
     */
    suspend fun clearLocalData() {
        withTransaction {
            recordingDao().deleteAll()
            callEntryDao().deleteAll()
            syncCursorDao().deleteAll()
        }
    }

    companion object {
        private const val DB_NAME = "notes_sync.db"

        /** v1 → v2 adds the user notes table without touching existing sync queues. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `notes` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`content` TEXT NOT NULL, " +
                        "`color_index` INTEGER NOT NULL, " +
                        "`pinned` INTEGER NOT NULL, " +
                        "`created_at_ms` INTEGER NOT NULL, " +
                        "`updated_at_ms` INTEGER NOT NULL)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_updated_at_ms` ON `notes` (`updated_at_ms`)")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME,
                ).addMigrations(MIGRATION_1_2).build().also { instance = it }
            }
    }
}
