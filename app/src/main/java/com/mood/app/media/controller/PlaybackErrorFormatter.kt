package com.mood.app.media.controller

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource

/**
 * Translates Media3 [PlaybackException] causes into structured diagnostic summaries and clear
 * Indonesian user-facing playback messages.
 */
@OptIn(UnstableApi::class)
object PlaybackErrorFormatter {

    private const val MAX_CAUSE_DEPTH = 6

    fun describeCause(error: PlaybackException): String {
        var current: Throwable? = error.cause
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is HttpDataSource.InvalidResponseCodeException) {
                return "HTTP ${current.responseCode}: ${current.responseMessage.orEmpty()}".trim()
            }
            if (current.cause == null) {
                return "${current.javaClass.simpleName}: ${current.message.orEmpty()}".trim()
            }
            current = current.cause
            depth++
        }
        return error.localizedMessage ?: error.errorCodeName
    }

    fun formatUserFriendlyMessage(error: PlaybackException): String {
        var current: Throwable? = error.cause
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current is HttpDataSource.InvalidResponseCodeException) {
                return when (current.responseCode) {
                    403, 410 ->
                        "Sumber audio dibatasi sementara (HTTP ${current.responseCode}). Coba putar ulang atau pilih versi lain."
                    404 -> "Audio lagu tidak tersedia di server."
                    503, 502, 504 -> "Server audio sedang sibuk. Coba lagi sebentar."
                    else -> "Gagal memuat audio (HTTP ${current.responseCode}). Coba putar ulang."
                }
            }
            current = current.cause
            depth++
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            -> "Koneksi internet terputus saat memuat lagu. Periksa jaringan lalu coba lagi."
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                "Sumber audio menolak permintaan. Coba putar ulang lagu ini."
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            -> "Format audio tidak terbaca. Cache dibersihkan — coba putar ulang."
            else -> {
                val raw = error.localizedMessage?.trim().orEmpty()
                if (raw.isBlank() || raw.equals("Source error", ignoreCase = true)) {
                    "Gagal memuat sumber audio. Coba putar ulang atau ganti lagu."
                } else {
                    raw
                }
            }
        }
    }
}
