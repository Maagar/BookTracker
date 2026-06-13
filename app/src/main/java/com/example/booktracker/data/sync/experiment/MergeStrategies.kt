package com.example.booktracker.data.sync.experiment

/**
 * Pure-Kotlin re-implementations of the server-side conflict-resolution logic.
 *
 * Each [merge] takes the current server row (`existing`, possibly absent) and one
 * incoming client edit, and returns the new server state. These mirror the Postgres
 * `sync_volumes_*` RPCs field-for-field so we can reason about convergence offline;
 * an integration test validates that this model agrees with the real database.
 */
object MergeStrategies {

    fun merge(strategy: SyncStrategy, existing: UvState, incoming: UvEdit): UvState =
        when (strategy) {
            SyncStrategy.LWW -> lww(existing, incoming)
            SyncStrategy.MAX_WINS -> maxWins(existing, incoming)
            SyncStrategy.HYBRID -> hybrid(existing, incoming)
            SyncStrategy.CLIENT_WINS -> clientWins(existing, incoming)
            SyncStrategy.CRDT -> error("CRDT merges at field level over the whole edit set; use CrdtStrategy.merge")
        }

    /** Apply a whole batch of edits in order (later edits see earlier merges). */
    fun applyBatch(strategy: SyncStrategy, start: UvState, edits: List<UvEdit>): UvState =
        edits.fold(start) { acc, e -> merge(strategy, acc, e) }

    // --- sync_volumes_lww: delete-wins, otherwise replace iff incoming is strictly newer ---
    private fun lww(existing: UvState, incoming: UvEdit): UvState {
        if (incoming.isDeleted) return deleted(existing)
        if (!existing.present) return fromEdit(incoming)            // insert
        return if (incoming.updatedAt > existing.updatedAt) fromEdit(incoming) else existing
    }

    // --- sync_volumes_max_wins: per-field maximum, always merges on conflict ---
    private fun maxWins(existing: UvState, incoming: UvEdit): UvState {
        if (incoming.isDeleted) return deleted(existing)
        if (!existing.present) return fromEdit(incoming)
        return existing.copy(
            timesRead = maxOf(existing.timesRead, incoming.timesRead),
            // Null-safe max, mirroring SQL greatest(rating, rating): keeps the higher real
            // rating and stays null when neither side is rated (avoids the illegal rating=0).
            rating = maxNullable(existing.rating, incoming.rating),
            owned = existing.owned || incoming.owned,
            readDate = latestDate(existing.readDate, incoming.readDate),
            updatedAt = maxOf(existing.updatedAt, incoming.updatedAt)
        )
    }

    // --- sync_volumes_hybrid: max-wins counter, LWW for reversible fields ---
    private fun hybrid(existing: UvState, incoming: UvEdit): UvState {
        if (incoming.isDeleted) return deleted(existing)
        if (!existing.present) return fromEdit(incoming)
        val incomingNewer = existing.updatedAt < incoming.updatedAt
        return existing.copy(
            timesRead = maxOf(existing.timesRead, incoming.timesRead),
            owned = if (incomingNewer) incoming.owned else existing.owned,
            rating = if (incomingNewer) incoming.rating else existing.rating,
            readDate = if (incomingNewer) incoming.readDate else existing.readDate,
            updatedAt = maxOf(existing.updatedAt, incoming.updatedAt)
        )
    }

    // --- baseline: client edit always wins ---
    private fun clientWins(existing: UvState, incoming: UvEdit): UvState {
        if (incoming.isDeleted) return deleted(existing)
        return fromEdit(incoming)
    }

    private fun fromEdit(e: UvEdit) = UvState(
        volumeId = e.volumeId,
        owned = e.owned,
        timesRead = e.timesRead,
        rating = e.rating,
        readDate = e.readDate,
        updatedAt = e.updatedAt,
        present = true
    )

    private fun deleted(existing: UvState) =
        UvState.absent(existing.volumeId).copy(updatedAt = existing.updatedAt)

    private fun maxNullable(a: Int?, b: Int?): Int? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }

    private fun latestDate(a: kotlinx.datetime.LocalDate?, b: kotlinx.datetime.LocalDate?) =
        when {
            a == null -> b
            b == null -> a
            a >= b -> a
            else -> b
        }
}
