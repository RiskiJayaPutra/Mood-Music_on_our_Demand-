package com.mood.app.domain.model

/**
 * Typed domain error hierarchy returned through Kotlin [Result].
 */
sealed class AppError(
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    data object MissingApiKey : AppError("Missing Jamendo API key")
    data object DownloadNotAllowed : AppError("Download is not allowed for this track")
    data object NotAuthenticated : AppError("User is not authenticated")
    data class NetworkError(override val cause: Throwable? = null) : AppError(cause?.message, cause)
    data class UnknownError(override val cause: Throwable? = null) : AppError(cause?.message, cause)
}
