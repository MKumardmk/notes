package com.d.notes.data.cloud

import kotlinx.coroutines.delay
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Raw HTTP response: status, body and headers we care about. */
class HttpResponse(
    val code: Int,
    val body: String,
    private val headers: Map<String, List<String>>,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

/**
 * Minimal HTTPS client for Google REST APIs:
 * - adds the bearer token and refreshes it once on 401
 * - retries 429, 5xx, rate-limit 403s and network I/O errors with exponential backoff
 */
class GoogleHttp(
    private val tokenProvider: AccessTokenProvider,
    private val apiName: String,
    private val maxAttempts: Int = 4,
    private val initialBackoffMs: Long = 500L,
) {

    /** Sends a request and returns the body of a 2xx response, or throws [HttpStatusException]. */
    suspend fun request(
        method: String,
        url: String,
        jsonBody: String? = null,
    ): String {
        val response = send(method, url, jsonBody?.toByteArray(Charsets.UTF_8), CONTENT_TYPE_JSON)
        if (response.code !in 200..299) throw HttpStatusException(response.code, response.body, apiName)
        return response.body
    }

    /**
     * Sends a request and returns the response whatever its status (after auth/backoff handling).
     * Used for resumable uploads, where 308 is an expected answer.
     */
    suspend fun send(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        extraHeaders: Map<String, String> = emptyMap(),
        authenticated: Boolean = true,
    ): HttpResponse {
        var attempt = 0
        var backoffMs = initialBackoffMs
        var refreshedToken = false
        while (true) {
            attempt++
            val token = if (authenticated) tokenProvider.getAccessToken().getOrThrow() else null
            val response = try {
                execute(method, url, body, contentType, extraHeaders, token)
            } catch (e: IOException) {
                if (attempt < maxAttempts) {
                    delay(backoffMs)
                    backoffMs *= 2
                    continue
                }
                throw e
            }

            if (response.code == 401 && token != null && !refreshedToken) {
                tokenProvider.invalidate(token)
                refreshedToken = true
                continue
            }
            if (isRetryable(response) && attempt < maxAttempts) {
                delay(backoffMs)
                backoffMs *= 2
                continue
            }
            return response
        }
    }

    private fun isRetryable(response: HttpResponse): Boolean = when (response.code) {
        429, 500, 502, 503, 504 -> true
        403 -> HttpStatusException(response.code, response.body, apiName).reason in RATE_LIMIT_REASONS
        else -> false
    }

    private fun execute(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        extraHeaders: Map<String, String>,
        token: String?,
    ): HttpResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            // Drive answers resumable chunks with 308 (no Location); it must never be followed.
            instanceFollowRedirects = false
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                setFixedLengthStreamingMode(body.size)
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return HttpResponse(code, text, conn.headerFields.filterKeys { it != null })
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val CONTENT_TYPE_JSON = "application/json; charset=UTF-8"
        const val TIMEOUT_MS = 30_000
        private val RATE_LIMIT_REASONS = setOf("rateLimitExceeded", "userRateLimitExceeded")
    }
}
