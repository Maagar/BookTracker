package com.example.booktracker.data.sync.experiment

import org.junit.Test
import java.io.File

/**
 * Generates the thesis dataset on the host JVM (no device needed) — the correctness
 * experiment is pure Kotlin, so this is fully deterministic and reproducible.
 *
 * Writes three CSVs to <repo>/experiment-results/:
 *   sync_experiment_results.csv      — one row per (scenario, strategy)
 *   sync_experiment_summary.csv      — per-strategy convergence rate + lost updates
 *   sync_experiment_by_archetype.csv — strategy x archetype cross-tab (where each strategy fails)
 *
 * Run: ./gradlew :app:testDebugUnitTest --tests "*.SyncExperimentReportTest"
 */
class SyncExperimentReportTest {

    private val runner = SyncExperimentRunner()

    @Test
    fun generateDataset() {
        val perArchetype = 50
        // Tag each scenario with its archetype so we can build the cross-tab.
        val tagged = ScenarioGenerator.Archetype.entries.flatMap { arch ->
            (0 until perArchetype).map { arch to ScenarioGenerator().generate(arch, it) }
        }
        val scenarios = tagged.map { it.second }
        val archetypeOf = tagged.associate { it.second.id to it.first }

        val results = runner.run(scenarios)
        val summary = runner.summarize(results)

        val outDir = File("../experiment-results").apply { mkdirs() }
        File(outDir, "sync_experiment_results.csv").writeText(runner.toCsv(results))
        File(outDir, "sync_experiment_summary.csv").writeText(summaryCsv(summary))
        File(outDir, "sync_experiment_by_archetype.csv").writeText(byArchetypeCsv(results, archetypeOf))

        println("=== Strategy convergence summary ===")
        summary.forEach {
            println("${it.strategy}: ${"%.1f".format(it.convergenceRate * 100)}% " +
                "(${it.converged}/${it.total}), lost updates=${it.lostUpdates}")
        }
        println("Wrote CSVs to ${outDir.absolutePath}")
    }

    private fun summaryCsv(summary: List<StrategySummary>) = buildString {
        appendLine("strategy,total,converged,convergence_rate,lost_updates")
        summary.forEach { s ->
            appendLine("${s.strategy},${s.total},${s.converged},${"%.4f".format(s.convergenceRate)},${s.lostUpdates}")
        }
    }

    private fun byArchetypeCsv(
        results: List<ScenarioResult>,
        archetypeOf: Map<String, ScenarioGenerator.Archetype>
    ) = buildString {
        appendLine("archetype,strategy,total,converged,convergence_rate,lost_updates")
        results.groupBy { archetypeOf[it.scenarioId] to it.strategy }
            .toSortedMap(compareBy({ it.first?.name }, { it.second?.name }))
            .forEach { (key, rs) ->
                val conv = rs.count { it.converged }
                val rate = conv.toDouble() / rs.size
                appendLine("${key.first},${key.second},${rs.size},$conv,${"%.4f".format(rate)},${rs.sumOf { it.lostUpdates }}")
            }
    }
}
