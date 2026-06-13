package com.example.booktracker.data.sync.experiment

/**
 * Runs the deterministic *correctness* experiment: every scenario under every strategy,
 * producing one [ScenarioResult] per (scenario, strategy) pair. This is the engine shared
 * by both the instrumented test (for documented results) and the in-app demo button.
 *
 * Performance metrics (latency, payload bytes, battery) are gathered by a separate runner
 * that pushes the same scenarios through the real Supabase RPCs; this one isolates merge
 * semantics from network noise.
 */
class SyncExperimentRunner {

    fun run(
        scenarios: List<SyncScenario>,
        strategies: List<SyncStrategy> = SyncStrategy.entries
    ): List<ScenarioResult> = scenarios.flatMap { scenario ->
        strategies.map { strategy -> runOne(scenario, strategy) }
    }

    /** Apply both clients' edits in the scenario's order, then check against the oracle. */
    fun runOne(scenario: SyncScenario, strategy: SyncStrategy): ScenarioResult {
        val orderedEdits = when (scenario.applyOrder) {
            ApplyOrder.A_THEN_B -> listOf(scenario.clientA, scenario.clientB)
            ApplyOrder.B_THEN_A -> listOf(scenario.clientB, scenario.clientA)
        }
        val finalState = if (strategy == SyncStrategy.CRDT) {
            // CRDT merges all edits against the shared base at the field level (order-independent).
            CrdtStrategy.merge(scenario.base, orderedEdits)
        } else {
            MergeStrategies.applyBatch(strategy, scenario.base, orderedEdits)
        }
        return ConvergenceOracle.evaluate(scenario, strategy, finalState)
    }

    /** Aggregate per-strategy convergence rate and total lost updates — the thesis summary table. */
    fun summarize(results: List<ScenarioResult>): List<StrategySummary> =
        results.groupBy { it.strategy }.map { (strategy, rs) ->
            StrategySummary(
                strategy = strategy,
                total = rs.size,
                converged = rs.count { it.converged },
                lostUpdates = rs.sumOf { it.lostUpdates },
                convergenceRate = rs.count { it.converged }.toDouble() / rs.size
            )
        }.sortedByDescending { it.convergenceRate }

    /** CSV of every run — one row per (scenario, strategy). Drop straight into Excel/Python. */
    fun toCsv(results: List<ScenarioResult>): String = buildString {
        appendLine("scenario_id,seed,strategy,apply_order,converged,lost_updates,diverged_fields,final_present,final_owned,final_times_read,final_rating")
        results.forEach { r ->
            appendLine(
                listOf(
                    r.scenarioId, r.seed, r.strategy, r.applyOrder,
                    r.converged, r.lostUpdates, r.divergedFields.joinToString("|"),
                    r.finalState.present, r.finalState.owned, r.finalState.timesRead, r.finalState.rating
                ).joinToString(",")
            )
        }
    }
}

data class StrategySummary(
    val strategy: SyncStrategy,
    val total: Int,
    val converged: Int,
    val lostUpdates: Int,
    val convergenceRate: Double
)
