package com.mood.app.data.remote.jamendo

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Thrown before network I/O when no Jamendo client ID has been configured.
 */
class MissingApiKeyIOException : IOException("Missing Jamendo API key")

/**
 * OkHttp interceptor that injects `client_id` and `format=json` query parameters onto every
 * Jamendo API request and aborts early with [MissingApiKeyIOException] if the client ID is blank.
 */
class JamendoAuthInterceptor(
    private val clientIdProvider: () -> String,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val clientId = clientIdProvider().trim()
        if (clientId.isBlank()) {
            throw MissingApiKeyIOException()
        }

        val originalRequest = chain.request()
        val originalUrl = originalRequest.url
        val updatedUrl = originalUrl.newBuilder().apply {
            if (originalUrl.queryParameter(QUERY_CLIENT_ID) == null) {
                addQueryParameter(QUERY_CLIENT_ID, clientId)
            }
            if (originalUrl.queryParameter(QUERY_FORMAT) == null) {
                addQueryParameter(QUERY_FORMAT, FORMAT_JSON)
            }
        }.build()

        val authenticatedRequest = originalRequest.newBuilder()
            .url(updatedUrl)
            .build()
        return chain.proceed(authenticatedRequest)
    }

    private companion object {
        const val QUERY_CLIENT_ID = "client_id"
        const val QUERY_FORMAT = "format"
        const val FORMAT_JSON = "json"
    }
}
