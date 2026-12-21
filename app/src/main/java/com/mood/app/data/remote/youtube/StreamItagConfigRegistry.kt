package com.mood.app.data.remote.youtube

import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe runtime registry for remote YouTube audio `itag` priority overrides fetched from
 * `release-manifest.json` (or cloud client config). Allows hotfixing broken/403 YouTube itags
 * immediately without forcing an emergency APK rebuild.
 */
object StreamItagConfigRegistry {

    data class ItagOverrides(
        val dataSaverItags: List<Int> = emptyList(),
        val highQualityItags: List<Int> = emptyList(),
    )

    private val ALLOWED_AUDIO_ITAGS = setOf(
        139, 140, 141, 249, 250, 251, 256, 258, 327, 774,
    )

    private val current = AtomicReference(ItagOverrides())

    fun applyOverrides(
        dataSaverItags: List<Int>,
        highQualityItags: List<Int>,
    ) {
        val sanitizedDataSaver = dataSaverItags.filter { it in ALLOWED_AUDIO_ITAGS }.distinct()
        val sanitizedHigh = highQualityItags.filter { it in ALLOWED_AUDIO_ITAGS }.distinct()
        current.set(
            ItagOverrides(
                dataSaverItags = sanitizedDataSaver,
                highQualityItags = sanitizedHigh,
            ),
        )
    }

    fun dataSaverItagPriority(): List<Int> = current.get().dataSaverItags

    fun highQualityItagPriority(): List<Int> = current.get().highQualityItags

    fun reset() {
        current.set(ItagOverrides())
    }
}
