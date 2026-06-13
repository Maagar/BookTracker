package com.example.booktracker.data.local.room

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.datetime.LocalDate

@Entity(tableName = "series")
data class SeriesEntity(
    @PrimaryKey val id: Int,
    val title: String,
    val mainCoverUrl: String,
    val isFollowing: Boolean,
    val volumesReadCount: Int,
    val volumesOwnedCount: Int,
    val totalVolumesReleased: Int,
    val userSeriesId: Long?,
    val synopsis: String,
    val releaseDate: LocalDate?,
    val updatedAt: Long,
    val isSynced: Boolean = true
)

@Entity(tableName = "volumes")
data class VolumeEntity(
    @PrimaryKey val id: Int,
    val seriesId: Int,
    val userVolumeId: Long?,
    val volumeNumber: Int,
    val title: String,
    val owned: Boolean,
    val timesRead: Int,
    val rating: Int?,
    val readDate: LocalDate?,
    val coverUrl: String?,
    val synopsis: String?,
    val releaseDate: LocalDate?,
    val localUpdatedAt: Long,
    val serverUpdatedAt: Long,
    val isSynced: Boolean = true
)

@Entity(tableName = "upcoming_volumes")
data class UpcomingVolumeEntity(
    @PrimaryKey val id: Int,
    val seriesId: Int,
    val title: String,
    val volumeNumber: Int,
    val mainCoverUrl: String,
    val releaseDate: LocalDate?,
    val updatedAt: Long
)
