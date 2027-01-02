package com.mood.app.feature.auth

import android.content.Context
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.mood.app.BuildConfig
import kotlinx.coroutines.CancellationException

/**
 * Credential Manager helper for Google Sign-In.
 * Checks `default_web_client_id` from `google-services.json` (protected by `res/raw/keep.xml`
 * against R8 resource shrinking) and falls back to optional `BuildConfig.GOOGLE_WEB_CLIENT_ID`.
 */
object GoogleSignInHelper {

    fun resolveWebClientId(context: Context): String? {
        val resId = context.resources.getIdentifier(
            "default_web_client_id",
            "string",
            context.packageName,
        )
        val fromRes = if (resId != 0) {
            runCatching { context.getString(resId).trim() }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        return fromRes ?: BuildConfig.GOOGLE_WEB_CLIENT_ID.trim().takeIf { it.isNotEmpty() }
    }

    suspend fun requestGoogleIdToken(activityContext: Context): Result<String> {
        val webClientId = resolveWebClientId(activityContext)
            ?: run {
                Log.w(
                    "GoogleSignInHelper",
                    "Google Sign-In unavailable: default_web_client_id / GOOGLE_WEB_CLIENT_ID is not configured.",
                )
                return Result.failure(
                    IllegalStateException(
                        "Masuk dengan Google sedang tidak tersedia saat ini. Gunakan email untuk masuk.",
                    ),
                )
            }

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
                Result.failure(IllegalStateException("Tipe kredensial Google tidak didukung."))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: GetCredentialCancellationException) {
            Result.failure(IllegalStateException("Login dengan Google dibatalkan."))
        } catch (e: GetCredentialException) {
            Result.failure(
                IllegalStateException(
                    e.errorMessage?.toString()?.takeIf { it.isNotBlank() }
                        ?: "Login Google gagal. Pastikan akun Google aktif di perangkat atau masuk lewat email.",
                ),
            )
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
