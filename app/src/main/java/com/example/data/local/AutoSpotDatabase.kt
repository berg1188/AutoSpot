package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.DriveSession
import com.example.data.model.VehicleProfile

@Database(
    entities = [VehicleProfile::class, DriveSession::class],
    version = 2,
    exportSchema = false
)
abstract class AutoSpotDatabase : RoomDatabase() {
    abstract fun autoSpotDao(): AutoSpotDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE drive_sessions ADD COLUMN mobileRxBytesDelta INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE drive_sessions ADD COLUMN mobileTxBytesDelta INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE drive_sessions ADD COLUMN hotspotActiveSeconds INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "ALTER TABLE drive_sessions ADD COLUMN chargingSource TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        @Volatile
        private var instance: AutoSpotDatabase? = null

        fun getInstance(context: Context): AutoSpotDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AutoSpotDatabase::class.java,
                    "autospot_local.db"
                ).addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }

        fun createInMemory(context: Context): AutoSpotDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                AutoSpotDatabase::class.java
            ).allowMainThreadQueries()
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
