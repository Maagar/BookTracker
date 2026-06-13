package com.example.booktracker.data.sync.experiment

import kotlinx.datetime.LocalDate

/**
 * Pure-Kotlin model of the offline-sync experiment platform.
 *
 * These types describe the *conflict surface* of a `user_volumes` row (the only
 * user-mutable entity that is synced) and let us replay seeded, concurrent edit
 * scenarios against any merge strategy deterministically — independent of the
 * network or Supabase. The same scenarios can later be pushed through the real
 * RPCs to measure performance; the deterministic model is what we use to reason
 * about *correctness* (lost updates, convergence).
 */

/** Server-side state of a single user_volumes row. `present = false` means the row is absent/deleted. */
data class UvState(
    val volumeId: Int,
    val owned: Boolean,
    val timesRead: Int,
    val rating: Int?,
    val readDate: LocalDate?,
    val updatedAt: Long,
    val present: Boolean = true
) {
    companion object {
        /** Convenience for an absent row (e.g. user has never recorded this volume). */
        fun absent(volumeId: Int) = UvState(volumeId, false, 0, null, null, 0L, present = false)
    }
}

/**
 * One offline edit a client pushes during sync. Mirrors the JSON payload built in
 * [com.example.booktracker.data.repository.Impl.SeriesRepositoryImpl.syncOfflineVolumes].
 * `isDeleted` corresponds to the `is_deleted` flag derived there.
 */
data class UvEdit(
    val volumeId: Int,
    val owned: Boolean,
    val timesRead: Int,
    val rating: Int?,
    val readDate: LocalDate?,
    val updatedAt: Long,
    val isDeleted: Boolean = false
)

/** The set of conflict-resolution strategies under comparison. */
enum class SyncStrategy {
    /** Last-Write-Wins by wall-clock `updated_at`. Mirrors `sync_volumes_lww`. */
    LWW,

    /** Per-field maximum (times_read max, rating max, owned OR, read_date latest). Mirrors `sync_volumes_max_wins`. */
    MAX_WINS,

    /** Max-wins for the counter, LWW for reversible fields. Mirrors `sync_volumes_hybrid`. */
    HYBRID,

    /** Naive baseline: incoming client edit always wins on conflict ("last device to sync wins"). */
    CLIENT_WINS,

    /**
     * Proposed field-level CRDT: per-field merge with type-appropriate rules and a logical
     * clock — grow-only max for the counter, LWW-register (clock-keyed) for rating/owned/
     * read_date, add-wins tombstone for deletes. Merges fields independently, so concurrent
     * edits to disjoint fields never conflict. See [CrdtStrategy].
     */
    CRDT
}

/**
 * A single concurrent-edit scenario: a starting server state for one volume plus the
 * edits two offline clients independently made, and the *intended* semantic outcome
 * (ground truth declared by the scenario designer — see [ConvergenceOracle]).
 *
 * `applyOrder` controls which client's batch reaches the server first.
 */
data class SyncScenario(
    val id: String,
    val seed: Long,
    val base: UvState,
    val clientA: UvEdit,
    val clientB: UvEdit,
    val intended: UvState,
    val applyOrder: ApplyOrder = ApplyOrder.A_THEN_B
)

enum class ApplyOrder { A_THEN_B, B_THEN_A }

/** Outcome of running one scenario under one strategy. */
data class ScenarioResult(
    val scenarioId: String,
    val seed: Long,
    val strategy: SyncStrategy,
    val applyOrder: ApplyOrder,
    val finalState: UvState,
    val intended: UvState,
    /** Number of fields whose final value diverges from the intended (ground-truth) value. */
    val divergedFields: List<String>
) {
    val converged: Boolean get() = divergedFields.isEmpty()
    val lostUpdates: Int get() = divergedFields.size
}
