package com.example.booktracker.presentation.ui.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.booktracker.data.model.Series
import com.example.booktracker.data.model.SeriesInfo
import com.example.booktracker.data.model.Volume
import com.example.booktracker.data.model.VolumeToInsert
import com.example.booktracker.data.model.VolumeToUpdate
import com.example.booktracker.data.repository.SeriesRepository
import com.example.booktracker.utils.NetworkHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@HiltViewModel
class SeriesViewModel @Inject constructor(
    private val seriesRepository: SeriesRepository,
    private val networkHelper: NetworkHelper
) :
    ViewModel() {

    private val _isOnline = networkHelper.isOnlineFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = networkHelper.isOnline()
    )
    val isOnline: StateFlow<Boolean> = _isOnline

    private val _remoteVolumes = MutableStateFlow<List<Volume>>(emptyList())
    private val _localVolumes = MutableStateFlow<List<Volume>>(emptyList())

    val volumes: StateFlow<List<Volume>> = combine(_isOnline, _remoteVolumes, _localVolumes) { online, remote, local ->
        if (online && remote.isNotEmpty()) remote else local
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val dataSource: StateFlow<String> = combine(_isOnline, _remoteVolumes) { online, remote ->
        if (online && remote.isNotEmpty()) "SUPABASE" else "ROOM"
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "ROOM")

    private val _seriesRefreshFlag = MutableStateFlow(false)
    val seriesRefreshFlag: StateFlow<Boolean> = _seriesRefreshFlag

    private val _seriesTabsState = MutableStateFlow(0)
    val seriesTabsState: StateFlow<Int> = _seriesTabsState

    private val _seriesInfo = MutableStateFlow(SeriesInfo())
    val seriesInfo: StateFlow<SeriesInfo> = _seriesInfo

    private val _series = MutableStateFlow<Series?>(null)
    val series: StateFlow<Series?> = _series

    private val _volume = MutableStateFlow<Volume?>(null)
    val volume: StateFlow<Volume?> = _volume

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private var volumesJob: Job? = null

    init {
        viewModelScope.launch {
            _isOnline.collect { online ->
                // Clear state on connection change to ensure fresh view from new source
                _remoteVolumes.value = emptyList()
                
                // If we are currently showing a series, reload its details
                _series.value?.id?.let { id ->
                    loadSeriesDetails(seriesId = id)
                }
            }
        }
    }

    fun selectVolumeById(volumeId: Int) {
        val selectedVolume = volumes.value.find { it.id == volumeId }
        if (selectedVolume != null) {
            _volume.value = selectedVolume
        } else {
            Log.e("SeriesViewModel", "Volume with ID $volumeId not found in volumes.")
        }
    }

    fun onVolumeSelected(seriesId: Int, volumeId: Int, onComplete: () -> Unit) {
        viewModelScope.launch {
            seriesRepository.getLocalVolumes(seriesId).collect { volumesList ->
                if (volumesList.isNotEmpty()) {
                    _localVolumes.value = volumesList
                    selectVolumeById(volumeId)
                    onComplete()
                    cancel()
                }
            }
        }
        if (networkHelper.isOnline()) {
            viewModelScope.launch {
                val remote = seriesRepository.getVolumes(seriesId)
                _remoteVolumes.value = remote
            }
        }
    }

    fun selectVolume(index: Int) {
        _volume.value = volumes.value[index]
    }

    fun clearSelectedVolume() {
        _volume.value = null
    }

    fun selectSeries(series: Series) {
        _series.value = series
    }

    fun clearSelectedSeries() {
        _series.value = null
    }

    fun switchTab(index: Int) {
        _seriesTabsState.value = index
    }

    fun clearVolumeList() {
        _localVolumes.value = emptyList()
        _remoteVolumes.value = emptyList()
    }

    fun fetchSeriesInfo(seriesId: Int) {
        viewModelScope.launch {
            _seriesInfo.value = seriesRepository.getSeriesInfo(seriesId)
        }
    }

    fun fetchSeries(seriesId: Int) {
        viewModelScope.launch {
            runCatching {
                seriesRepository.getSeriesById(seriesId)
            }.onSuccess { series ->
                _series.value = series
            }.onFailure { exception ->
                Log.e("SeriesViewModel", "Error fetching series", exception)
            }
        }
    }

    fun loadSeriesDetails(series: Series? = null, seriesId: Int) {
        volumesJob?.cancel()
        volumesJob = viewModelScope.launch {
            seriesRepository.getLocalVolumes(seriesId).collectLatest { localVolumes ->
                _localVolumes.value = localVolumes
                // Update selected volume if it exists
                _volume.value?.let { current ->
                    _volume.value = localVolumes.find { it.id == current.id }
                }
            }
        }

        viewModelScope.launch {
            if (series != null) {
                _series.value = series
            } else {
                val localSeries = seriesRepository.getLocalSeriesById(seriesId)
                if (localSeries != null) {
                    _series.value = localSeries
                }
            }

            if (!networkHelper.isOnline()) {
                Log.d("SeriesViewModel", "Offline: Skipping network fetch for series $seriesId")
                return@launch
            }

            runCatching {
                // Fetch volumes - will update Room via repository
                val remote = seriesRepository.getVolumes(seriesId)
                _remoteVolumes.value = remote

                // Refresh basic series info
                val refreshedSeries = seriesRepository.getSeriesById(seriesId)
                _series.value = refreshedSeries

                _seriesInfo.value = seriesRepository.getSeriesInfo(seriesId)
            }.onFailure {
                Log.e("SeriesViewModel", "Error loading series details for seriesId $seriesId", it)
            }
        }
    }


    fun fetchVolumes(seriesId: Int) {
        viewModelScope.launch {
            try {
                val volumeList = seriesRepository.getVolumes(seriesId)
                _remoteVolumes.value = volumeList
            } catch (e: Exception) {
                Log.e("SeriesViewModel", "Error fetching volumes", e)
            }
        }
    }

    fun onFollowSeries(seriesId: Int, onSuccess: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val result = seriesRepository.followSeries(seriesId)
                onSuccess(result)

                _seriesRefreshFlag.value = true
            } catch (e: Exception) {
                onSuccess(false)
            }
        }
    }

    fun onUnfollowSeries(seriesId: Int, onSuccess: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val result = seriesRepository.unfollowSeries(seriesId)
                onSuccess(result)
                _seriesRefreshFlag.value = true
            } catch (e: Exception) {
                onSuccess(false)
            }
        }
    }

    fun resetRefreshFlag() {
        _seriesRefreshFlag.value = false
    }

    fun onUserVolumeInsert(volumeToInsert: VolumeToInsert) {
        _errorMessage.value = null
        viewModelScope.launch {
            try {
                seriesRepository.insertUserVolume(volumeToInsert)
                _seriesRefreshFlag.value = true
            } catch (e: Exception) {
                Log.e("error", "error inserting the volume")
                _errorMessage.value = "Failed to update volume."
            }
        }
    }

    fun onUserVolumeUpdate(volumeToUpdate: VolumeToUpdate) {
        _errorMessage.value = null
        viewModelScope.launch {
            try {
                seriesRepository.updateUserVolume(volumeToUpdate)
                _seriesRefreshFlag.value = true
            } catch (e: Exception) {
                Log.e("error", "error updating the volume")
                _errorMessage.value = "Failed to update volume."
            }
        }
    }

    fun onUserVolumeDelete(userVolumeId: Int, volumeId: Int) {
        _errorMessage.value = null
        viewModelScope.launch {
            try {
                seriesRepository.deleteUserVolume(userVolumeId)
                _seriesRefreshFlag.value = true
            } catch (e: Exception) {
                Log.e("error", "error deleting the volume")
                _errorMessage.value = "Failed to delete volume."
            }
        }
    }
}
