package com.example.booktracker.presentation.screen.Profile

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.booktracker.data.local.UserPreferences
import com.example.booktracker.data.model.ProfileData
import com.example.booktracker.data.model.Statistics
import com.example.booktracker.data.repository.ProfileRepository
import com.example.booktracker.data.sync.experiment.ScenarioGenerator
import com.example.booktracker.data.sync.experiment.StrategySummary
import com.example.booktracker.data.sync.experiment.SyncExperimentRunner
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val profileRepository: ProfileRepository,
    private val userPreferences: UserPreferences,
    @ApplicationContext private val context: Context
) :
    ViewModel() {

    private val _profileData = MutableStateFlow<ProfileData?>(null)
    val profileData: StateFlow<ProfileData?> = _profileData

    private val _stats = MutableStateFlow<Statistics?>(null)
    val stats: StateFlow<Statistics?> = _stats

    val syncStrategy: StateFlow<String> = userPreferences.syncStrategy
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "LWW")

    /** Live demo state for the sync-strategy experiment (thesis Phase A). */
    private val _experimentRunning = MutableStateFlow(false)
    val experimentRunning: StateFlow<Boolean> = _experimentRunning

    private val _experimentSummary = MutableStateFlow<List<StrategySummary>>(emptyList())
    val experimentSummary: StateFlow<List<StrategySummary>> = _experimentSummary

    private val _experimentCsvPath = MutableStateFlow<String?>(null)
    val experimentCsvPath: StateFlow<String?> = _experimentCsvPath

    init {
        viewModelScope.launch {
            _profileData.value = profileRepository.getProfileData()
            _stats.value = profileRepository.getStatistics()
            Log.d("test", "${_stats.value}")
        }
    }

    fun updateSyncStrategy(strategy: String) {
        viewModelScope.launch {
            userPreferences.saveSyncStrategy(strategy)
        }
    }

    /**
     * Runs the deterministic correctness experiment (scenarios × strategies) off the main
     * thread, publishes the per-strategy summary for live display and writes the full CSV
     * to the app's external files dir for export.
     */
    fun runSyncExperiment(perArchetype: Int = 50) {
        if (_experimentRunning.value) return
        _experimentRunning.value = true
        viewModelScope.launch {
            val (summary, csvPath) = withContext(Dispatchers.Default) {
                val runner = SyncExperimentRunner()
                val results = runner.run(ScenarioGenerator().generateSuite(perArchetype))
                val dir = context.getExternalFilesDir(null) ?: context.filesDir
                val file = File(dir, "sync_experiment_results.csv").apply { writeText(runner.toCsv(results)) }
                runner.summarize(results) to file.absolutePath
            }
            _experimentSummary.value = summary
            _experimentCsvPath.value = csvPath
            _experimentRunning.value = false
        }
    }
}
