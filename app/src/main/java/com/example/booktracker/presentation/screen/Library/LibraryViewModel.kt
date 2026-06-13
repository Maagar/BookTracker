package com.example.booktracker.presentation.screen.Library

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.booktracker.data.local.UserPreferences
import com.example.booktracker.data.model.FollowedSeries
import com.example.booktracker.data.model.UpcomingVolume
import com.example.booktracker.data.repository.SeriesRepository
import com.example.booktracker.utils.NetworkHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val seriesRepository: SeriesRepository,
    private val userPreferences: UserPreferences,
    private val networkHelper: NetworkHelper
) :
    ViewModel() {

    private val _isOnline = networkHelper.isOnlineFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = networkHelper.isOnline()
    )
    val isOnline: StateFlow<Boolean> = _isOnline

    private val _sortByDate = MutableStateFlow(true)
    val sortByDate: StateFlow<Boolean> = _sortByDate

    private val _showFinished = MutableStateFlow(false)
    val showFinished: StateFlow<Boolean> = _showFinished

    private val _remoteSeries = MutableStateFlow<List<FollowedSeries>>(emptyList())
    val userSeries: StateFlow<List<FollowedSeries>> = combine(
        _isOnline,
        _remoteSeries,
        seriesRepository.getLocalFollowedSeries(),
        _sortByDate,
        _showFinished
    ) { online, remote, local, sortByDate, showFinished ->
        val baseList = if (online && remote.isNotEmpty()) remote else local
        
        baseList.filter { 
            if (showFinished) true else it.volumes_read_count < it.series.total_volumes_released
        }.sortedWith { a, b ->
            if (sortByDate) {
                b.series.release_date.compareTo(a.series.release_date)
            } else {
                a.series.title.compareTo(b.series.title)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _remoteUpcoming = MutableStateFlow<List<UpcomingVolume>>(emptyList())
    val upcomingVolumes: StateFlow<List<UpcomingVolume>> = combine(
        _isOnline,
        _remoteUpcoming,
        seriesRepository.getLocalUpcomingVolumes()
    ) { online, remote, local ->
        if (online && remote.isNotEmpty()) remote else local
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val dataSource: StateFlow<String> = combine(_isOnline, _remoteSeries) { online, remote ->
        if (online && remote.isNotEmpty()) "SUPABASE" else "ROOM"
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "ROOM")

    private val _libraryTabsState = MutableStateFlow(0)
    val libraryTabsState: StateFlow<Int> = _libraryTabsState

    private val _isFollowedRefreshing = MutableStateFlow(false)
    val isFollowedRefreshing: StateFlow<Boolean> = _isFollowedRefreshing
    private val _isUpcomingRefreshing = MutableStateFlow(false)
    val isUpcomingRefreshing: StateFlow<Boolean> = _isUpcomingRefreshing

    private val _isFetching = MutableStateFlow(true)
    val isFetching: StateFlow<Boolean> = _isFetching

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private var currentPage = 0
    private val pageSize = 20
    private var isLoading = false
    private var isLastPage = false

    private var currentPageUpcoming = 0
    private val pageSizeUpcoming = 10
    private var isLoadingUpcoming = false
    private var isLastPageUpcoming = false

    init {
        viewModelScope.launch {
            _sortByDate.value = userPreferences.sortByDate.first()
            _showFinished.value = userPreferences.showFinished.first()
            fetchFollowedSeries()
            fetchUpcomingSeries()
        }

        viewModelScope.launch {
            _isOnline.collect { online ->
                _remoteSeries.value = emptyList()
                _remoteUpcoming.value = emptyList()
                
                if (online) {
                    seriesRepository.logUnsyncedData()
                    
                    // Fetch strategy from preferences and sync
                    val strategy = userPreferences.syncStrategy.first()
                    seriesRepository.syncOfflineVolumes(strategy)

                    refreshFollowedSeries()
                    refreshUpcomingSeries()
                }
            }
        }
    }

    fun startFollowedRefreshing() {
        _isFollowedRefreshing.value = true
    }

    fun startUpcomingRefreshing() {
        _isUpcomingRefreshing.value = true
    }

    fun switchTab(index: Int) {
        _libraryTabsState.value = index
    }

    fun refreshFollowedSeries() {
        _isFetching.value = true
        _remoteSeries.value = emptyList()
        isLastPage = false
        currentPage = 0
        fetchFollowedSeries()
    }

    fun refreshUpcomingSeries() {
        _remoteUpcoming.value = emptyList()
        isLastPageUpcoming = false
        currentPageUpcoming = 0
        fetchUpcomingSeries()
    }

    fun fetchUpcomingSeries() {
        if (isLoadingUpcoming || isLastPageUpcoming) return
        if (!networkHelper.isOnline()) {
            _isFetching.value = false
            _isUpcomingRefreshing.value = false
            return
        }

        viewModelScope.launch {
            isLoadingUpcoming = true
            runCatching {
                seriesRepository.getUpcomingVolumes(currentPageUpcoming, pageSizeUpcoming)
            }.onSuccess { newVolumes ->
                if (newVolumes.size < pageSizeUpcoming) {
                    isLastPageUpcoming = true
                }
                _remoteUpcoming.value += newVolumes
                currentPageUpcoming++
            }.onFailure { e ->
                Log.e("LibraryViewModel", "Error fetching upcoming volumes", e)
            }.also {
                isLoadingUpcoming = false
                _isFetching.value = false
                _isUpcomingRefreshing.value = false
            }
        }
    }

    fun updateSorting(sortByDate: Boolean) {
        _sortByDate.value = sortByDate
        viewModelScope.launch {
            userPreferences.saveSortBy(sortByDate)
            refreshFollowedSeries()
        }
    }

    fun updateShowFinished(showFinished: Boolean) {
        _showFinished.value = showFinished
        viewModelScope.launch {
            userPreferences.saveShowFinished(showFinished)
            refreshFollowedSeries()
        }
    }

    fun fetchFollowedSeries() {
        if (isLoading || isLastPage) return
        if (!networkHelper.isOnline()) {
            isLoading = false
            _isFetching.value = false
            _isFollowedRefreshing.value = false
            return
        }

        viewModelScope.launch {
            isLoading = true
            runCatching {
                seriesRepository.getFollowedSeries(
                    page = currentPage,
                    pageSize = pageSize,
                    sortByDate = _sortByDate.value,
                    showFinished = _showFinished.value
                )
            }.onSuccess { newSeries ->
                if (newSeries.size < pageSize) {
                    isLastPage = true
                }
                _remoteSeries.value += newSeries
                currentPage++
            }.onFailure { e ->
                Log.e("SeriesViewModel", "Error fetching series", e)
            }.also {
                isLoading = false
                _isFollowedRefreshing.value = false
                _isFetching.value = false
            }
        }
    }
}
