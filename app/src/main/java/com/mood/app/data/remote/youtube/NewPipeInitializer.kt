package com.mood.app.data.remote.youtube

import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

/**
 * Thread-safe, idempotent initializer for [NewPipe] global downloader and localization.
 */
@Singleton
class NewPipeInitializer @Inject constructor(
    private val downloader: OkHttpDownloaderImpl,
) {
    @Volatile
    private var initialized = false

    fun ensureInitialized() {
        if (initialized) return
        synchronized(this) {
            if (!initialized) {
                val countryCode = Locale.getDefault().country
                    .uppercase(Locale.ROOT)
                    .takeIf { it.length == 2 }
                    ?: "ID"
                NewPipe.init(downloader, Localization("en", "US"), ContentCountry(countryCode))
                initialized = true
            }
        }
    }
}
