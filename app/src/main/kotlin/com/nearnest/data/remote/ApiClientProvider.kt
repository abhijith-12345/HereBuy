// FILE GUIDE: Configures the shared Ktor HTTP client and reads the backend API base URL.
// Change this file for the behavior described above; see workbook.md for its symbol map.

package com.nearnest.data.remote

import com.nearnest.BuildConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.http.HttpMethod
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import java.io.IOException

/** Shared HTTP client for the HereBuy FastAPI service. */
object ApiClientProvider {
    val baseUrl: String = BuildConfig.API_BASE_URL.trimEnd('/')

    val isConfigured: Boolean
        get() = baseUrl.startsWith("https://") || baseUrl.startsWith("http://")

    val client: HttpClient by lazy {
        HttpClient(Android) {
            expectSuccess = false
            install(HttpRequestRetry) {
                retryIf(maxRetries = 2) { request, response ->
                    request.method == HttpMethod.Get && response.status.value in 500..599
                }
                retryOnExceptionIf(maxRetries = 2) { request, cause ->
                    request.method == HttpMethod.Get && cause.hasIoCause()
                }
                delayMillis { retry -> 300L * retry }
            }
            install(HttpTimeout) {
                requestTimeoutMillis = 30_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 30_000
            }
            install(DefaultRequest) {
                header("ngrok-skip-browser-warning", "true")
            }
            install(ContentNegotiation) {
                json(Json {
                    ignoreUnknownKeys = true
                    isLenient = true
                })
            }
        }
    }

    /** Finds I/O failures wrapped by the Android HTTP engine so safe GETs can be retried. */
    private fun Throwable.hasIoCause(): Boolean =
        generateSequence(this) { it.cause }.any { it is IOException }
}
