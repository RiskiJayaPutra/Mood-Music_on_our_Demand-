package com.mood.app.ui.components

import com.mood.app.domain.model.AppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorSanitizationTest {

    @Test
    fun toReadableMessage_sanitizesLongNewPipeContinuationUrlDump() {
        val rawUrlDump =
            "Could not get next page (url=\"https://music.youtube.com/youtubei/v1/search?" +
                "continuation=" + "QWdBQ2dBTUFCSUhtb0tFQVFR".repeat(30) + "%3D%3D&prettyPrint=false\")"
        val readable = AppError.UnknownError(RuntimeException(rawUrlDump)).toReadableMessage()

        assertFalse(readable.contains("continuation="))
        assertFalse(readable.contains("http"))
        assertTrue(readable.length <= 120)
        assertEquals("Gagal memuat data musik. Coba lagi sebentar.", readable)
    }

    @Test
    fun toReadableMessage_mapsNetworkAndRateLimitExceptionsCleanly() {
        val netErr = RuntimeException("Unable to resolve host \"music.youtube.com\": No address associated with hostname")
        assertEquals("Koneksi internet bermasalah. Periksa jaringan lalu coba lagi.", netErr.toReadableMessage())

        val rateErr = RuntimeException("HTTP 429 Too Many Requests from upstream")
        assertEquals("Terlalu banyak permintaan. Tunggu sebentar lalu coba lagi.", rateErr.toReadableMessage())
    }

    @Test
    fun toReadableMessage_preservesShortHumanIndonesianMessages() {
        val authErr = AppError.UnknownError(
            IllegalStateException("Email atau kata sandi kurang tepat. Coba periksa lagi."),
        )
        assertEquals("Email atau kata sandi kurang tepat. Coba periksa lagi.", authErr.toReadableMessage())
    }
}
