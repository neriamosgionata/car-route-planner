package com.mg4.routeplanner.data.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class NetClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * GET + decode. Transient HTTP errors (429 rate limit, 5xx) are retried
     * once with backoff; everything else propagates immediately.
     */
    suspend fun <T> getJson(url: String, serializer: kotlinx.serialization.KSerializer<T>): T =
        withContext(Dispatchers.IO) {
            var attempt = 0
            while (true) {
                val request = Request.Builder().url(url).header("User-Agent", "mg4planner/0.1").build()
                val response = client.newCall(request).execute()
                response.use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string() ?: ""
                        return@withContext json.decodeFromString(serializer, body)
                    }
                    val retryable = resp.code == 429 || resp.code >= 500
                    if (!retryable || ++attempt >= 2) {
                        throw IllegalStateException("HTTP ${resp.code} for $url")
                    }
                }
                delay(1200L * attempt)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }
}
