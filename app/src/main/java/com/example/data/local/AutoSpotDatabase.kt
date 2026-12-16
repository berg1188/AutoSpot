package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.data.model.DriveSession
import com.example.data.model.VehicleProfile

@Database(
    entities = [VehicleProfile::class, DriveSession::class],
    version = 1,
    exportSchema = false
)
abstract class AutoSpotDatabase : RoomDatabase() {
    abstract fun autoSpotDao(): AutoSpotDao

    companion object {
        @Volatile
        private var instance: AutoSpotDatabase? = null

        fun getInstance(context: Context): AutoSpotDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AutoSpotDatabase::class.java,
                    "autospot_local.db"
                ).fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }

        fun createInMemory(context: Context): AutoSpotDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                AutoSpotDatabase::class.java
            ).allowMainThreadQueries().build()
        }
    }
}
