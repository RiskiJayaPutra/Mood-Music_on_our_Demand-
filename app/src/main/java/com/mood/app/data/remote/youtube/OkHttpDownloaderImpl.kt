package com.mood.app.data.remote.youtube

import com.mood.app.di.MediaOkHttpClient
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request as OkHttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NewPipeRequest
import org.schabi.newpipe.extractor.downloader.Response as NewPipeResponse
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException

/**
 * OkHttp-backed [Downloader] bridging NewPipeExtractor HTTP requests to YouTube/YouTube Music.
 */
@Singleton
class OkHttpDownloaderImpl @Inject constructor(
    @param:MediaOkHttpClient private val okHttpClient: OkHttpClient,
) : Downloader() {

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: NewPipeRequest): NewPipeResponse {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headersBuilder = Headers.Builder()
        for ((key, values) in request.headers()) {
            for (value in values) {
                headersBuilder.add(key, value)
            }
        }
        if (headersBuilder["User-Agent"] == null) {
            headersBuilder.add("User-Agent", USER_AGENT)
        }

        val dataToSend = request.dataToSend()
        val body = when {
            dataToSend != null -> dataToSend.toRequestBody(null)
            httpMethod.equals("POST", ignoreCase = true) -> ByteArray(0).toRequestBody(null)
            else -> null
        }

        val okRequest = OkHttpRequest.Builder()
            .url(url)
            .headers(headersBuilder.build())
            .method(httpMethod, body)
            .build()

        okHttpClient.newCall(okRequest).execute().use { response ->
            if (response.code == HTTP_TOO_MANY_REQUESTS) {
                throw ReCaptchaException("reCaptcha Challenge requested", url)
            }
            val responseBody = response.body?.string().orEmpty()
            val latestUrl = response.request.url.toString()
            return NewPipeResponse(
                response.code,
                response.message,
                response.headers.toMultimap(),
                responseBody,
                latestUrl,
            )
        }
    }

    companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }
}
