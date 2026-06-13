package com.example.booktracker.data.local.room

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {

    @Query("SELECT * FROM series WHERE isFollowing = 1")
    fun getFollowedSeries(): Flow<List<SeriesEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSeries(series: List<SeriesEntity>)

    @Update
    suspend fun updateSeries(series: SeriesEntity)

    @Query("SELECT * FROM series WHERE id = :seriesId")
    suspend fun getSeriesById(seriesId: Int): SeriesEntity?

    @Query("SELECT * FROM volumes WHERE seriesId = :seriesId ORDER BY volumeNumber ASC")
    fun getVolumesForSeries(seriesId: Int): Flow<List<VolumeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVolumes(volumes: List<VolumeEntity>)

    @Update
    suspend fun updateVolume(volume: VolumeEntity)

    @Query("SELECT * FROM volumes WHERE id = :volumeId")
    suspend fun getVolumeById(volumeId: Int): VolumeEntity?

    @Query("SELECT * FROM volumes WHERE userVolumeId = :userVolumeId")
    suspend fun getVolumeByUserVolumeId(userVolumeId: Long): VolumeEntity?

    @Query("DELETE FROM volumes WHERE seriesId = :seriesId")
    suspend fun clearVolumesForSeries(seriesId: Int)

    @Query("SELECT * FROM series WHERE isSynced = 0")
    suspend fun getUnsyncedSeries(): List<SeriesEntity>

    @Query("SELECT * FROM volumes WHERE isSynced = 0")
    suspend fun getUnsyncedVolumes(): List<VolumeEntity>

    @Query("UPDATE series SET isSynced = 1 WHERE id = :seriesId")
    suspend fun markSeriesSynced(seriesId: Int)

    @Query("UPDATE volumes SET isSynced = 1 WHERE id = :volumeId")
    suspend fun markVolumeSynced(volumeId: Int)

    @Query("SELECT * FROM upcoming_volumes ORDER BY releaseDate ASC")
    fun getUpcomingVolumes(): Flow<List<UpcomingVolumeEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUpcomingVolumes(volumes: List<UpcomingVolumeEntity>)

    @Query("DELETE FROM upcoming_volumes")
    suspend fun clearUpcomingVolumes()

    @Query("DELETE FROM series")
    suspend fun clearSeries()

    @Query("DELETE FROM volumes")
    suspend fun clearVolumes()

    suspend fun clearAll() {
        clearSeries()
        clearVolumes()
        clearUpcomingVolumes()
    }
}
