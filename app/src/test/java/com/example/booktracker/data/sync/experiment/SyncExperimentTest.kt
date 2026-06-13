package com.example.booktracker.data.sync.experiment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the offline-sync experiment core. These double as the documented
 * correctness results for the thesis: they assert the *expected qualitative findings*
 * (e.g. LWW loses concurrent counter updates that MAX_WINS preserves).
 */
class SyncExperimentTest {

    private val runner = SyncExperimentRunner()
    private val gen = ScenarioGenerator()

    @Test
    fun `max_wins preserves the higher read count`() {
        val scenario = gen.generate(ScenarioGenerator.Archetype.CONCURRENT_READ_COUNT, index = 0)

        val maxWins = runner.runOne(scenario, SyncStrategy.MAX_WINS)
        // The headline claim: monotonic read progress is never lost under MAX_WINS.
        assertEquals(
            "MAX_WINS keeps the higher read count",
            maxOf(scenario.clientA.timesRead, scenario.clientB.timesRead),
            maxWins.finalState.timesRead
        )
    }

    @Test
    fun `max_wins keeps an unrated volume null after the rating-constraint fix`() {
        // Regression guard for a bug the live-RPC validation found: the original
        // greatest(coalesce(rating,0),..) wrote rating=0, violating rating BETWEEN 1 AND 5.
        // The corrected null-safe merge leaves an unrated volume null (and thus converges).
        val scenario = gen.generate(ScenarioGenerator.Archetype.CONCURRENT_READ_COUNT, index = 0)
        val maxWins = runner.runOne(scenario, SyncStrategy.MAX_WINS)

        assertEquals(null, maxWins.finalState.rating)
        assertTrue("no longer diverges on rating", maxWins.converged)
    }

    @Test
    fun `disjoint edits converge under max_wins but not under the naive baseline`() {
        val scenario = gen.generate(ScenarioGenerator.Archetype.DISJOINT_FIELDS, index = 0)

        assertTrue(runner.runOne(scenario, SyncStrategy.MAX_WINS).converged)
        // CLIENT_WINS blindly overwrites with the last edit, so it cannot merge disjoint fields.
        assertTrue(runner.runOne(scenario, SyncStrategy.CLIENT_WINS).lostUpdates > 0)
    }

    @Test
    fun `crdt converges where row-level strategies each fail`() {
        // The CRDT should ace the three archetypes that split the row-level strategies:
        // disjoint edits (only MAX_WINS handled), concurrent ratings (MAX_WINS failed),
        // concurrent read counts (LWW failed).
        listOf(
            ScenarioGenerator.Archetype.DISJOINT_FIELDS,
            ScenarioGenerator.Archetype.CONCURRENT_RATING,
            ScenarioGenerator.Archetype.CONCURRENT_READ_COUNT
        ).forEach { arch ->
            (0 until 20).forEach { i ->
                val scenario = gen.generate(arch, i)
                assertTrue(
                    "CRDT should converge on $arch #$i",
                    runner.runOne(scenario, SyncStrategy.CRDT).converged
                )
            }
        }
    }

    @Test
    fun `crdt merge is order-independent`() {
        // A genuine CRDT must give the same result regardless of which replica syncs first.
        ScenarioGenerator.Archetype.entries.forEach { arch ->
            val s = gen.generate(arch, index = 0)
            val ab = CrdtStrategy.merge(s.base, listOf(s.clientA, s.clientB))
            val ba = CrdtStrategy.merge(s.base, listOf(s.clientB, s.clientA))
            assertEquals("CRDT order-independence on $arch", ab, ba)
        }
    }

    @Test
    fun `full suite produces a summary ranking strategies by convergence rate`() {
        val results = runner.run(gen.generateSuite(perArchetype = 20))
        val summary = runner.summarize(results)

        assertEquals("all five strategies summarized", 5, summary.size)
        // The summary is sorted by convergence rate descending — the thesis result table.
        val rates = summary.map { it.convergenceRate }
        assertEquals(rates.sortedDescending(), rates)

        // Sanity: CSV export has a header plus one row per (scenario, strategy).
        val csv = runner.toCsv(results)
        assertEquals(results.size + 1, csv.trim().lines().size)
    }
}
