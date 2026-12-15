package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.DriveSession
import com.example.data.model.VehicleProfile
import kotlinx.coroutines.flow.Flow

@Dao
interface AutoSpotDao {
    @Query("SELECT * FROM vehicle_profiles ORDER BY isEnabled DESC, lastConnectedAt DESC, displayName ASC")
    fun observeVehicles(): Flow<List<VehicleProfile>>

    @Query("SELECT * FROM vehicle_profiles")
    suspend fun getAllVehiclesOnce(): List<VehicleProfile>

    @Query("SELECT * FROM vehicle_profiles WHERE macAddress = :mac LIMIT 1")
    suspend fun getVehicleByMac(mac: String): VehicleProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVehicle(profile: VehicleProfile)

    @Update
    suspend fun updateVehicle(profile: VehicleProfile)

    @Query("DELETE FROM vehicle_profiles WHERE macAddress = :mac")
    suspend fun deleteVehicle(mac: String)

    @Query("UPDATE vehicle_profiles SET lastConnectedAt = :timestamp, totalSessions = totalSessions + 1 WHERE macAddress = :mac")
    suspend fun markVehicleSessionRecorded(mac: String, timestamp: Long)

    @Query("SELECT * FROM drive_sessions ORDER BY startedAt DESC LIMIT 200")
    fun observeSessions(): Flow<List<DriveSession>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: DriveSession): Long

    @Query("DELETE FROM drive_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: Long)

    @Query("DELETE FROM drive_sessions")
    suspend fun clearAllSessions()
}
