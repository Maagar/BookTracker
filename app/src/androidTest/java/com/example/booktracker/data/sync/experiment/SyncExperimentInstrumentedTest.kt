package com.example.booktracker.data.sync.experiment

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Documented-results runner for the thesis. Executes the full correctness experiment
 * (every scenario × every strategy) and writes two artifacts to the device's external
 * files dir, ready to pull with `adb pull` and drop into Excel/Python:
 *
 *   sync_experiment_results.csv  — one row per (scenario, strategy)
 *   sync_experiment_summary.csv  — per-strategy convergence rate and lost updates
 *
 * Run from Android Studio (right-click ▸ Run) or:
 *   ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class SyncExperimentInstrumentedTest {

    private val runner = SyncExperimentRunner()
    private val generator = ScenarioGenerator()

    @Test
    fun runFullCorrectnessExperimentAndExportCsv() {
        val scenarios = generator.generateSuite(perArchetype = 50)
        val results = runner.run(scenarios)
        val summary = runner.summarize(results)

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // Internal filesDir is reliably retrievable on modern Android via:
        //   adb exec-out run-as com.example.booktracker cat files/sync_experiment_results.csv
        val dir = ctx.filesDir

        File(dir, "sync_experiment_results.csv").writeText(runner.toCsv(results))
        File(dir, "sync_experiment_summary.csv").writeText(summaryCsv(summary))

        // Echo the headline table to logcat for quick inspection.
        Log.i("SyncExperiment", "=== Strategy convergence summary ===")
        summary.forEach {
            Log.i(
                "SyncExperiment",
                "${it.strategy}: ${"%.1f".format(it.convergenceRate * 100)}% converged " +
                    "(${it.converged}/${it.total}), lost updates=${it.lostUpdates}"
            )
        }
        Log.i("SyncExperiment", "CSV written to: ${dir.absolutePath}")

        assertTrue("experiment produced results", results.isNotEmpty())
    }

    private fun summaryCsv(summary: List<StrategySummary>): String = buildString {
        appendLine("strategy,total,converged,convergence_rate,lost_updates")
        summary.forEach { s ->
            appendLine("${s.strategy},${s.total},${s.converged},${"%.4f".format(s.convergenceRate)},${s.lostUpdates}")
        }
    }
}
