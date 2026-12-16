package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.DriveSession
import com.example.data.model.VehicleProfile
import kotlinx.coroutines.flow.Flow

@Dao
interface AutoSpotDao {
    @Query("SELECT * FROM vehicle_profiles ORDER BY isEnabled DESC, lastConnectedAt DESC, displayName COLLATE NOCASE ASC")
    fun observeVehicles(): Flow<List<VehicleProfile>>

    @Query("SELECT * FROM vehicle_profiles ORDER BY isEnabled DESC, lastConnectedAt DESC, displayName COLLATE NOCASE ASC")
    suspend fun getAllVehiclesOnce(): List<VehicleProfile>

    @Query("SELECT * FROM vehicle_profiles WHERE UPPER(TRIM(macAddress)) = UPPER(TRIM(:mac)) LIMIT 1")
    suspend fun getVehicleByMac(mac: String): VehicleProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVehicle(profile: VehicleProfile)

    @Update
    suspend fun updateVehicle(profile: VehicleProfile)

    @Update
    suspend fun updateVehicleRows(profile: VehicleProfile): Int

    @Query("DELETE FROM vehicle_profiles WHERE UPPER(TRIM(macAddress)) = UPPER(TRIM(:mac))")
    suspend fun deleteVehicle(mac: String)

    @Query("DELETE FROM vehicle_profiles WHERE UPPER(TRIM(macAddress)) = UPPER(TRIM(:normalizedMac)) AND macAddress != :normalizedMac")
    suspend fun deleteVehicleCaseVariants(normalizedMac: String)

    @Transaction
    suspend fun upsertNormalizedVehicle(profile: VehicleProfile) {
        deleteVehicleCaseVariants(profile.macAddress)
        upsertVehicle(profile)
    }

    @Query("UPDATE vehicle_profiles SET lastConnectedAt = :timestamp, totalSessions = totalSessions + 1 WHERE UPPER(TRIM(macAddress)) = UPPER(TRIM(:mac))")
    suspend fun markVehicleSessionRecorded(mac: String, timestamp: Long)

    @Query("SELECT * FROM drive_sessions ORDER BY startedAt DESC, id DESC LIMIT 200")
    fun observeSessions(): Flow<List<DriveSession>>

    @Query("SELECT * FROM drive_sessions ORDER BY startedAt DESC, id DESC LIMIT 200")
    suspend fun getSessionsOnce(): List<DriveSession>

    @Query("SELECT * FROM drive_sessions WHERE UPPER(TRIM(vehicleMac)) = UPPER(TRIM(:mac)) ORDER BY startedAt DESC, id DESC LIMIT 200")
    fun observeSessionsForVehicle(mac: String): Flow<List<DriveSession>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: DriveSession): Long

    @Transaction
    suspend fun insertSessionAndUpdateVehicle(session: DriveSession): Long {
        val id = insertSession(session)
        if (session.vehicleMac.isNotBlank()) {
            markVehicleSessionRecorded(session.vehicleMac, session.endedAt)
        }
        return id
    }

    @Query("DELETE FROM drive_sessions WHERE id = :sessionId")
    suspend fun deleteSession(sessionId: Long)

    @Query("DELETE FROM drive_sessions")
    suspend fun clearAllSessions()
}
