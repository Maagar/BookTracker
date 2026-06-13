package com.example.booktracker.data.repository.Impl

import android.util.Log
import com.example.booktracker.data.model.FollowedSeries
import com.example.booktracker.data.model.Series
import com.example.booktracker.data.model.SeriesInfo
import com.example.booktracker.data.model.UpcomingVolume
import com.example.booktracker.data.model.Volume
import com.example.booktracker.data.model.VolumeToInsert
import com.example.booktracker.data.model.VolumeToUpdate
import com.example.booktracker.data.network.SeriesDao
import com.example.booktracker.data.repository.SeriesRepository
import com.example.booktracker.data.local.room.LibraryDao
import com.example.booktracker.data.local.room.toEntity
import com.example.booktracker.data.local.room.toModel
import com.example.booktracker.data.local.room.toSeries
import com.example.booktracker.data.local.room.toVolume
import com.example.booktracker.utils.NetworkHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import javax.inject.Inject

class SeriesRepositoryImpl @Inject constructor(
    private val seriesDao: SeriesDao,
    private val libraryDao: LibraryDao,
    private val networkHelper: NetworkHelper
) : SeriesRepository {

    override suspend fun getSeries(page: Int, pageSize: Int, searchQuery: String): List<Series> {
        val offset = page * pageSize
        return seriesDao.getSeriesPaginated(offset, pageSize, searchQuery)
    }

    override suspend fun getFollowedSeries(
        page: Int,
        pageSize: Int,
        sortByDate: Boolean,
        showFinished: Boolean
    ): List<FollowedSeries> {
        val offset = page * pageSize
        val remoteSeries = seriesDao.getFollowedSeries(offset, pageSize, sortByDate, showFinished)
        
        val timestamp = System.currentTimeMillis()
        libraryDao.insertSeries(remoteSeries.map { it.toEntity(timestamp) })
        Log.d("RoomSync", "Saved/Updated ${remoteSeries.size} series to local database")
        
        return remoteSeries
    }

    override fun getLocalFollowedSeries(): Flow<List<FollowedSeries>> {
        return libraryDao.getFollowedSeries().map { entities ->
            entities.map { entity ->
                FollowedSeries(
                    id = entity.userSeriesId?.toInt() ?: 0,
                    volumes_read_count = entity.volumesReadCount,
                    volumes_owned_count = entity.volumesOwnedCount,
                    series_id = entity.id,
                    created_at = "",
                    title = entity.title,
                    main_cover_url = entity.mainCoverUrl,
                    is_single_volume = false,
                    release_date = entity.releaseDate ?: kotlinx.datetime.LocalDate(2000, 1, 1),
                    synopsis = entity.synopsis,
                    total_volumes_released = entity.totalVolumesReleased
                )
            }
        }
    }

    override suspend fun getSeriesInfo(seriesId: Int): SeriesInfo {
        return seriesDao.getSeriesInfo(seriesId)
    }

    override suspend fun getSeriesById(seriesId: Int): Series {
        return seriesDao.getSeries(seriesId)
    }

    override suspend fun getLocalSeriesById(seriesId: Int): Series? {
        return libraryDao.getSeriesById(seriesId)?.toSeries()
    }

    override suspend fun getVolumes(seriesId: Int): List<Volume> {
        val remoteVolumes = seriesDao.getAllUserVolumes(seriesId)
        
        val timestamp = System.currentTimeMillis()
        libraryDao.clearVolumesForSeries(seriesId)
        libraryDao.insertVolumes(remoteVolumes.map { it.toEntity(seriesId, timestamp) })
        Log.d("RoomSync", "Saved ${remoteVolumes.size} volumes for series $seriesId to local database")
        
        return remoteVolumes
    }

    override fun getLocalVolumes(seriesId: Int): Flow<List<Volume>> {
        return libraryDao.getVolumesForSeries(seriesId).map { entities ->
            entities.map { it.toVolume() }
        }
    }

    override suspend fun getVolume(volumeId: Int): Volume {
        return seriesDao.getVolumeById(volumeId)
    }

    override suspend fun followSeries(seriesId: Int): Boolean {
        libraryDao.getSeriesById(seriesId)?.let { entity ->
            libraryDao.updateSeries(entity.copy(
                isFollowing = true,
                isSynced = false,
                updatedAt = System.currentTimeMillis()
            ))
        }

        if (!networkHelper.isOnline()) return true

        val result = seriesDao.insertUserSeries(seriesId)
        if (result) {
            libraryDao.getSeriesById(seriesId)?.let { entity ->
                libraryDao.updateSeries(entity.copy(isSynced = true))
            }
        }
        return result
    }

    override suspend fun unfollowSeries(seriesId: Int): Boolean {
        libraryDao.getSeriesById(seriesId)?.let { entity ->
            libraryDao.updateSeries(entity.copy(
                isFollowing = false,
                isSynced = false,
                updatedAt = System.currentTimeMillis()
            ))
        }

        if (!networkHelper.isOnline()) return true

        val result = seriesDao.deleteUserSeries(seriesId)
        if (result) {
            libraryDao.getSeriesById(seriesId)?.let { entity ->
                libraryDao.updateSeries(entity.copy(isSynced = true))
            }
        }
        return result
    }

    override suspend fun logUnsyncedData() {
        val unsyncedSeries = libraryDao.getUnsyncedSeries()
        val unsyncedVolumes = libraryDao.getUnsyncedVolumes()

        if (unsyncedSeries.isEmpty() && unsyncedVolumes.isEmpty()) {
            Log.d("OfflineSync", "No unsynced data found.")
            return
        }

        val seriesJson = buildJsonArray {
            unsyncedSeries.forEach { series ->
                add(buildJsonObject {
                    put("series_id", series.id)
                    put("user_series_id", series.userSeriesId)
                    put("is_following", series.isFollowing)
                    put("updated_at", series.updatedAt)
                })
            }
        }

        val volumesJson = buildJsonArray {
            unsyncedVolumes.forEach { volume ->
                val isDeleted = !volume.owned && volume.timesRead == 0 && volume.userVolumeId != null
                add(buildJsonObject {
                    put("volume_id", volume.id)
                    put("user_volume_id", volume.userVolumeId)
                    put("owned", volume.owned)
                    put("times_read", volume.timesRead)
                    put("read_date", volume.readDate?.toString())
                    put("rating", volume.rating)
                    put("updated_at", volume.localUpdatedAt)
                    put("is_deleted", isDeleted)
                })
            }
        }

        Log.d("OfflineSync", "UNSYNCED SERIES: ${Json.encodeToString(seriesJson)}")
        Log.d("OfflineSync", "UNSYNCED VOLUMES: ${Json.encodeToString(volumesJson)}")
    }

    override suspend fun syncOfflineVolumes(strategy: String) {
        val unsyncedVolumes = libraryDao.getUnsyncedVolumes()
        if (unsyncedVolumes.isEmpty()) return

        if (!networkHelper.isOnline()) return

        val payload = buildJsonArray {
            unsyncedVolumes.forEach { volume ->
                val isDeleted = !volume.owned && volume.timesRead == 0 && volume.userVolumeId != null
                add(buildJsonObject {
                    put("volume_id", volume.id)
                    put("owned", volume.owned)
                    put("times_read", volume.timesRead)
                    put("read_date", volume.readDate?.toString())
                    put("rating", volume.rating)
                    put("updated_at", volume.localUpdatedAt)
                    put("is_deleted", isDeleted)
                })
            }
        }

        runCatching {
            val responseJson = if (strategy == "MAX_WINS") {
                seriesDao.syncVolumesMaxWins(Json.encodeToString(payload))
            } else {
                seriesDao.syncVolumesLww(Json.encodeToString(payload))
            }
            Log.d("OfflineSync", "Sync Strategy: $strategy, Response: $responseJson")

            val syncResults = Json.parseToJsonElement(responseJson).jsonArray
            syncResults.forEach { element ->
                val obj = element.jsonObject
                val volumeId = obj["volume_id"]?.toString()?.toIntOrNull()
                val status = obj["sync_status"]?.toString()?.removeSurrounding("\"")

                if (volumeId != null) {
                    libraryDao.getVolumeById(volumeId)?.let { entity ->
                        if (status == "deleted") {
                            libraryDao.updateVolume(entity.copy(
                                userVolumeId = null,
                                isSynced = true
                            ))
                        } else {
                            libraryDao.markVolumeSynced(volumeId)
                        }
                    }
                }
            }
        }.onFailure {
            Log.e("OfflineSync", "Error during volume sync", it)
        }
    }

    @OptIn(ExperimentalTime::class)
    override suspend fun insertUserVolume(volumeToInsert: VolumeToInsert): Int? {
        Log.d("RoomSync", "Insert volume ${volumeToInsert.volume_id}: owned=${volumeToInsert.owned}, read=${volumeToInsert.times_read}")
        
        libraryDao.getVolumeById(volumeToInsert.volume_id)?.let { entity ->
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            libraryDao.updateVolume(entity.copy(
                owned = volumeToInsert.owned,
                timesRead = volumeToInsert.times_read,
                readDate = if (volumeToInsert.times_read > 0) today else entity.readDate,
                isSynced = false,
                localUpdatedAt = System.currentTimeMillis()
            ))
        }

        if (!networkHelper.isOnline()) {
            Log.d("RoomSync", "Offline: Stored volume ${volumeToInsert.volume_id} locally, will sync later.")
            return null 
        }

        val result = seriesDao.insertUserVolume(volumeToInsert)
        Log.d("RoomSync", "Supabase insert result ID: $result")
        
        if (result != null) {
            libraryDao.getVolumeById(volumeToInsert.volume_id)?.let { entity ->
                libraryDao.updateVolume(entity.copy(
                    userVolumeId = result.toLong(),
                    isSynced = true
                ))
            }
        }
        return result
    }

    @OptIn(ExperimentalTime::class)
    override suspend fun updateUserVolume(volumeToUpdate: VolumeToUpdate): Boolean {
        Log.d("RoomSync", "Update volume ${volumeToUpdate.volume_id}: owned=${volumeToUpdate.owned}, read=${volumeToUpdate.times_read}")
        
        libraryDao.getVolumeById(volumeToUpdate.volume_id)?.let { entity ->
            val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
            libraryDao.updateVolume(entity.copy(
                owned = volumeToUpdate.owned,
                timesRead = volumeToUpdate.times_read,
                rating = volumeToUpdate.rating,
                readDate = if (volumeToUpdate.times_read > 0) today else entity.readDate,
                isSynced = false,
                localUpdatedAt = System.currentTimeMillis()
            ))
        }

        if (!networkHelper.isOnline()) {
            Log.d("RoomSync", "Offline: Updated volume ${volumeToUpdate.volume_id} locally.")
            return true 
        }

        val result = seriesDao.updateUserVolume(volumeToUpdate)
        Log.d("RoomSync", "Supabase update result: $result")
        
        if (result) {
            libraryDao.getVolumeById(volumeToUpdate.volume_id)?.let { entity ->
                libraryDao.updateVolume(entity.copy(isSynced = true))
            }
        }
        return result
    }

    override suspend fun deleteUserVolume(userVolumeId: Int): Boolean {
        Log.d("RoomSync", "Request to delete user volume: $userVolumeId")
        
        val localEntity = libraryDao.getVolumeByUserVolumeId(userVolumeId.toLong())
        localEntity?.let { entity ->
            libraryDao.updateVolume(entity.copy(
                owned = false,
                timesRead = 0,
                rating = null,
                isSynced = false, 
                localUpdatedAt = System.currentTimeMillis()
            ))
            Log.d("RoomSync", "Offline: Marked volume ${entity.id} for deletion from Supabase")
        }

        if (!networkHelper.isOnline()) {
            return true 
        }

        val result = seriesDao.deleteUserVolume(userVolumeId)
        if (result) {
            Log.d("RoomSync", "Successfully deleted from Supabase, clearing userVolumeId in Room")
            localEntity?.let { entity ->
                libraryDao.updateVolume(entity.copy(
                    userVolumeId = null, 
                    isSynced = true
                ))
            }
        }
        return result
    }

    override suspend fun getUpcomingVolumes(page: Int, pageSize: Int): List<UpcomingVolume> {
        val offset = page * pageSize
        val remoteUpcoming = seriesDao.getUpcomingVolumes(offset, pageSize)
        
        val timestamp = System.currentTimeMillis()
        libraryDao.insertUpcomingVolumes(remoteUpcoming.map { it.toEntity(timestamp) })
        Log.d("RoomSync", "Saved ${remoteUpcoming.size} upcoming volumes to local database")
        
        return remoteUpcoming
    }

    override fun getLocalUpcomingVolumes(): Flow<List<UpcomingVolume>> {
        return libraryDao.getUpcomingVolumes().map { entities ->
            entities.map { it.toModel() }
        }
    }

    override suspend fun clearLocalData() {
        libraryDao.clearAll()
        Log.d("RoomSync", "Cleared all local data (sign-out)")
    }
}
