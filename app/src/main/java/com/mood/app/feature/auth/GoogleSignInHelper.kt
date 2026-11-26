package com.mood.app.feature.auth

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CancellationException

/**
 * Credential Manager helper for Google Sign-In.
 * Safely checks for `default_web_client_id` so builds without configured OAuth clients
 * surface a clear message instead of throwing [android.content.res.Resources.NotFoundException].
 */
object GoogleSignInHelper {

    fun resolveWebClientId(context: Context): String? {
        val resId = context.resources.getIdentifier(
            "default_web_client_id",
            "string",
            context.packageName,
        )
        if (resId == 0) return null
        return runCatching { context.getString(resId).trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    suspend fun requestGoogleIdToken(activityContext: Context): Result<String> {
        val webClientId = resolveWebClientId(activityContext)
            ?: return Result.failure(
                IllegalStateException(
                    "Google Sign-In is not configured yet (missing default_web_client_id). Use email sign-in or configure an OAuth Web Client ID in Firebase.",
                ),
            )

        return try {
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(false)
                .setServerClientId(webClientId)
                .setAutoSelectEnabled(false)
                .build()

            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()

            val credentialManager = CredentialManager.create(activityContext)
            val response = credentialManager.getCredential(
                context = activityContext,
                request = request,
            )
            val credential = response.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
                Result.success(googleCredential.idToken)
            } else {
                Result.failure(IllegalStateException("Unsupported credential type returned."))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: GetCredentialCancellationException) {
            Result.failure(IllegalStateException("Google Sign-In was cancelled."))
        } catch (e: GetCredentialException) {
            Result.failure(
                IllegalStateException(
                    e.errorMessage?.toString()?.takeIf { it.isNotBlank() }
                        ?: "Google Sign-In failed. Please try email sign-in.",
                ),
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
