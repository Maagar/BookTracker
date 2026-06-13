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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Performance benchmark: pushes identical workloads through each live sync RPC and measures
 * server merge latency and payload size, swept across batch sizes. This is the cost side of the
 * correctness-vs-cost tradeoff — in particular it quantifies the CRDT's per-field-clock overhead.
 *
 * Results are written to logcat (tag "SyncBenchmark") as CSV; capture with:
 *   adb logcat -d -s SyncBenchmark:I
 *
 * Storage overhead is reported analytically (the CRDT adds 4 nullable bigint columns per row).
 */
@RunWith(AndroidJUnit4::class)
class SyncBenchmarkInstrumentedTest {

    companion object {
        private const val REPS = 30
        private const val WARMUP = 3
        private val SIZES = listOf(1, 50, 500)
        private val STRATEGIES = listOf(
            SyncStrategy.LWW, SyncStrategy.MAX_WINS, SyncStrategy.HYBRID, SyncStrategy.CRDT
        )

        private lateinit var client: SupabaseClient
        private var volumeIds: List<Int> = emptyList()

        @BeforeClass
        @JvmStatic
        fun setUp() {
            runBlocking {
                client = createSupabaseClient(BuildConfig.SUPABASE_URL, BuildConfig.API_KEY) {
                    install(Auth); install(Postgrest)
                }
                signIn(client.auth)
                volumeIds = client.postgrest.from("volumes")
                    .select { limit(500) }
                    .decodeList<VolumeIdRow>()
                    .map { it.id }
                Log.i("SyncBenchmark", "Fetched ${volumeIds.size} volume ids for benchmarking")
            }
        }

        @AfterClass
        @JvmStatic
        fun tearDown() {
            runBlocking {
                runCatching { client.postgrest.from("user_volumes").delete { filter { gte("volume_id", 0) } } }
                runCatching { client.auth.signOut() }
            }
        }

        private suspend fun signIn(auth: Auth) {
            val email = BuildConfig.TEST_EMAIL
            val password = BuildConfig.TEST_PASSWORD
            require(email.isNotBlank() && password.isNotBlank()) { "Set TEST_EMAIL/TEST_PASSWORD in local.properties" }
            auth.signInWith(Email) { this.email = email; this.password = password }
        }
    }

    @Serializable
    private data class VolumeIdRow(val id: Int)

    @Test
    fun benchmarkSyncRpcs() = runBlocking<Unit> {
        Log.i("SyncBenchmark", "strategy,batch_size,payload_bytes,latency_median_ms,latency_p95_ms")

        for (size in SIZES) {
            val ids = volumeIds.take(size)
            if (ids.isEmpty()) continue
            for (strategy in STRATEGIES) {
                val payloadJson = buildPayload(strategy, ids)
                val payloadBytes = payloadJson.toByteArray(Charsets.UTF_8).size

                repeat(WARMUP) { callRpc(strategy, payloadJson) }
                val latencies = (1..REPS).map {
                    val t0 = System.nanoTime()
                    callRpc(strategy, payloadJson)
                    (System.nanoTime() - t0) / 1_000_000.0
                }.sorted()

                Log.i(
                    "SyncBenchmark",
                    "$strategy,${ids.size},$payloadBytes,${"%.1f".format(median(latencies))},${"%.1f".format(p95(latencies))}"
                )
            }
        }

        // Storage overhead is structural: 4 nullable bigint columns added by the CRDT.
        Log.i("SyncBenchmark", "storage_overhead_bytes_per_row=32 (owned_ts,rating_ts,read_date_ts,deleted_ts = 4 x bigint)")
    }

    private suspend fun callRpc(strategy: SyncStrategy, payloadJson: String) {
        val fn = when (strategy) {
            SyncStrategy.LWW -> "sync_volumes_lww"
            SyncStrategy.MAX_WINS -> "sync_volumes_max_wins"
            SyncStrategy.HYBRID -> "sync_volumes_hybrid"
            SyncStrategy.CRDT -> "sync_volumes_crdt"
            else -> error("not an RPC strategy")
        }
        client.postgrest.rpc(fn, mapOf("payload" to Json.parseToJsonElement(payloadJson)))
    }

    /** Build a realistic sync payload of [ids] volumes for the given strategy. */
    private fun buildPayload(strategy: SyncStrategy, ids: List<Int>): String {
        val now = System.currentTimeMillis()
        val arr = buildJsonArray {
            ids.forEach { id ->
                add(buildJsonObject {
                    put("volume_id", id)
                    put("owned", true)
                    put("times_read", 1)
                    put("rating", 4)
                    put("read_date", "2026-01-15")
                    put("is_deleted", false)
                    if (strategy == SyncStrategy.CRDT) {
                        put("owned_ts", now)
                        put("rating_ts", now)
                        put("read_date_ts", now)
                    } else {
                        put("updated_at", now)
                    }
                })
            }
        }
        return arr.toString()
    }

    private fun median(sorted: List<Double>): Double {
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }

    private fun p95(sorted: List<Double>): Double {
        val idx = Math.ceil(0.95 * sorted.size).toInt().coerceIn(1, sorted.size) - 1
        return sorted[idx]
    }
}
