package com.example.booktracker.data.sync.experiment

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.booktracker.BuildConfig
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Empirically validates that the pure-Kotlin [MergeStrategies] model agrees with the real
 * Postgres `sync_volumes_*` RPCs, by replaying representative scenarios against the live
 * database on a dedicated test account and comparing the merged row to the model's prediction.
 *
 * This is the credibility step for the thesis: it lets us state that the offline correctness
 * results were verified against the production database, not just simulated.
 *
 * Requires TEST_EMAIL / TEST_PASSWORD in local.properties (git-ignored). The account is
 * auto-provisioned on first run if email confirmation is disabled; otherwise create & confirm
 * it once via the app's sign-up screen.
 */
@RunWith(AndroidJUnit4::class)
class RpcValidationInstrumentedTest {

    companion object {
        private lateinit var client: SupabaseClient
        private var testVolumeId: Int = -1

        @BeforeClass
        @JvmStatic
        fun setUp() {
            runBlocking {
                client = createSupabaseClient(BuildConfig.SUPABASE_URL, BuildConfig.API_KEY) {
                    install(Auth)
                    install(Postgrest)
                }
                signInOrSignUp(client.auth)

                // Pick any real volume (anon/auth read on volumes is allowed) to act as the test row.
                testVolumeId = client.postgrest.from("volumes")
                    .select { limit(1) }
                    .decodeList<VolumeIdRow>()
                    .firstOrNull()?.id ?: error("No volumes in DB to use as a test row")
                Log.i("RpcValidation", "Using test volume_id=$testVolumeId")
            }
        }

        @AfterClass
        @JvmStatic
        fun tearDown() {
            runBlocking {
                runCatching { deleteTestRow() }
                runCatching { client.auth.signOut() }
            }
        }

        private suspend fun signInOrSignUp(auth: Auth) {
            val email = BuildConfig.TEST_EMAIL
            val password = BuildConfig.TEST_PASSWORD
            require(email.isNotBlank() && password.isNotBlank()) {
                "Set TEST_EMAIL and TEST_PASSWORD (quoted) in local.properties"
            }
            val signedIn = runCatching {
                auth.signInWith(Email) { this.email = email; this.password = password }
            }.isSuccess
            if (!signedIn) {
                runCatching {
                    auth.signUpWith(Email) {
                        this.email = email; this.password = password
                        this.data = buildJsonObject { put("username", "synctestuser") }
                    }
                }
                auth.signInWith(Email) { this.email = email; this.password = password }
            }
        }

        private suspend fun deleteTestRow() {
            client.postgrest.from("user_volumes").delete {
                filter { eq("volume_id", testVolumeId) }
            }
        }
    }

    @Serializable
    private data class VolumeIdRow(val id: Int)

    @Serializable
    private data class UserVolumeRow(
        val owned: Boolean,
        val times_read: Int,
        val rating: Int? = null,
        val read_date: String? = null
    )

    /** Validate every representative archetype under the three real strategies. */
    @Test
    fun kotlinModelMatchesLiveRpcs() = runBlocking {
        val gen = ScenarioGenerator()
        val archetypes = ScenarioGenerator.Archetype.entries
        val strategies = listOf(SyncStrategy.LWW, SyncStrategy.MAX_WINS, SyncStrategy.HYBRID, SyncStrategy.CRDT)

        val mismatches = mutableListOf<String>()
        var checked = 0

        for (arch in archetypes) {
            val scenario = gen.generate(arch, index = 0)
            for (strategy in strategies) {
                val edits = listOf(scenario.clientA, scenario.clientB)
                val model = if (strategy == SyncStrategy.CRDT)
                    CrdtStrategy.merge(scenario.base, edits)
                else
                    MergeStrategies.applyBatch(strategy, scenario.base, edits)
                checked++
                when (val live = runScenarioAgainstLiveRpc(scenario, strategy)) {
                    is LiveOutcome.Ok ->
                        if (!sameValueFields(live.result, model)) {
                            mismatches += "[$arch/$strategy] live=${live.result} model=${model.summary()}"
                        }
                    is LiveOutcome.Error ->
                        // The RPC rejected/failed where the model produced a state — a real divergence.
                        mismatches += "[$arch/$strategy] live RPC error: ${live.message} | model=${model.summary()}"
                }
            }
        }

        Log.i("RpcValidation", "Validated $checked (scenario,strategy) pairs against live RPCs")
        mismatches.forEach { Log.w("RpcValidation", "MISMATCH $it") }
        assertTrue(
            "Kotlin model diverged from live RPCs:\n${mismatches.joinToString("\n")}",
            mismatches.isEmpty()
        )
    }

    /** Seed base, push client A then client B through the real RPC, read back the merged row. */
    private suspend fun runScenarioAgainstLiveRpc(
        scenario: SyncScenario,
        strategy: SyncStrategy
    ): LiveOutcome {
        deleteTestRow()
        return runCatching {
            seedBase(scenario.base)
            callSync(strategy, scenario.base, scenario.clientA)
            callSync(strategy, scenario.base, scenario.clientB)
            LiveOutcome.Ok(readBack())
        }.getOrElse { e ->
            LiveOutcome.Error(e.message?.lineSequence()?.firstOrNull() ?: e.toString())
        }
    }

    private sealed interface LiveOutcome {
        data class Ok(val result: LiveResult) : LiveOutcome
        data class Error(val message: String) : LiveOutcome
    }

    private suspend fun seedBase(base: UvState) {
        // Directly establish the existing server row with a known updated_at (ms -> seconds).
        val row = buildJsonObject {
            put("volume_id", testVolumeId)
            put("owned", base.owned)
            put("times_read", base.timesRead)
            base.rating?.let { put("rating", it) }
            base.readDate?.let { put("read_date", it.toString()) }
            // updated_at as ISO from epoch millis so LWW comparisons are meaningful.
            put("updated_at", isoFromMillis(base.updatedAt))
            // Per-field CRDT clocks seeded at the base time (ignored by the row-level RPCs).
            put("owned_ts", base.updatedAt)
            put("rating_ts", base.updatedAt)
            put("read_date_ts", base.updatedAt)
        }
        client.postgrest.from("user_volumes").upsert(row) { onConflict = "profile_id, volume_id" }
    }

    private suspend fun callSync(strategy: SyncStrategy, base: UvState, edit: UvEdit) {
        if (strategy == SyncStrategy.CRDT) {
            callCrdt(base, edit)
            return
        }
        val payload = buildJsonArray {
            add(buildJsonObject {
                put("volume_id", testVolumeId) // map the scenario onto the real test row's volume
                put("owned", edit.owned)
                put("times_read", edit.timesRead)
                edit.readDate?.let { put("read_date", it.toString()) }
                edit.rating?.let { put("rating", it) }
                put("updated_at", edit.updatedAt) // bigint millis, as the app sends
                put("is_deleted", edit.isDeleted)
            })
        }
        val fn = when (strategy) {
            SyncStrategy.LWW -> "sync_volumes_lww"
            SyncStrategy.MAX_WINS -> "sync_volumes_max_wins"
            SyncStrategy.HYBRID -> "sync_volumes_hybrid"
            else -> error("Only server-side RPC strategies are validated here")
        }
        client.postgrest.rpc(fn, mapOf("payload" to Json.parseToJsonElement(payload.toString())))
    }

    /**
     * CRDT payload: each field carries its own clock. A field the client changed (differs from
     * base) is stamped at the edit time; an untouched field keeps the base clock so it cannot
     * overwrite the other replica's change. Mirrors how a real client tracks per-field versions.
     */
    private suspend fun callCrdt(base: UvState, edit: UvEdit) {
        val payload = buildJsonArray {
            add(buildJsonObject {
                put("volume_id", testVolumeId)
                put("owned", edit.owned)
                put("owned_ts", if (edit.owned != base.owned) edit.updatedAt else base.updatedAt)
                put("times_read", edit.timesRead)
                edit.rating?.let { put("rating", it) }
                put("rating_ts", if (edit.rating != base.rating) edit.updatedAt else base.updatedAt)
                edit.readDate?.let { put("read_date", it.toString()) }
                put("read_date_ts", if (edit.readDate != base.readDate) edit.updatedAt else base.updatedAt)
                put("is_deleted", edit.isDeleted)
                if (edit.isDeleted) put("deleted_ts", edit.updatedAt)
            })
        }
        client.postgrest.rpc("sync_volumes_crdt", mapOf("payload" to Json.parseToJsonElement(payload.toString())))
    }

    private suspend fun readBack(): LiveResult {
        val rows = client.postgrest.from("user_volumes")
            .select { filter { eq("volume_id", testVolumeId) } }
            .decodeList<UserVolumeRow>()
        val r = rows.firstOrNull() ?: return LiveResult(present = false)
        return LiveResult(
            present = true,
            owned = r.owned,
            timesRead = r.times_read,
            rating = r.rating,
            readDate = r.read_date?.let { LocalDate.parse(it) }
        )
    }

    private fun sameValueFields(live: LiveResult, model: UvState): Boolean {
        if (live.present != model.present) return false
        if (!live.present) return true
        if (live.owned != model.owned) return false
        if (live.timesRead != model.timesRead) return false
        if (live.rating != model.rating) return false

        // read_date is now client-authoritative: the set_read_date trigger only defaults to
        // CURRENT_DATE when the client supplies none. Edge case: HYBRID can bump times_read>0
        // (max-wins) while dropping the read_date (LWW takes the older edit's null), so the
        // merged state has times_read>0 with no date. The trigger then backfills CURRENT_DATE,
        // so we can't assert an exact value — only that the invariant holds (a non-null date).
        return if (model.timesRead > 0 && model.readDate == null) {
            live.readDate != null
        } else {
            live.readDate == model.readDate
        }
    }

    private data class LiveResult(
        val present: Boolean,
        val owned: Boolean = false,
        val timesRead: Int = 0,
        val rating: Int? = null,
        val readDate: LocalDate? = null
    )

    private fun UvState.summary() =
        "UvState(present=$present, owned=$owned, timesRead=$timesRead, rating=$rating, readDate=$readDate)"

    private fun isoFromMillis(ms: Long): String =
        kotlin.time.Instant.fromEpochMilliseconds(ms).toString()
}
