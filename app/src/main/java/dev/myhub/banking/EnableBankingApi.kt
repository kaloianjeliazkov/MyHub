package dev.myhub.banking

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class EnableBankingException(val code: Int, message: String) : Exception(message)

class EnableBankingApi(
    private val appId: String,
    private val vault: KeyVault,
) {
    private val base = "https://api.enablebanking.com"
    private val jsonType = "application/json".toMediaType()

    suspend fun listBanks(country: String): List<Aspsp> =
        get("/aspsps", mapOf("country" to country, "psu_type" to "personal")).let {
            EbJson.decodeFromString<AspspList>(it).aspsps
        }

    suspend fun startAuth(req: AuthRequest): AuthResponse =
        EbJson.decodeFromString(post("/auth", EbJson.encodeToString(req)))

    suspend fun createSession(code: String): SessionResponse =
        EbJson.decodeFromString(post("/sessions", EbJson.encodeToString(SessionRequest(code))))

    suspend fun balances(accountUid: String): BalancesResponse =
        EbJson.decodeFromString(get("/accounts/$accountUid/balances"))

    suspend fun transactions(
        accountUid: String,
        dateFrom: String,
        continuationKey: String? = null,
        strategy: String = "default",
    ): TransactionsResponse {
        val q = buildMap {
            put("date_from", dateFrom)
            put("strategy", strategy)
            continuationKey?.let { put("continuation_key", it) }
        }
        return EbJson.decodeFromString(get("/accounts/$accountUid/transactions", q))
    }

    suspend fun deleteSession(sessionId: String) {
        call(Request.Builder().url("$base/sessions/$sessionId").delete())
    }

    // ---------------------------------------------------------------------------

    private suspend fun get(path: String, query: Map<String, String> = emptyMap()): String {
        val url = "$base$path".toHttpUrl().newBuilder().apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        // Reads are safe to repeat: ride out short network drops ("Software caused connection abort",
        // timeouts when the phone switches Wi-Fi ↔ mobile or wakes from sleep) and brief bank hiccups.
        var attempt = 0
        while (true) {
            try {
                return call(Request.Builder().url(url).get())
            } catch (e: Exception) {
                val transient = e is java.io.IOException ||
                    (e is EnableBankingException && e.code in setOf(500, 502, 503, 504))
                if (!transient || attempt >= 2) throw e
                kotlinx.coroutines.delay(if (attempt == 0) 1_500L else 4_000L)
                attempt++
            }
        }
    }

    private suspend fun post(path: String, body: String): String =
        call(Request.Builder().url("$base$path").post(body.toRequestBody(jsonType)))

    private suspend fun call(builder: Request.Builder): String = withContext(Dispatchers.IO) {
        val request = builder
            .header("Authorization", "Bearer ${vault.createJwt(appId)}")
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw EnableBankingException(resp.code, "HTTP ${resp.code}: ${text.take(400)}")
            text
        }
    }

    companion object {
        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS) // some banks are slow
            .retryOnConnectionFailure(true)
                .build()
        }
    }
}
