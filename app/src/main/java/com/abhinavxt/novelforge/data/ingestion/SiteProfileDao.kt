package com.abhinavxt.novelforge.data.ingestion

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SiteProfileDao {

    @Query("SELECT * FROM site_profiles WHERE domain = :domain")
    suspend fun getByDomain(domain: String): SiteProfileEntity?

    @Query("SELECT * FROM site_profiles ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<SiteProfileEntity>>

    @Query("SELECT * FROM site_profiles ORDER BY updatedAt DESC")
    suspend fun getAll(): List<SiteProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SiteProfileEntity)

    @Query("UPDATE site_profiles SET verificationStatus = :status, updatedAt = :now WHERE domain = :domain")
    suspend fun updateStatus(domain: String, status: String, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM site_profiles WHERE domain = :domain")
    suspend fun deleteByDomain(domain: String)
}
