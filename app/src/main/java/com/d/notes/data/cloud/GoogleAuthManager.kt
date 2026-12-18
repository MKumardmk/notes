package com.d.notes.data.cloud

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Outcome of asking Google Identity for Drive/Sheets access. */
sealed interface AuthorizationOutcome {
    /** Access granted without user interaction. [email] may be null if Google did not return it. */
    data class Granted(val email: String?, val accessToken: String) : AuthorizationOutcome

    /** The user must see a consent / account chooser screen; launch [pendingIntent] from an Activity. */
    data class NeedsUserConsent(val pendingIntent: PendingIntent) : AuthorizationOutcome
}

/**
 * Wraps Google Identity's [com.google.android.gms.auth.api.identity.AuthorizationClient].
 *
 * Only `drive.file` is requested: it also covers the Sheets API for the spreadsheets this app
 * creates, and as a non-sensitive scope it lets the OAuth app run in production without
 * verification, so access does not expire after 7 days as it does in testing mode.
 * No client secret is used or stored: the Android OAuth client is matched by package name and signing certificate in Google Cloud Console.
 * Access tokens are short-lived and cached by Google Play services, never by this app.
 */
class GoogleAuthManager(context: Context) {

    private val appContext = context.applicationContext
    private val client = Identity.getAuthorizationClient(appContext)

    suspend fun authorize(accountEmail: String?): AuthorizationOutcome {
        val request = AuthorizationRequest.Builder()
            .setRequestedScopes(SCOPES)
            .apply { if (!accountEmail.isNullOrBlank()) setAccount(Account(accountEmail, ACCOUNT_TYPE)) }
            .build()
        return client.authorize(request).await().toOutcome()
    }

    /** Parses the Intent returned after the user finished the consent screen. */
    fun outcomeFromConsentIntent(data: Intent?): AuthorizationOutcome =
        client.getAuthorizationResultFromIntent(data).toOutcome()

    /** Drops a cached token that the API rejected, so the next authorize() fetches a fresh one. */
    suspend fun clearToken(token: String) {
        runCatching {
            client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
        }
    }

    /**
     * Email of the account that granted [accessToken]. Google only fills the email into the
     * authorization result when an email scope is requested, so ask Drive instead
     * (works with the `drive.file` scope; no extra permission needed).
     */
    suspend fun accountEmailFor(accessToken: String): String {
        // An explicit object, not a lambda: SAM-converting a suspend fun-interface whose method
        // returns the Result value class generates faulty bytecode (ClassCastException at runtime).
        val fixedTokenProvider = object : AccessTokenProvider {
            override suspend fun getAccessToken(): Result<String> = Result.success(accessToken)
        }
        val http = GoogleHttp(tokenProvider = fixedTokenProvider, apiName = "Drive API")
        val body = withContext(Dispatchers.IO) {
            http.request("GET", "https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)")
        }
        return JSONObject(body).getJSONObject("user").getString("emailAddress")
    }

    /** Revokes this app's Drive/Sheets grant for [accountEmail] on Google's side. */
    suspend fun revokeAccess(accountEmail: String) {
        client.revokeAccess(
            RevokeAccessRequest.builder()
                .setAccount(Account(accountEmail, ACCOUNT_TYPE))
                .setScopes(SCOPES)
                .build(),
        ).await()
    }

    private fun AuthorizationResult.toOutcome(): AuthorizationOutcome {
        val intent = pendingIntent
        if (hasResolution() && intent != null) {
            return AuthorizationOutcome.NeedsUserConsent(intent)
        }
        val token = accessToken ?: throw AuthRequiredException("Google returned no access token")
        return AuthorizationOutcome.Granted(email = toGoogleSignInAccount()?.email, accessToken = token)
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val ACCOUNT_TYPE = "com.google"
        private val SCOPES = listOf(Scope(DRIVE_FILE_SCOPE))
    }
}

/**
 * Background token source. Workers cannot show a consent screen, so if Google needs user
 * interaction this throws [AuthRequiredException] and the worker pauses until the user reconnects.
 */
class GoogleAccessTokenProvider(
    private val authManager: GoogleAuthManager,
    private val accountEmail: suspend () -> String?,
) : AccessTokenProvider {

    override suspend fun getAccessToken(): Result<String> = runCatching {
        val email = accountEmail()
        if (email.isNullOrBlank()) throw AuthRequiredException("No Google account connected")
        when (val outcome = authManager.authorize(email)) {
            is AuthorizationOutcome.Granted -> outcome.accessToken
            is AuthorizationOutcome.NeedsUserConsent ->
                throw AuthRequiredException("Google authorization needs to be renewed")
        }
    }

    override suspend fun invalidate(token: String) {
        authManager.clearToken(token)
    }
}
