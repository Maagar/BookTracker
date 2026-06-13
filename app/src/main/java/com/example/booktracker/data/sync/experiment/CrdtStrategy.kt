package com.example.booktracker.data.sync.experiment

/**
 * Proposed conflict-free replicated data type (CRDT) for a user_volumes row.
 *
 * Unlike the row-level strategies (LWW / MAX_WINS / HYBRID), which choose one whole record
 * on conflict, this merges each field independently with a rule suited to its type:
 *
 *  - times_read : grow-only counter  -> max of all observed values (monotonic reading progress)
 *  - rating     : LWW-register       -> highest (logical clock, replica) write wins
 *  - owned      : LWW-register       -> highest (logical clock, replica) write wins (toggleable)
 *  - read_date  : LWW-register       -> highest (logical clock, replica) write wins
 *  - delete     : add-wins tombstone -> a delete wins only if strictly newer than every field write
 *
 * Because fields merge independently, concurrent edits to *different* fields both survive
 * (fixing the disjoint-edit failure of the row-level strategies). The clock+replica ordering
 * makes the merge commutative and associative, so it is order-independent — a true CRDT — and
 * does not depend on a single wall clock.
 *
 * A client's "writes" are derived by diffing each edit against the shared base state: a field
 * that differs from base was genuinely changed by that client; a field equal to base was not
 * touched and must not overwrite the other replica's change.
 */
object CrdtStrategy {

    /** ts + replica id, ordered so the merge is deterministic and order-independent. */
    private data class Stamp(val ts: Long, val replica: Int) : Comparable<Stamp> {
        override fun compareTo(other: Stamp): Int =
            if (ts != other.ts) ts.compareTo(other.ts)
            // Lower replica id wins ties (stable, independent of application order).
            else other.replica.compareTo(replica)
    }

    fun merge(base: UvState, edits: List<UvEdit>): UvState {
        val active = edits.withIndex().filter { !it.value.isDeleted }      // field-bearing edits
        val deletes = edits.withIndex().filter { it.value.isDeleted }

        // Grow-only counter: reading progress only ever increases.
        val timesRead = (listOf(base.timesRead) + active.map { it.value.timesRead }).max()

        // LWW-registers: among edits that actually changed the field, the highest stamp wins.
        val owned = resolve(base.owned, active) { it.owned }
        val rating = resolve(base.rating, active) { it.rating }
        val readDate = resolve(base.readDate, active) { it.readDate }

        // Newest field write across all changed fields (for add-wins delete arbitration).
        val latestWrite = active
            .filter { changedAnyField(base, it.value) }
            .maxOfOrNull { Stamp(it.value.updatedAt, it.index) }
        val tombstone = deletes.maxOfOrNull { Stamp(it.value.updatedAt, it.index) }

        // Add-wins: the row is removed only if a delete is strictly newer than every field write.
        val deleted = tombstone != null && (latestWrite == null || tombstone > latestWrite)
        if (deleted) return UvState.absent(base.volumeId).copy(updatedAt = tombstone!!.ts)

        val mergedTs = (listOf(base.updatedAt) + edits.map { it.updatedAt }).max()
        return UvState(
            volumeId = base.volumeId,
            owned = owned,
            timesRead = timesRead,
            rating = rating,
            readDate = readDate,
            updatedAt = mergedTs,
            present = true
        )
    }

    /** Resolve one LWW-register: keep the base value unless an edit changed it; newest stamp wins. */
    private fun <T> resolve(baseValue: T, active: List<IndexedValue<UvEdit>>, field: (UvEdit) -> T): T {
        var best: T = baseValue
        var bestStamp: Stamp? = null
        for ((index, edit) in active) {
            val value = field(edit)
            if (value == baseValue) continue                  // field untouched by this replica
            val stamp = Stamp(edit.updatedAt, index)
            if (bestStamp == null || stamp > bestStamp) {
                bestStamp = stamp
                best = value
            }
        }
        return best
    }
}

/** True if the edit changed any user-visible field relative to the shared base state. */
internal fun changedAnyField(base: UvState, edit: UvEdit): Boolean =
    edit.owned != base.owned ||
        edit.timesRead != base.timesRead ||
        edit.rating != base.rating ||
        edit.readDate != base.readDate
