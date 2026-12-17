package com.d.notes.data.cloud

/** Provides short-lived OAuth access tokens obtained via Google Identity without storing client secrets. */
fun interface AccessTokenProvider {
    suspend fun getAccessToken(): Result<String>

    /** Called when an API rejected [token] with 401, so a fresh token is fetched next time. */
    suspend fun invalidate(token: String) {}
}

/** The user must (re)connect their Google account; background work cannot fix this alone. */
class AuthRequiredException(message: String) : IllegalStateException(message)

/** A Google REST call returned a non-2xx status. [body] is the raw JSON error payload. */
class HttpStatusException(
    val code: Int,
    val body: String,
    api: String,
) : IllegalStateException("$api failed ($code)") {

    /** Google's machine-readable error reason, e.g. `rateLimitExceeded`, if present. */
    val reason: String? = REASON_PATTERN.find(body)?.groupValues?.get(1)

    private companion object {
        val REASON_PATTERN = Regex(""""reason"\s*:\s*"([^"]+)"""")
    }
}
