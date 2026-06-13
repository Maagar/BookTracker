package com.example.booktracker.data.sync.experiment

/**
 * Decides whether a strategy's merged result matches the *intended* semantic outcome
 * of a scenario, and which fields diverged.
 *
 * The "intended" state is the ground truth the experiment designer declares for each
 * scenario (e.g. "two independent read-counts should converge to the higher value").
 * Comparing each strategy's output against this intent is what lets us quantify
 * **lost updates** per strategy — the headline correctness metric of the study.
 */
object ConvergenceOracle {

    fun evaluate(
        scenario: SyncScenario,
        strategy: SyncStrategy,
        finalState: UvState
    ): ScenarioResult {
        val diverged = mutableListOf<String>()
        val expected = scenario.intended

        if (finalState.present != expected.present) diverged += "present"
        // Only compare value-fields when both agree the row exists.
        if (finalState.present && expected.present) {
            if (finalState.owned != expected.owned) diverged += "owned"
            if (finalState.timesRead != expected.timesRead) diverged += "timesRead"
            if (finalState.rating != expected.rating) diverged += "rating"
            if (finalState.readDate != expected.readDate) diverged += "readDate"
        }

        return ScenarioResult(
            scenarioId = scenario.id,
            seed = scenario.seed,
            strategy = strategy,
            applyOrder = scenario.applyOrder,
            finalState = finalState,
            intended = expected,
            divergedFields = diverged
        )
    }
}
