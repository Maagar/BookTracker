package com.example.booktracker.data.sync.experiment

import kotlinx.datetime.LocalDate
import kotlin.random.Random

/**
 * Generates seeded, reproducible concurrent-edit scenarios — the controlled
 * independent variable of the comparative study. The same seed always yields the
 * same workload, so LWW / MAX_WINS / HYBRID / baselines are compared on identical input.
 *
 * Each archetype encodes a canonical conflict from the domain and declares the
 * intended (ground-truth) resolution, which [ConvergenceOracle] checks against.
 */
class ScenarioGenerator(private val baseSeed: Long = 42L) {

    /** The canonical conflict shapes we study. */
    enum class Archetype {
        /** Both clients set a different rating — classic register conflict. */
        CONCURRENT_RATING,
        /** Both clients increment the read counter independently. */
        CONCURRENT_READ_COUNT,
        /** One client marks owned, the other deletes the row. */
        OWNED_VS_DELETE,
        /** One client updates while the other deletes. */
        UPDATE_VS_DELETE,
        /** Non-conflicting edits to disjoint fields — should always converge. */
        DISJOINT_FIELDS
    }

    /** Build one scenario for an archetype with a deterministic per-scenario seed. */
    fun generate(archetype: Archetype, index: Int): SyncScenario {
        val seed = baseSeed + archetype.ordinal * 1000L + index
        val rng = Random(seed)
        val volumeId = 1000 + index
        val t0 = 1_000_000L                      // base server timestamp
        val tA = t0 + 100 + rng.nextInt(50)      // client A edit time
        val tB = t0 + 100 + rng.nextInt(50)      // client B edit time (may precede or follow A)
        val base = UvState(volumeId, owned = false, timesRead = 0, rating = null, readDate = null, updatedAt = t0)

        return when (archetype) {
            Archetype.CONCURRENT_RATING -> {
                val ra = 1 + rng.nextInt(5)
                val rb = 1 + rng.nextInt(5)
                val a = UvEdit(volumeId, owned = true, timesRead = 1, rating = ra, readDate = D1, updatedAt = tA)
                val b = UvEdit(volumeId, owned = true, timesRead = 1, rating = rb, readDate = D1, updatedAt = tB)
                // Intent: the rating from the later real-world action wins (true LWW intent).
                val intendedRating = if (tA >= tB) ra else rb
                scenario("rating", seed, base, a, b,
                    intended = base.copy(owned = true, timesRead = 1, rating = intendedRating, readDate = D1,
                        updatedAt = maxOf(tA, tB)))
            }
            Archetype.CONCURRENT_READ_COUNT -> {
                val ca = 1 + rng.nextInt(3)
                val cb = 1 + rng.nextInt(3)
                val a = UvEdit(volumeId, owned = true, timesRead = ca, rating = null, readDate = D1, updatedAt = tA)
                val b = UvEdit(volumeId, owned = true, timesRead = cb, rating = null, readDate = D1, updatedAt = tB)
                // Intent: read counts are monotonic progress — the higher value reflects true progress.
                scenario("readcount", seed, base, a, b,
                    intended = base.copy(owned = true, timesRead = maxOf(ca, cb), readDate = D1,
                        updatedAt = maxOf(tA, tB)))
            }
            Archetype.OWNED_VS_DELETE -> {
                val a = UvEdit(volumeId, owned = true, timesRead = 1, rating = 4, readDate = D1, updatedAt = tA)
                val b = UvEdit(volumeId, owned = false, timesRead = 0, rating = null, readDate = null, updatedAt = tB, isDeleted = true)
                // Intent: the later action expresses the user's final wish.
                val intended = if (tB > tA) base.copy(present = false, updatedAt = maxOf(tA, tB))
                else base.copy(owned = true, timesRead = 1, rating = 4, readDate = D1, updatedAt = maxOf(tA, tB))
                scenario("owned_vs_delete", seed, base, a, b, intended)
            }
            Archetype.UPDATE_VS_DELETE -> {
                val a = UvEdit(volumeId, owned = true, timesRead = 2, rating = 5, readDate = D1, updatedAt = tA)
                val b = UvEdit(volumeId, owned = false, timesRead = 0, rating = null, readDate = null, updatedAt = tB, isDeleted = true)
                val intended = if (tB > tA) base.copy(present = false, updatedAt = maxOf(tA, tB))
                else base.copy(owned = true, timesRead = 2, rating = 5, readDate = D1, updatedAt = maxOf(tA, tB))
                scenario("update_vs_delete", seed, base, a, b, intended)
            }
            Archetype.DISJOINT_FIELDS -> {
                // A only changes ownership; B only changes rating. No real conflict.
                val a = UvEdit(volumeId, owned = true, timesRead = 0, rating = null, readDate = null, updatedAt = tA)
                val b = UvEdit(volumeId, owned = false, timesRead = 1, rating = 3, readDate = D1, updatedAt = tB)
                // Intent: a correct merge keeps both edits.
                scenario("disjoint", seed, base, a, b,
                    intended = base.copy(owned = true, timesRead = 1, rating = 3, readDate = D1,
                        updatedAt = maxOf(tA, tB)))
            }
        }
    }

    /** Produce [perArchetype] scenarios for every archetype. */
    fun generateSuite(perArchetype: Int = 20): List<SyncScenario> =
        Archetype.entries.flatMap { arch -> (0 until perArchetype).map { generate(arch, it) } }

    private fun scenario(
        tag: String, seed: Long, base: UvState, a: UvEdit, b: UvEdit, intended: UvState
    ) = SyncScenario(
        id = "${tag}_$seed", seed = seed, base = base, clientA = a, clientB = b, intended = intended
    )

    companion object {
        private val D1 = LocalDate(2026, 1, 15)
    }
}
