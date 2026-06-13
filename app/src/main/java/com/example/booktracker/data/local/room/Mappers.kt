package com.example.booktracker.data.local.room

import com.example.booktracker.data.model.FollowedSeries
import com.example.booktracker.data.model.Series
import com.example.booktracker.data.model.UpcomingVolume
import com.example.booktracker.data.model.Volume

fun FollowedSeries.toEntity(updatedAt: Long): SeriesEntity {
    return SeriesEntity(
        id = this.series.id,
        title = this.series.title,
        mainCoverUrl = this.series.main_cover_url,
        isFollowing = true,
        volumesReadCount = this.volumes_read_count,
        volumesOwnedCount = this.volumes_owned_count,
        totalVolumesReleased = this.series.total_volumes_released,
        userSeriesId = this.id.toLong(),
        synopsis = this.series.synopsis,
        releaseDate = this.series.release_date,
        updatedAt = updatedAt,
        isSynced = true
    )
}

fun Volume.toEntity(seriesId: Int, serverTimestamp: Long): VolumeEntity {
    return VolumeEntity(
        id = this.id,
        seriesId = seriesId,
        userVolumeId = this.user_volume_id?.toLong(),
        volumeNumber = this.volume_number,
        title = this.title,
        owned = this.owned,
        timesRead = this.times_read,
        rating = this.rating,
        readDate = this.read_date,
        coverUrl = this.cover_url,
        synopsis = this.synopsis,
        releaseDate = this.release_date,
        localUpdatedAt = serverTimestamp,
        serverUpdatedAt = serverTimestamp,
        isSynced = true
    )
}

fun SeriesEntity.toSeries(): Series {
    return Series(
        id = this.id,
        created_at = "",
        title = this.title,
        main_cover_url = this.mainCoverUrl,
        is_single_volume = false, 
        release_date = this.releaseDate ?: kotlinx.datetime.LocalDate(2000, 1, 1),
        synopsis = this.synopsis,
        total_volumes_released = this.totalVolumesReleased,
        is_following = this.isFollowing
    )
}

fun VolumeEntity.toVolume(): Volume {
    return Volume(
        id = this.id,
        title = this.title,
        cover_url = this.coverUrl,
        volume_number = this.volumeNumber,
        user_volume_id = this.userVolumeId?.toInt(),
        release_date = this.releaseDate,
        times_read = this.timesRead,
        owned = this.owned,
        synopsis = this.synopsis,
        read_date = this.readDate,
        rating = this.rating
    )
}

fun UpcomingVolume.toEntity(updatedAt: Long): UpcomingVolumeEntity {
    return UpcomingVolumeEntity(
        id = this.id,
        seriesId = this.series_id,
        title = this.title,
        volumeNumber = this.volume_number,
        mainCoverUrl = this.cover_url ?: "",
        releaseDate = this.release_date,
        updatedAt = updatedAt
    )
}

fun UpcomingVolumeEntity.toModel(): UpcomingVolume {
    return UpcomingVolume(
        id = this.id,
        series_id = this.seriesId,
        title = this.title,
        series_title = "", 
        cover_url = this.mainCoverUrl,
        release_date = this.releaseDate,
        volume_number = this.volumeNumber
    )
}
